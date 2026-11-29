package com.github.mytv.dv.feature.player

import androidx.media3.common.PlaybackException
import com.github.mytv.dv.domain.playback.DecoderStrategy
import com.github.mytv.dv.domain.playback.StreamCodec

internal const val FIRST_FRAME_TIMEOUT_MS = 8_000L
internal const val PLAYBACK_WATCHDOG_INITIAL_DELAY_MS = 1_000L
internal const val PLAYBACK_LOOPER_STALL_TIMEOUT_MS = 3_500L
internal const val PLAYER_DETACH_SURFACE_TIMEOUT_MS = 500L
internal const val PLAYER_RELEASE_TIMEOUT_MS = 500L

internal enum class FallbackFailureReason {
    FIRST_FRAME_TIMEOUT,
    DECODER_ERROR,
    OTHER,
}

internal data class FallbackDecision(
    val nextCandidateIndex: Int? = null,
    val activateSoftwareFallback: Boolean = false,
    val toastMessage: String? = null,
    val terminalHint: String? = null,
)

internal data class WedgedPlayerRecoveryDecision(
    val recreatePlayer: Boolean = false,
    val activateSoftwareFallback: Boolean = false,
    val toastMessage: String? = null,
    val terminalError: String? = null,
)

/**
 * Pure decision state machine for 8s first-frame timeout and decoder error
 * cascading downgrade (`HEVC -> H.264 -> System Software`).
 */
internal object FirstFrameFallbackController {
    private const val MAX_CAUSE_DEPTH = 6

    fun isDecoderPlaybackException(exception: PlaybackException): Boolean =
        isDecoderErrorCodeAndCause(exception.errorCode, exception.cause)

    fun isPlaybackTimeoutException(exception: PlaybackException): Boolean =
        isPlaybackTimeoutErrorCodeAndCause(exception.errorCode, exception.cause)

    internal fun isPlaybackTimeoutErrorCodeAndCause(errorCode: Int, rootCause: Throwable?): Boolean {
        if (errorCode == PlaybackException.ERROR_CODE_TIMEOUT) return true
        var cause = rootCause
        var depth = 0
        while (cause != null && depth < MAX_CAUSE_DEPTH) {
            if ("ExoTimeoutException" in cause.javaClass.name) {
                return true
            }
            cause = cause.cause
            depth++
        }
        return false
    }

    /**
     * Decides how to recover when `ExoPlayer:Playback` is proven unresponsive (e.g., an OMX
     * hardware decoder wedged inside `flush()`).
     *
     * - First recovery for a media item rebuilds a fresh `ExoPlayer` + `SurfaceView` while keeping
     *   hardware decoding, because the deadlock frequently happens when flushing AWAY from a prior
     *   toxic item onto an innocent next item.
     * - Second recovery for the same media item escalates to a fresh software-decoding player.
     * - Further recoveries stop with a clear terminal error to avoid infinite rebuild loops.
     */
    fun decideWedgedPlayerRecovery(
        priorRecoveriesForMedia: Int,
        useSoftwareFallback: Boolean,
        strategy: DecoderStrategy,
    ): WedgedPlayerRecoveryDecision = when {
        priorRecoveriesForMedia <= 0 -> WedgedPlayerRecoveryDecision(
            recreatePlayer = true,
            activateSoftwareFallback = false,
            toastMessage = "播放器响应超时，已自动重建恢复",
        )
        priorRecoveriesForMedia == 1 &&
            !useSoftwareFallback &&
            strategy != DecoderStrategy.SOFTWARE_FIRST -> WedgedPlayerRecoveryDecision(
            recreatePlayer = true,
            activateSoftwareFallback = true,
            toastMessage = "硬解异常卡死，已自动重建并切换软解",
        )
        else -> WedgedPlayerRecoveryDecision(
            recreatePlayer = false,
            terminalError = "播放内核响应超时，请重试或按方向键切换下一条",
        )
    }

    internal fun isDecoderErrorCodeAndCause(errorCode: Int, rootCause: Throwable?): Boolean {
        when (errorCode) {
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED,
            -> return true
        }
        var cause = rootCause
        var depth = 0
        while (cause != null && depth < MAX_CAUSE_DEPTH) {
            val name = cause.javaClass.name
            if (
                "MediaCodec" in name ||
                "DecoderInitializationException" in name ||
                "DecoderException" in name
            ) {
                return true
            }
            cause = cause.cause
            depth++
        }
        return false
    }

