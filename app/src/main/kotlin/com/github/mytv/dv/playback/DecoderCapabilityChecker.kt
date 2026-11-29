package com.github.mytv.dv.playback

import android.media.MediaCodecList
import android.os.Build
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import com.github.mytv.dv.domain.playback.DecoderStrategy
import com.github.mytv.dv.domain.playback.HardwareVideoLimits
import com.github.mytv.dv.domain.playback.VideoDimensionLimit
import java.util.Locale

object DecoderCapabilityChecker {
    private const val FULL_HD_WIDTH = 1920
    private const val FULL_HD_HEIGHT = 1080
    private const val SOFTWARE_PREFIX_GOOGLE = "omx.google."
    private const val SOFTWARE_PREFIX_ANDROID_C2 = "c2.android."
    private const val SOFTWARE_PREFIX_FFMPEG = "omx.ffmpeg."

    data class CodecCapabilityDescriptor(
        val name: String,
        val mimeTypes: Set<String>,
        val isEncoder: Boolean,
        val isHardwareAccelerated: Boolean,
        val isSoftwareOnly: Boolean,
        val supports1080p: Boolean,
        val maxSizeByMime: Map<String, VideoDimensionLimit> = emptyMap(),
    )

    data class HevcSupportSummary(
        val supportsHardwareHevc1080p: Boolean,
        val supportsAnyHevc: Boolean,
    )

    private data class CachedInspection(
        val hevcSupport: HevcSupportSummary,
        val hardwareVideoLimits: HardwareVideoLimits,
    )

    fun interface CodecListReader {
        fun readCodecs(): List<CodecCapabilityDescriptor>
    }

    @Volatile
    internal var codecListReader: CodecListReader? = null

    @Volatile
    private var cachedInspection: CachedInspection? = null

    private fun inspectAll(): CachedInspection {
        val injected = codecListReader
        if (injected != null) {
            val codecs = injected.readCodecs()
            return CachedInspection(
                hevcSupport = evaluateHevcSupport(codecs),
                hardwareVideoLimits = evaluateHardwareVideoLimits(codecs),
            )
        }
        return cachedInspection ?: run {
            val codecs = readSystemCodecs()
            CachedInspection(
                hevcSupport = evaluateHevcSupport(codecs),
                hardwareVideoLimits = evaluateHardwareVideoLimits(codecs),
            ).also { cachedInspection = it }
        }
    }

    fun inspectHevcSupport(): HevcSupportSummary = inspectAll().hevcSupport

    fun inspectHardwareVideoLimits(): HardwareVideoLimits = inspectAll().hardwareVideoLimits

    fun supportsHardwareHevc(): Boolean = inspectHevcSupport().supportsHardwareHevc1080p

    fun supportsAnyHevc(): Boolean = inspectHevcSupport().supportsAnyHevc

    internal fun resetCacheForTests() {
        cachedInspection = null
    }

    internal fun isSoftwareCodecName(codecName: String): Boolean {
        val lower = codecName.lowercase(Locale.US)
        return lower.startsWith(SOFTWARE_PREFIX_GOOGLE) ||
            lower.startsWith(SOFTWARE_PREFIX_ANDROID_C2) ||
            lower.startsWith(SOFTWARE_PREFIX_FFMPEG) ||
            (!lower.startsWith("omx.") && !lower.startsWith("c2."))
    }

    internal fun evaluateHevcSupport(codecs: List<CodecCapabilityDescriptor>): HevcSupportSummary {
        val hevcDecoders = codecs.filter { codec ->
            !codec.isEncoder && codec.mimeTypes.any { it.equals(MimeTypes.VIDEO_H265, ignoreCase = true) }
        }
        val supportsAny = hevcDecoders.isNotEmpty()
        val supportsHardware1080p = hevcDecoders.any { codec ->
            val isSw = codec.isSoftwareOnly || isSoftwareCodecName(codec.name)
            codec.isHardwareAccelerated && !isSw && codec.supports1080p
        }
        return HevcSupportSummary(
            supportsHardwareHevc1080p = supportsHardware1080p,
            supportsAnyHevc = supportsAny,
        )
    }

