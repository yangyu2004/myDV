package com.github.mytv.dv.feature.player

import androidx.media3.common.PlaybackException
import com.github.mytv.dv.domain.playback.DecoderStrategy
import com.github.mytv.dv.domain.playback.StreamCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FirstFrameFallbackControllerTest {
    private val dualCandidates = listOf(
        "https://cdn.example/hevc-1.mp4",
        "https://cdn.example/hevc-2.mp4",
        "https://cdn.example/h264-1.mp4",
        "https://cdn.example/h264-2.mp4",
    )

    private val codecMap = mapOf(
        "https://cdn.example/hevc-1.mp4" to StreamCodec.HEVC,
        "https://cdn.example/hevc-2.mp4" to StreamCodec.HEVC,
        "https://cdn.example/h264-1.mp4" to StreamCodec.H264,
        "https://cdn.example/h264-2.mp4" to StreamCodec.H264,
    )

    @Test
    fun smartTimeoutOnHevcJumpsDirectlyToH264WithToast() {
        val decision = FirstFrameFallbackController.decideFallback(
            candidateUrls = dualCandidates,
            candidateIndex = 0,
            candidateCodecs = codecMap,
            strategy = DecoderStrategy.SMART,
            useSoftwareFallback = false,
            hasAttemptedSoftwareFallback = false,
            reason = FallbackFailureReason.FIRST_FRAME_TIMEOUT,
        )

        assertEquals(2, decision.nextCandidateIndex)
        assertFalse(decision.activateSoftwareFallback)
        assertTrue(decision.toastMessage.orEmpty().contains("H.264"))
        assertNull(decision.terminalHint)
    }

    @Test
    fun subsequentTimeoutOnH264ExhaustsMirrorsBeforeSwitchingToSoftwareDecoder() {
        val mirrorDecision = FirstFrameFallbackController.decideFallback(
            candidateUrls = dualCandidates,
            candidateIndex = 2,
            candidateCodecs = codecMap,
            strategy = DecoderStrategy.SMART,
            useSoftwareFallback = false,
            hasAttemptedSoftwareFallback = false,
            reason = FallbackFailureReason.FIRST_FRAME_TIMEOUT,
        )

        assertEquals(3, mirrorDecision.nextCandidateIndex)
        assertFalse(mirrorDecision.activateSoftwareFallback)

        val softwareDecision = FirstFrameFallbackController.decideFallback(
            candidateUrls = dualCandidates,
            candidateIndex = 3,
            candidateCodecs = codecMap,
            strategy = DecoderStrategy.SMART,
            useSoftwareFallback = false,
            hasAttemptedSoftwareFallback = false,
            reason = FallbackFailureReason.FIRST_FRAME_TIMEOUT,
        )

        assertEquals(2, softwareDecision.nextCandidateIndex)
        assertTrue(softwareDecision.activateSoftwareFallback)
        assertTrue(softwareDecision.toastMessage.orEmpty().contains("软解"))
    }

    @Test
    fun h264FirstTimeoutExhaustsAlternateH264MirrorsBeforeSoftwareFallback() {
        val h264FirstCandidates = listOf(
            "https://cdn.example/h264-1.mp4",
            "https://cdn.example/h264-2.mp4",
            "https://cdn.example/hevc-1.mp4",
        )
        val firstMirrorDecision = FirstFrameFallbackController.decideFallback(
            candidateUrls = h264FirstCandidates,
            candidateIndex = 0,
            candidateCodecs = codecMap,
            strategy = DecoderStrategy.H264_FIRST,
            useSoftwareFallback = false,
            hasAttemptedSoftwareFallback = false,
            reason = FallbackFailureReason.FIRST_FRAME_TIMEOUT,
        )
        assertEquals(1, firstMirrorDecision.nextCandidateIndex)
        assertFalse(firstMirrorDecision.activateSoftwareFallback)

        val decoderErrorDecision = FirstFrameFallbackController.decideFallback(
            candidateUrls = h264FirstCandidates,
            candidateIndex = 0,
            candidateCodecs = codecMap,
            strategy = DecoderStrategy.H264_FIRST,
            useSoftwareFallback = false,
            hasAttemptedSoftwareFallback = false,
            reason = FallbackFailureReason.DECODER_ERROR,
        )
        assertEquals(0, decoderErrorDecision.nextCandidateIndex)
        assertTrue(decoderErrorDecision.activateSoftwareFallback)
    }

    @Test
    fun forceHevcTimeoutSwitchesToSoftwareHevcThenEmitsStrategyHintWhenExhausted() {
        val hevcUrls = listOf("https://cdn.example/hevc-1.mp4", "https://cdn.example/hevc-2.mp4")

        val swDecision = FirstFrameFallbackController.decideFallback(
            candidateUrls = hevcUrls,
            candidateIndex = 0,
            candidateCodecs = codecMap,
            strategy = DecoderStrategy.FORCE_HEVC,
            useSoftwareFallback = false,
            hasAttemptedSoftwareFallback = false,
            reason = FallbackFailureReason.DECODER_ERROR,
        )
        assertEquals(0, swDecision.nextCandidateIndex)
        assertTrue(swDecision.activateSoftwareFallback)
        assertTrue(swDecision.toastMessage.orEmpty().contains("软解"))

        val secondMirror = FirstFrameFallbackController.decideFallback(
            candidateUrls = hevcUrls,
            candidateIndex = 0,
            candidateCodecs = codecMap,
            strategy = DecoderStrategy.FORCE_HEVC,
            useSoftwareFallback = true,
            hasAttemptedSoftwareFallback = true,
            reason = FallbackFailureReason.DECODER_ERROR,
        )
        assertEquals(1, secondMirror.nextCandidateIndex)
        assertFalse(secondMirror.activateSoftwareFallback)
        assertNull(secondMirror.toastMessage)

        val terminal = FirstFrameFallbackController.decideFallback(
            candidateUrls = hevcUrls,
            candidateIndex = 1,
            candidateCodecs = codecMap,
            strategy = DecoderStrategy.FORCE_HEVC,
            useSoftwareFallback = true,
            hasAttemptedSoftwareFallback = true,
            reason = FallbackFailureReason.DECODER_ERROR,
        )
        assertNull(terminal.nextCandidateIndex)
        assertNotNull(terminal.terminalHint)
        assertTrue(terminal.terminalHint!!.contains("智能选择"))
    }

    @Test
    fun softwareFirstDoesNotTriggerDuplicateSoftwareFallbackToast() {
        val decision = FirstFrameFallbackController.decideFallback(
            candidateUrls = listOf("https://cdn.example/h264-1.mp4", "https://cdn.example/h264-2.mp4"),
            candidateIndex = 0,
            candidateCodecs = codecMap,
            strategy = DecoderStrategy.SOFTWARE_FIRST,
            useSoftwareFallback = false,
            hasAttemptedSoftwareFallback = false,
            reason = FallbackFailureReason.FIRST_FRAME_TIMEOUT,
        )
        assertEquals(1, decision.nextCandidateIndex)
        assertFalse(decision.activateSoftwareFallback)
        assertNull(decision.toastMessage)
    }

    @Test
    fun networkErrorMovesToNextMirrorWithoutCodecDowngradeToast() {
        val decision = FirstFrameFallbackController.decideFallback(
            candidateUrls = dualCandidates,
            candidateIndex = 0,
            candidateCodecs = codecMap,
            strategy = DecoderStrategy.SMART,
            useSoftwareFallback = false,
            hasAttemptedSoftwareFallback = false,
            reason = FallbackFailureReason.OTHER,
        )
        assertEquals(1, decision.nextCandidateIndex)
        assertFalse(decision.activateSoftwareFallback)
        assertNull(decision.toastMessage)
    }

    @Test
    fun decoderExceptionClassifierDetectsMedia3DecoderCodesAndCauseChain() {
        assertTrue(
            FirstFrameFallbackController.isDecoderErrorCodeAndCause(
                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                null,
            ),
        )
        assertTrue(
            FirstFrameFallbackController.isDecoderErrorCodeAndCause(
                PlaybackException.ERROR_CODE_DECODING_FAILED,
                null,
            ),
        )
        assertFalse(
            FirstFrameFallbackController.isDecoderErrorCodeAndCause(
                PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
                null,
            ),
        )
        val nestedCause = IllegalStateException("wrapper", FakeMediaCodecDecoderException())
        assertTrue(
            FirstFrameFallbackController.isDecoderErrorCodeAndCause(
                PlaybackException.ERROR_CODE_UNSPECIFIED,
                nestedCause,
            ),
        )
    }

    @Test
    fun h264FirstTimeoutFallsBackToSoftwareH264BeforeAnyOtherStream() {
        val decision = FirstFrameFallbackController.decideFallback(
            candidateUrls = listOf("https://cdn.example/h264-1.mp4", "https://cdn.example/hevc-1.mp4"),
            candidateIndex = 0,
            candidateCodecs = codecMap,
            strategy = DecoderStrategy.H264_FIRST,
            useSoftwareFallback = false,
            hasAttemptedSoftwareFallback = false,
            reason = FallbackFailureReason.FIRST_FRAME_TIMEOUT,
        )
        assertEquals(0, decision.nextCandidateIndex)
        assertTrue(decision.activateSoftwareFallback)
        assertTrue(decision.toastMessage.orEmpty().contains("软解"))
    }

    @Test
    fun playbackTimeoutClassifierDetectsErrorCodeAndNestedExoTimeoutException() {
        assertTrue(
            FirstFrameFallbackController.isPlaybackTimeoutErrorCodeAndCause(
                PlaybackException.ERROR_CODE_TIMEOUT,
                null,
            ),
        )
        assertTrue(
            FirstFrameFallbackController.isPlaybackTimeoutErrorCodeAndCause(
                PlaybackException.ERROR_CODE_UNSPECIFIED,
                RuntimeException("wrapper", FakeExoTimeoutException()),
            ),
        )
        assertFalse(
            FirstFrameFallbackController.isPlaybackTimeoutErrorCodeAndCause(
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                null,
            ),
        )
    }

    @Test
    fun wedgedPlayerRecoveryRebuildsHardwareFirstThenEscalatesToSoftwareThenStops() {
        val first = FirstFrameFallbackController.decideWedgedPlayerRecovery(
            priorRecoveriesForMedia = 0,
            useSoftwareFallback = false,
            strategy = DecoderStrategy.H264_FIRST,
        )
        assertTrue(first.recreatePlayer)
        assertFalse(first.activateSoftwareFallback)
        assertNotNull(first.toastMessage)
        assertNull(first.terminalError)

        val second = FirstFrameFallbackController.decideWedgedPlayerRecovery(
            priorRecoveriesForMedia = 1,
            useSoftwareFallback = false,
            strategy = DecoderStrategy.H264_FIRST,
        )
        assertTrue(second.recreatePlayer)
        assertTrue(second.activateSoftwareFallback)
        assertTrue(second.toastMessage.orEmpty().contains("软解"))
        assertNull(second.terminalError)

        val third = FirstFrameFallbackController.decideWedgedPlayerRecovery(
            priorRecoveriesForMedia = 2,
            useSoftwareFallback = true,
            strategy = DecoderStrategy.H264_FIRST,
        )
        assertFalse(third.recreatePlayer)
        assertFalse(third.activateSoftwareFallback)
        assertNotNull(third.terminalError)

        // Under SOFTWARE_FIRST, second wedge terminates instead of redundantly toggling software fallback.
        val swFirstSecond = FirstFrameFallbackController.decideWedgedPlayerRecovery(
            priorRecoveriesForMedia = 1,
            useSoftwareFallback = false,
            strategy = DecoderStrategy.SOFTWARE_FIRST,
        )
        assertFalse(swFirstSecond.recreatePlayer)
        assertNotNull(swFirstSecond.terminalError)
    }

    private class FakeMediaCodecDecoderException : RuntimeException("codec init error")
    private class FakeExoTimeoutException : RuntimeException("Player release timed out.")
}