    fun decideFallback(
        candidateUrls: List<String>,
        candidateIndex: Int,
        candidateCodecs: Map<String, StreamCodec>,
        strategy: DecoderStrategy,
        useSoftwareFallback: Boolean,
        hasAttemptedSoftwareFallback: Boolean,
        reason: FallbackFailureReason,
    ): FallbackDecision {
        if (reason == FallbackFailureReason.OTHER) {
            val nextIndex = candidateIndex + 1
            return if (nextIndex < candidateUrls.size) {
                FallbackDecision(nextCandidateIndex = nextIndex)
            } else {
                FallbackDecision()
            }
        }

        val currentUrl = candidateUrls.getOrNull(candidateIndex)
        val currentCodec = currentUrl?.let { candidateCodecs[it] } ?: StreamCodec.UNKNOWN
        val reasonLabel = if (reason == FallbackFailureReason.FIRST_FRAME_TIMEOUT) {
            "首帧加载超时"
        } else {
            "解码失败"
        }

        // Step 1: On HEVC hardware failure/timeout, jump directly to first H.264 candidate.
        if (currentCodec == StreamCodec.HEVC && !useSoftwareFallback && strategy != DecoderStrategy.FORCE_HEVC) {
            val firstH264Index = (candidateIndex + 1 until candidateUrls.size).firstOrNull { idx ->
                candidateCodecs[candidateUrls[idx]] == StreamCodec.H264
            }
            if (firstH264Index != null) {
                return FallbackDecision(
                    nextCandidateIndex = firstH264Index,
                    toastMessage = "HEVC $reasonLabel，已自动切换 H.264",
                )
            }
        }

        // Step 1.5: On H.264/unknown first-frame timeout under hardware decoding, exhaust alternate
        // H.264 CDN mirrors before downgrading low-end TV hardware into CPU software decoding.
        if (
            reason == FallbackFailureReason.FIRST_FRAME_TIMEOUT &&
            !useSoftwareFallback &&
            strategy != DecoderStrategy.SOFTWARE_FIRST &&
            strategy != DecoderStrategy.FORCE_HEVC
        ) {
            val nextH264Mirror = (candidateIndex + 1 until candidateUrls.size).firstOrNull { idx ->
                val codec = candidateCodecs[candidateUrls[idx]] ?: StreamCodec.UNKNOWN
                if (currentCodec == StreamCodec.H264) codec == StreamCodec.H264 else codec != StreamCodec.HEVC
            }
            if (nextH264Mirror != null) {
                return FallbackDecision(nextCandidateIndex = nextH264Mirror)
            }
        }

        // Step 2: Downgrade from hardware decoding to built-in system software decoding.
        val canSwitchToSoftware = !useSoftwareFallback &&
            !hasAttemptedSoftwareFallback &&
            strategy != DecoderStrategy.SOFTWARE_FIRST &&
            candidateUrls.isNotEmpty()
        if (canSwitchToSoftware) {
            val targetIndex = if (strategy == DecoderStrategy.FORCE_HEVC) {
                0
            } else {
                candidateUrls.indexOfFirst { candidateCodecs[it] == StreamCodec.H264 }
                    .takeIf { it >= 0 } ?: 0
            }
            return FallbackDecision(
                nextCandidateIndex = targetIndex,
                activateSoftwareFallback = true,
                toastMessage = "硬解$reasonLabel，已自动切换软解",
            )
        }

        // Step 3: Walk remaining candidate URLs under current decoder mode.
        val nextIndex = candidateIndex + 1
        if (nextIndex < candidateUrls.size) {
            return FallbackDecision(nextCandidateIndex = nextIndex)
        }

        val hint = if (strategy == DecoderStrategy.FORCE_HEVC) {
            "当前设备 HEVC 解码失败，请在播放设置中切换为「智能选择」或「强制 H.264」"
        } else {
            null
        }
        return FallbackDecision(terminalHint = hint)
    }
}