    internal fun evaluateHardwareVideoLimits(codecs: List<CodecCapabilityDescriptor>): HardwareVideoLimits {
        fun bestLimitFor(mime: String): VideoDimensionLimit? = codecs
            .asSequence()
            .filter { codec ->
                !codec.isEncoder &&
                    codec.isHardwareAccelerated &&
                    !codec.isSoftwareOnly &&
                    !isSoftwareCodecName(codec.name) &&
                    codec.mimeTypes.any { it.equals(mime, ignoreCase = true) }
            }
            .mapNotNull { codec ->
                codec.maxSizeByMime.entries.firstOrNull { it.key.equals(mime, ignoreCase = true) }?.value
            }
            .filter { it.maxLongSide > 0 && it.maxShortSide > 0 }
            .maxWithOrNull(
                compareBy<VideoDimensionLimit>(
                    { it.maxLongSide.toLong() * it.maxShortSide.toLong() },
                    { it.maxLongSide },
                    { it.maxShortSide },
                ),
            )

        return HardwareVideoLimits(
            h264 = bestLimitFor(MimeTypes.VIDEO_H264),
            hevc = bestLimitFor(MimeTypes.VIDEO_H265),
        )
    }

    @UnstableApi
    internal fun isSoftwareMediaCodec(info: MediaCodecInfo): Boolean =
        info.softwareOnly || isSoftwareCodecName(info.name)

    @UnstableApi
    internal fun isHardwareMediaCodec(info: MediaCodecInfo): Boolean =
        info.hardwareAccelerated && !isSoftwareMediaCodec(info)

    /**
     * Checks whether a hardware decoder's OS-reported `VideoCapabilities` accepts `(width, height)`
     * in either landscape or portrait orientation.
     *
     * Portrait 1080x1920 streams pass on 1920x1088 TV OMX decoders via the transposed check, whereas
     * genuinely oversize streams (such as 1922x1080 on HiSilicon Hi3751V350) fail both orientations
     * and are kept away from hardware OMX decoders that can stall or deadlock on flush.
     */
    @UnstableApi
    internal fun isHardwareCodecSizeSupported(
        info: MediaCodecInfo,
        width: Int,
        height: Int,
    ): Boolean {
        if (width <= 0 || height <= 0) return true
        val videoCaps = info.capabilities?.videoCapabilities ?: return true
        return runCatching {
            videoCaps.isSizeSupported(width, height) || videoCaps.isSizeSupported(height, width)
        }.getOrDefault(true)
    }

    internal fun <T> filterDecodersForVideoFormat(
        orderedInfos: List<T>,
        width: Int,
        height: Int,
        useSoftwareFallback: Boolean,
        isSoftware: (T) -> Boolean,
        isHardware: (T) -> Boolean,
        supportsHardwareSize: (T) -> Boolean,
    ): List<T> {
        if (orderedInfos.isEmpty() || useSoftwareFallback || width <= 0 || height <= 0) {
            return orderedInfos
        }
        if (orderedInfos.none(isSoftware)) {
            return orderedInfos
        }
        val filtered = orderedInfos.filter { info ->
            val isHw = isHardware(info) && !isSoftware(info)
            !isHw || supportsHardwareSize(info)
        }
        return filtered.ifEmpty { orderedInfos }
    }

    internal fun shouldDiscardCodecForFormatChange(
        strategy: DecoderStrategy,
        useSoftwareFallback: Boolean,
        activeIsSoftware: Boolean,
        activeSupportsNewSize: Boolean,
        hasSupportedHardwareForNewFormat: Boolean,
        hasSoftwareAlternative: Boolean,
    ): Boolean {
        if (useSoftwareFallback) return false
        if (!activeIsSoftware && !activeSupportsNewSize && (hasSoftwareAlternative || hasSupportedHardwareForNewFormat)) {
            return true
        }
        if (
            activeIsSoftware &&
            strategy != DecoderStrategy.SOFTWARE_FIRST &&
            hasSupportedHardwareForNewFormat
        ) {
            return true
        }
        return false
    }

