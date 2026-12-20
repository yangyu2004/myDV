package com.github.mytv.dv.feature.player

import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import com.github.mytv.dv.domain.playback.DecoderStrategy
import com.github.mytv.dv.domain.playback.HardwareVideoLimits
import com.github.mytv.dv.domain.playback.StreamCodec
import com.github.mytv.dv.domain.playback.VideoDimensionLimit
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

    @Test
    fun oversizeHardwareFallbackSkipsSameResolutionMirrorAndSelects720p() {
        val hisiLimits = HardwareVideoLimits(
            h264 = VideoDimensionLimit(maxLongSide = 1920, maxShortSide = 1088),
            hevc = VideoDimensionLimit(maxLongSide = 1920, maxShortSide = 1088),
        )
        val candidates = listOf(
            "https://cdn.example/1080-a.mp4",
            "https://cdn.example/1080-b.mp4",
            "https://cdn.example/720.mp4",
        )
        val codecs = mapOf(
            "https://cdn.example/1080-a.mp4" to StreamCodec.H264,
            "https://cdn.example/1080-b.mp4" to StreamCodec.H264,
            "https://cdn.example/720.mp4" to StreamCodec.H264,
        )
        val dimensions = mapOf(
            "https://cdn.example/1080-a.mp4" to (1922 to 1080),
            "https://cdn.example/1080-b.mp4" to (1922 to 1080),
            "https://cdn.example/720.mp4" to (1280 to 720),
        )

        val decision = FirstFrameFallbackController.decideOversizeHardwareFallback(
            candidateUrls = candidates,
            candidateIndex = 0,
            candidateCodecs = codecs,
            candidateDimensions = dimensions,
            strategy = DecoderStrategy.H264_FIRST,
            hardwareVideoLimits = hisiLimits,
            deviceSupportsHardwareHevc = true,
            actualWidth = 1922,
            actualHeight = 1080,
            actualMimeType = MimeTypes.VIDEO_H264,
            triedOversizeIndices = emptySet(),
        )
        assertNotNull(decision)
        assertEquals(2, decision!!.nextCandidateIndex)
        assertTrue(decision.toastMessage.orEmpty().contains("较低清晰度"))
    }

    @Test
    fun oversizeHardwareFallbackSwitchesToHevcWhen4kHevcSupported() {
        val mixedLimits = HardwareVideoLimits(
            h264 = VideoDimensionLimit(maxLongSide = 1920, maxShortSide = 1088),
            hevc = VideoDimensionLimit(maxLongSide = 3840, maxShortSide = 2160),
        )
        val candidates = listOf(
            "https://cdn.example/h264-oversize.mp4",
            "https://cdn.example/hevc-oversize.mp4",
        )
        val codecs = mapOf(
            "https://cdn.example/h264-oversize.mp4" to StreamCodec.H264,
            "https://cdn.example/hevc-oversize.mp4" to StreamCodec.HEVC,
        )
        val decision = FirstFrameFallbackController.decideOversizeHardwareFallback(
            candidateUrls = candidates,
            candidateIndex = 0,
            candidateCodecs = codecs,
            candidateDimensions = emptyMap(),
            strategy = DecoderStrategy.H264_FIRST,
            hardwareVideoLimits = mixedLimits,
            deviceSupportsHardwareHevc = true,
            actualWidth = 1922,
            actualHeight = 1080,
            actualMimeType = MimeTypes.VIDEO_H264,
            triedOversizeIndices = emptySet(),
        )
        assertNotNull(decision)
        assertEquals(1, decision!!.nextCandidateIndex)
        assertTrue(decision.toastMessage.orEmpty().contains("HEVC"))
    }

    @Test
    fun oversizeHardwareFallbackReturnsNullOnC10WhenNoLowerResExistsAndRespectsHopCap() {
        val c10Limits = HardwareVideoLimits(
            h264 = VideoDimensionLimit(maxLongSide = 1920, maxShortSide = 1088),
            hevc = VideoDimensionLimit(maxLongSide = 1920, maxShortSide = 1088),
        )
        val candidates = listOf(
            "https://cdn.example/h264-oversize.mp4",
            "https://cdn.example/hevc-oversize.mp4",
        )
        val codecs = mapOf(
            "https://cdn.example/h264-oversize.mp4" to StreamCodec.H264,
            "https://cdn.example/hevc-oversize.mp4" to StreamCodec.HEVC,
        )
        val noLower = FirstFrameFallbackController.decideOversizeHardwareFallback(
            candidateUrls = candidates,
            candidateIndex = 0,
            candidateCodecs = codecs,
            candidateDimensions = mapOf(
                "https://cdn.example/h264-oversize.mp4" to (1922 to 1080),
                "https://cdn.example/hevc-oversize.mp4" to (1922 to 1080),
            ),
            strategy = DecoderStrategy.H264_FIRST,
            hardwareVideoLimits = c10Limits,
            deviceSupportsHardwareHevc = true,
            actualWidth = 1922,
            actualHeight = 1080,
            actualMimeType = MimeTypes.VIDEO_H264,
            triedOversizeIndices = emptySet(),
        )
        assertNull(noLower)

        val hopCapped = FirstFrameFallbackController.decideOversizeHardwareFallback(
            candidateUrls = listOf("a", "b", "c"),
            candidateIndex = 0,
            candidateCodecs = mapOf("a" to StreamCodec.H264, "b" to StreamCodec.H264, "c" to StreamCodec.H264),
            candidateDimensions = mapOf("b" to (1280 to 720), "c" to (854 to 480)),
            strategy = DecoderStrategy.H264_FIRST,
            hardwareVideoLimits = c10Limits,
            deviceSupportsHardwareHevc = false,
            actualWidth = 1922,
            actualHeight = 1080,
            actualMimeType = MimeTypes.VIDEO_H264,
            triedOversizeIndices = setOf(0, 1),
        )
        assertNull(hopCapped)
    }

    @Test
    fun oversizeHardwareFallbackCoversStrategyCodecAndDimensionEdges() {
        val c10Limits = HardwareVideoLimits(
            h264 = VideoDimensionLimit(maxLongSide = 1920, maxShortSide = 1088),
            hevc = VideoDimensionLimit(maxLongSide = 1920, maxShortSide = 1088),
        )
        val fourKHevcLimits = HardwareVideoLimits(
            h264 = VideoDimensionLimit(maxLongSide = 1920, maxShortSide = 1088),
            hevc = VideoDimensionLimit(maxLongSide = 3840, maxShortSide = 2160),
        )

        // HEVC oversize falls back to lower-res H.264.
        val hevcToLowerH264 = FirstFrameFallbackController.decideOversizeHardwareFallback(
            candidateUrls = listOf("hevc-1922", "h264-720"),
            candidateIndex = 0,
            candidateCodecs = mapOf("hevc-1922" to StreamCodec.HEVC, "h264-720" to StreamCodec.H264),
            candidateDimensions = mapOf("hevc-1922" to (1922 to 1080), "h264-720" to (1280 to 720)),
            strategy = DecoderStrategy.SMART,
            hardwareVideoLimits = c10Limits,
            deviceSupportsHardwareHevc = true,
            actualWidth = 1922,
            actualHeight = 1080,
            actualMimeType = MimeTypes.VIDEO_H265,
            triedOversizeIndices = emptySet(),
        )
        assertEquals(1, hevcToLowerH264?.nextCandidateIndex)

        // SOFTWARE_FIRST and non-positive actual dimensions return null.
        assertNull(
            FirstFrameFallbackController.decideOversizeHardwareFallback(
                candidateUrls = listOf("a", "b"),
                candidateIndex = 0,
                candidateCodecs = mapOf("a" to StreamCodec.H264, "b" to StreamCodec.H264),
                candidateDimensions = mapOf("b" to (1280 to 720)),
                strategy = DecoderStrategy.SOFTWARE_FIRST,
                hardwareVideoLimits = c10Limits,
                deviceSupportsHardwareHevc = false,
                actualWidth = 1922,
                actualHeight = 1080,
                actualMimeType = MimeTypes.VIDEO_H264,
                triedOversizeIndices = emptySet(),
            ),
        )
        assertNull(
            FirstFrameFallbackController.decideOversizeHardwareFallback(
                candidateUrls = listOf("a", "b"),
                candidateIndex = 0,
                candidateCodecs = mapOf("a" to StreamCodec.H264, "b" to StreamCodec.H264),
                candidateDimensions = mapOf("b" to (1280 to 720)),
                strategy = DecoderStrategy.H264_FIRST,
                hardwareVideoLimits = c10Limits,
                deviceSupportsHardwareHevc = false,
                actualWidth = 0,
                actualHeight = 1080,
                actualMimeType = MimeTypes.VIDEO_H264,
                triedOversizeIndices = emptySet(),
            ),
        )

        // FORCE_H264 must never jump to HEVC in Priority 1 or Priority 2.
        assertNull(
            FirstFrameFallbackController.decideOversizeHardwareFallback(
                candidateUrls = listOf("h264-1922", "hevc-720", "hevc-1922"),
                candidateIndex = 0,
                candidateCodecs = mapOf(
                    "h264-1922" to StreamCodec.H264,
                    "hevc-720" to StreamCodec.HEVC,
                    "hevc-1922" to StreamCodec.HEVC,
                ),
                candidateDimensions = mapOf("hevc-720" to (1280 to 720), "hevc-1922" to (1922 to 1080)),
                strategy = DecoderStrategy.FORCE_H264,
                hardwareVideoLimits = fourKHevcLimits,
                deviceSupportsHardwareHevc = true,
                actualWidth = 1922,
                actualHeight = 1080,
                actualMimeType = MimeTypes.VIDEO_H264,
                triedOversizeIndices = emptySet(),
            ),
        )

        // FORCE_HEVC must never pick lower-res H.264.
        assertNull(
            FirstFrameFallbackController.decideOversizeHardwareFallback(
                candidateUrls = listOf("hevc-1922", "h264-720"),
                candidateIndex = 0,
                candidateCodecs = mapOf("hevc-1922" to StreamCodec.HEVC, "h264-720" to StreamCodec.H264),
                candidateDimensions = mapOf("h264-720" to (1280 to 720)),
                strategy = DecoderStrategy.FORCE_HEVC,
                hardwareVideoLimits = fourKHevcLimits,
                deviceSupportsHardwareHevc = true,
                actualWidth = 1922,
                actualHeight = 1080,
                actualMimeType = MimeTypes.VIDEO_H265,
                triedOversizeIndices = emptySet(),
            ),
        )

        // Priority 1 skips lower-res HEVC when device lacks hardware HEVC.
        val skipSwHevc = FirstFrameFallbackController.decideOversizeHardwareFallback(
            candidateUrls = listOf("h264-1922", "hevc-720", "h264-540"),
            candidateIndex = 0,
            candidateCodecs = mapOf(
                "h264-1922" to StreamCodec.H264,
                "hevc-720" to StreamCodec.HEVC,
                "h264-540" to StreamCodec.H264,
            ),
            candidateDimensions = mapOf("hevc-720" to (1280 to 720), "h264-540" to (960 to 540)),
            strategy = DecoderStrategy.H264_FIRST,
            hardwareVideoLimits = c10Limits,
            deviceSupportsHardwareHevc = false,
            actualWidth = 1922,
            actualHeight = 1080,
            actualMimeType = MimeTypes.VIDEO_H264,
            triedOversizeIndices = emptySet(),
        )
        assertEquals(2, skipSwHevc?.nextCandidateIndex)

        // Priority 2 skips HEVC candidate whose dimensions exceed hardwareVideoLimits.hevc.
        val skipOver4kHevc = FirstFrameFallbackController.decideOversizeHardwareFallback(
            candidateUrls = listOf("h264-1922", "hevc-4096", "hevc-1922"),
            candidateIndex = 0,
            candidateCodecs = mapOf(
                "h264-1922" to StreamCodec.H264,
                "hevc-4096" to StreamCodec.HEVC,
                "hevc-1922" to StreamCodec.HEVC,
            ),
            candidateDimensions = mapOf(
                "hevc-4096" to (4096 to 2160),
                "hevc-1922" to (1922 to 1080),
            ),
            strategy = DecoderStrategy.H264_FIRST,
            hardwareVideoLimits = fourKHevcLimits,
            deviceSupportsHardwareHevc = true,
            actualWidth = 1922,
            actualHeight = 1080,
            actualMimeType = MimeTypes.VIDEO_H264,
            triedOversizeIndices = emptySet(),
        )
        assertEquals(2, skipOver4kHevc?.nextCandidateIndex)

        // Portrait oversize 1080x1922 drops to portrait 720x1280.
        val portraitDrop = FirstFrameFallbackController.decideOversizeHardwareFallback(
            candidateUrls = listOf("p-1922", "p-1280"),
            candidateIndex = 0,
            candidateCodecs = mapOf("p-1922" to StreamCodec.H264, "p-1280" to StreamCodec.H264),
            candidateDimensions = mapOf("p-1922" to (1080 to 1922), "p-1280" to (720 to 1280)),
            strategy = DecoderStrategy.H264_FIRST,
            hardwareVideoLimits = c10Limits,
            deviceSupportsHardwareHevc = false,
            actualWidth = 1080,
            actualHeight = 1922,
            actualMimeType = MimeTypes.VIDEO_H264,
            triedOversizeIndices = emptySet(),
        )
        assertEquals(1, portraitDrop?.nextCandidateIndex)
    }

    private class FakeMediaCodecDecoderException : RuntimeException("codec init error")
    private class FakeExoTimeoutException : RuntimeException("Player release timed out.")
}
