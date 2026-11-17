package com.github.mytv.dv.playback

import android.media.MediaCodecList
import android.os.Build
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import com.github.mytv.dv.domain.playback.DecoderStrategy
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
    )

    data class HevcSupportSummary(
        val supportsHardwareHevc1080p: Boolean,
        val supportsAnyHevc: Boolean,
    )

    fun interface CodecListReader {
        fun readCodecs(): List<CodecCapabilityDescriptor>
    }

    @Volatile
    internal var codecListReader: CodecListReader? = null

    @Volatile
    private var cachedSummary: HevcSupportSummary? = null

    fun inspectHevcSupport(): HevcSupportSummary {
        val injected = codecListReader
        if (injected != null) {
            return evaluateHevcSupport(injected.readCodecs())
        }
        return cachedSummary ?: evaluateHevcSupport(readSystemCodecs()).also {
            cachedSummary = it
        }
    }

    fun supportsHardwareHevc(): Boolean = inspectHevcSupport().supportsHardwareHevc1080p

    fun supportsAnyHevc(): Boolean = inspectHevcSupport().supportsAnyHevc

    internal fun resetCacheForTests() {
        cachedSummary = null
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
            )
        }
    }.getOrDefault(emptyList())
}