    internal fun <T> selectOrderedDecoders(
        defaultInfos: List<T>,
        strategy: DecoderStrategy,
        useSoftwareFallback: Boolean,
        isSoftware: (T) -> Boolean,
        isHardware: (T) -> Boolean,
    ): List<T> {
        if (defaultInfos.isEmpty()) return emptyList()
        return when {
            useSoftwareFallback -> {
                val sw = defaultInfos.filter(isSoftware)
                sw.ifEmpty { defaultInfos }
            }
            strategy == DecoderStrategy.SOFTWARE_FIRST -> {
                val sw = defaultInfos.filter(isSoftware)
                val rest = defaultInfos.filterNot(isSoftware)
                sw + rest
            }
            strategy == DecoderStrategy.HARDWARE_FIRST || strategy == DecoderStrategy.H264_FIRST -> {
                val hw = defaultInfos.filter { isHardware(it) && !isSoftware(it) }
                val rest = defaultInfos.filterNot { isHardware(it) && !isSoftware(it) }
                hw + rest
            }
            else -> defaultInfos
        }
    }

    @UnstableApi
    fun buildMediaCodecSelector(
        strategy: DecoderStrategy,
        useSoftwareFallback: Boolean,
    ): MediaCodecSelector {
        if (
            !useSoftwareFallback &&
            strategy != DecoderStrategy.SOFTWARE_FIRST &&
            strategy != DecoderStrategy.HARDWARE_FIRST &&
            strategy != DecoderStrategy.H264_FIRST
        ) {
            return MediaCodecSelector.DEFAULT
        }
        return MediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
            val defaults = MediaCodecSelector.DEFAULT.getDecoderInfos(
                mimeType,
                requiresSecureDecoder,
                requiresTunnelingDecoder,
            )
            if (!mimeType.startsWith("video/", ignoreCase = true)) {
                defaults
            } else {
                selectOrderedDecoders(
                    defaultInfos = defaults,
                    strategy = strategy,
                    useSoftwareFallback = useSoftwareFallback,
                    isSoftware = { info -> info.softwareOnly || isSoftwareCodecName(info.name) },
                    isHardware = { info ->
                        info.hardwareAccelerated && !info.softwareOnly && !isSoftwareCodecName(info.name)
                    },
                ).toMutableList()
            }
        }
    }

    private fun readSystemCodecs(): List<CodecCapabilityDescriptor> = runCatching {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.mapNotNull { info ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && info.isAlias) {
                return@mapNotNull null
            }
            val isSwByName = isSoftwareCodecName(info.name)
            val isSw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                info.isSoftwareOnly || isSwByName
            } else {
                isSwByName
            }
            val isHw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                info.isHardwareAccelerated && !isSw
            } else {
                !isSw
            }
            val types = info.supportedTypes.map { it.lowercase(Locale.US) }.toSet()
            val maxSizeByMime = buildMap {
                for (mime in listOf(MimeTypes.VIDEO_H264, MimeTypes.VIDEO_H265)) {
                    if (mime !in types) continue
                    val limit = runCatching {
                        val videoCaps = info.getCapabilitiesForType(mime).videoCapabilities ?: return@runCatching null
                        val maxW = videoCaps.supportedWidths.upper
                        val maxH = videoCaps.supportedHeights.upper
                        if (maxW > 0 && maxH > 0) {
                            VideoDimensionLimit(
                                maxLongSide = maxOf(maxW, maxH),
                                maxShortSide = minOf(maxW, maxH),
                            )
                        } else {
                            null
                        }
                    }.getOrNull()
                    if (limit != null) {
                        put(mime, limit)
                    }
                }
            }
            val supports1080 = types.contains(MimeTypes.VIDEO_H265) && runCatching {
                val caps = info.getCapabilitiesForType(MimeTypes.VIDEO_H265)
                val videoCaps = caps.videoCapabilities
                videoCaps == null ||
                    videoCaps.isSizeSupported(FULL_HD_WIDTH, FULL_HD_HEIGHT) ||
                    videoCaps.isSizeSupported(FULL_HD_HEIGHT, FULL_HD_WIDTH)
            }.getOrDefault(false)
            CodecCapabilityDescriptor(
                name = info.name,
                mimeTypes = types,
                isEncoder = info.isEncoder,
                isHardwareAccelerated = isHw,
                isSoftwareOnly = isSw,
                supports1080p = supports1080,
                maxSizeByMime = maxSizeByMime,
            )
        }
    }.getOrDefault(emptyList())
}
