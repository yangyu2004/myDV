package com.github.mytv.dv.playback

import android.content.Context
import android.os.Handler
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import com.github.mytv.dv.domain.playback.DecoderStrategy

/**
 * [DefaultRenderersFactory] whose video renderer prevents oversize video streams
 * (exceeding a hardware decoder's VideoCapabilities in both orientations, such as
 * 1922x1080 on 1920x1088 TV OMX decoders) from being handed to hardware OMX codecs
 * that may stall or deadlock on flush, and automatically switches back to hardware
 * decoding once a normal-sized video arrives.
 */
@UnstableApi
internal class SafeVideoRenderersFactory(
    context: Context,
    private val strategy: DecoderStrategy,
    private val useSoftwareFallback: Boolean,
) : DefaultRenderersFactory(context) {

    override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<Renderer>,
    ) {
        val builder = MediaCodecVideoRenderer.Builder(context)
            .setCodecAdapterFactory(codecAdapterFactory)
            .setMediaCodecSelector(mediaCodecSelector)
            .setAllowedJoiningTimeMs(allowedVideoJoiningTimeMs)
            .setEnableDecoderFallback(enableDecoderFallback)
            .setEventHandler(eventHandler)
            .setEventListener(eventListener)
            .setMaxDroppedFramesToNotify(MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY)
        out.add(
            SafeMediaCodecVideoRenderer(
                builder = builder,
                strategy = strategy,
                useSoftwareFallback = useSoftwareFallback,
                codecSelector = mediaCodecSelector,
            ),
        )
    }
}

@UnstableApi
internal class SafeMediaCodecVideoRenderer(
    builder: Builder,
    private val strategy: DecoderStrategy,
    private val useSoftwareFallback: Boolean,
    private val codecSelector: MediaCodecSelector,
) : MediaCodecVideoRenderer(builder) {

    override fun getDecoderInfos(
        mediaCodecSelector: MediaCodecSelector,
        decoderFormat: Format,
        requiresSecureDecoder: Boolean,
    ): MutableList<MediaCodecInfo> {
        val ordered = super.getDecoderInfos(mediaCodecSelector, decoderFormat, requiresSecureDecoder)
        return DecoderCapabilityChecker.filterDecodersForVideoFormat(
            orderedInfos = ordered,
            width = decoderFormat.width,
            height = decoderFormat.height,
            useSoftwareFallback = useSoftwareFallback,
            isSoftware = DecoderCapabilityChecker::isSoftwareMediaCodec,
            isHardware = DecoderCapabilityChecker::isHardwareMediaCodec,
            supportsHardwareSize = { info ->
                DecoderCapabilityChecker.isHardwareCodecSizeSupported(
                    info = info,
                    width = decoderFormat.width,
                    height = decoderFormat.height,
                )
            },
        ).toMutableList()
    }

    override fun canReuseCodec(
        codecInfo: MediaCodecInfo,
        oldFormat: Format,
        newFormat: Format,
    ): DecoderReuseEvaluation {
        val activeIsSoftware = DecoderCapabilityChecker.isSoftwareMediaCodec(codecInfo)
        val activeSupportsNewSize = if (activeIsSoftware) {
            true
        } else {
            DecoderCapabilityChecker.isHardwareCodecSizeSupported(
                info = codecInfo,
                width = newFormat.width,
                height = newFormat.height,
            )
        }
        val needsCodecPoolCheck = !useSoftwareFallback && (
            (!activeIsSoftware && !activeSupportsNewSize) ||
                (activeIsSoftware && strategy != DecoderStrategy.SOFTWARE_FIRST)
            )
        if (needsCodecPoolCheck) {
            val mime = newFormat.sampleMimeType
            val candidates = if (mime != null) {
                runCatching {
                    codecSelector.getDecoderInfos(mime, /* requiresSecureDecoder = */ false, /* requiresTunnelingDecoder = */ false)
                }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            val hasSoftwareAlternative = candidates.any(DecoderCapabilityChecker::isSoftwareMediaCodec)
            val hasSupportedHardware = candidates.any { candidate ->
                DecoderCapabilityChecker.isHardwareMediaCodec(candidate) &&
                    DecoderCapabilityChecker.isHardwareCodecSizeSupported(
                        info = candidate,
                        width = newFormat.width,
                        height = newFormat.height,
                    )
            }
            if (
                DecoderCapabilityChecker.shouldDiscardCodecForFormatChange(
                    strategy = strategy,
                    useSoftwareFallback = useSoftwareFallback,
                    activeIsSoftware = activeIsSoftware,
                    activeSupportsNewSize = activeSupportsNewSize,
                    hasSupportedHardwareForNewFormat = hasSupportedHardware,
                    hasSoftwareAlternative = hasSoftwareAlternative,
                )
            ) {
                return DecoderReuseEvaluation(
                    codecInfo.name,
                    oldFormat,
                    newFormat,
                    DecoderReuseEvaluation.REUSE_RESULT_NO,
                    DecoderReuseEvaluation.DISCARD_REASON_WORKAROUND,
                )
            }
        }
        return super.canReuseCodec(codecInfo, oldFormat, newFormat)
    }
}
