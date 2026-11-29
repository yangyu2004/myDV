package com.github.mytv.dv.playback

import com.github.mytv.dv.domain.playback.DecoderStrategy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DecoderCapabilityCheckerTest {
    @After
    fun tearDown() {
        DecoderCapabilityChecker.codecListReader = null
        DecoderCapabilityChecker.resetCacheForTests()
    }

    @Test
    fun hardwareHevcRequiresNonEncoderNonSoftwareCodecSupporting1080p() {
        DecoderCapabilityChecker.codecListReader = DecoderCapabilityChecker.CodecListReader {
            listOf(
                DecoderCapabilityChecker.CodecCapabilityDescriptor(
                    name = "OMX.google.hevc.decoder",
                    mimeTypes = setOf("video/hevc"),
                    isEncoder = false,
                    isHardwareAccelerated = false,
                    isSoftwareOnly = true,
                    supports1080p = true,
                ),
                DecoderCapabilityChecker.CodecCapabilityDescriptor(
                    name = "OMX.amlogic.hevc.decoder.awesome",
                    mimeTypes = setOf("video/hevc"),
                    isEncoder = true,
                    isHardwareAccelerated = true,
                    isSoftwareOnly = false,
                    supports1080p = true,
                ),
                DecoderCapabilityChecker.CodecCapabilityDescriptor(
                    name = "OMX.lowend.hevc.720p",
                    mimeTypes = setOf("video/hevc"),
                    isEncoder = false,
                    isHardwareAccelerated = true,
                    isSoftwareOnly = false,
                    supports1080p = false,
                ),
            )
        }

        val summary = DecoderCapabilityChecker.inspectHevcSupport()
        assertFalse(summary.supportsHardwareHevc1080p)
        assertTrue(summary.supportsAnyHevc)
        assertFalse(DecoderCapabilityChecker.supportsHardwareHevc())

        DecoderCapabilityChecker.codecListReader = DecoderCapabilityChecker.CodecListReader {
            listOf(
                DecoderCapabilityChecker.CodecCapabilityDescriptor(
                    name = "c2.mtk.hevc.decoder",
                    mimeTypes = setOf("video/hevc"),
                    isEncoder = false,
                    isHardwareAccelerated = true,
                    isSoftwareOnly = false,
                    supports1080p = true,
                ),
            )
        }
        assertTrue(DecoderCapabilityChecker.supportsHardwareHevc())
    }

    @Test
    fun noHevcDecoderAtAllReportsBothFlagsFalse() {
        DecoderCapabilityChecker.codecListReader = DecoderCapabilityChecker.CodecListReader {
            listOf(
                DecoderCapabilityChecker.CodecCapabilityDescriptor(
                    name = "OMX.mtk.video.decoder.avc",
                    mimeTypes = setOf("video/avc"),
                    isEncoder = false,
                    isHardwareAccelerated = true,
                    isSoftwareOnly = false,
                    supports1080p = true,
                ),
            )
        }
        val summary = DecoderCapabilityChecker.inspectHevcSupport()
        assertFalse(summary.supportsHardwareHevc1080p)
        assertFalse(summary.supportsAnyHevc)
    }

    @Test
    fun selectOrderedDecodersReordersForSoftwareFirstHardwareFirstAndFallback() {
        val hw = "OMX.qcom.video.decoder.hevc"
        val sw = "OMX.google.hevc.decoder"
        val c2Sw = "c2.android.hevc.decoder"
        val input = listOf(hw, sw, c2Sw)

        val isSw: (String) -> Boolean = { DecoderCapabilityChecker.isSoftwareCodecName(it) }
        val isHw: (String) -> Boolean = { !DecoderCapabilityChecker.isSoftwareCodecName(it) }

        assertEquals(
            listOf(sw, c2Sw, hw),
            DecoderCapabilityChecker.selectOrderedDecoders(
                defaultInfos = input,
                strategy = DecoderStrategy.SOFTWARE_FIRST,
                useSoftwareFallback = false,
                isSoftware = isSw,
                isHardware = isHw,
            ),
        )
        assertEquals(
            listOf(hw, sw, c2Sw),
            DecoderCapabilityChecker.selectOrderedDecoders(
                defaultInfos = input,
                strategy = DecoderStrategy.HARDWARE_FIRST,
                useSoftwareFallback = false,
                isSoftware = isSw,
                isHardware = isHw,
            ),
        )
        assertEquals(
            listOf(hw, sw, c2Sw),
            DecoderCapabilityChecker.selectOrderedDecoders(
                defaultInfos = input,
                strategy = DecoderStrategy.H264_FIRST,
                useSoftwareFallback = false,
                isSoftware = isSw,
                isHardware = isHw,
            ),
        )
        assertEquals(
            listOf(sw, c2Sw),
            DecoderCapabilityChecker.selectOrderedDecoders(
                defaultInfos = input,
                strategy = DecoderStrategy.SMART,
                useSoftwareFallback = true,
                isSoftware = isSw,
                isHardware = isHw,
            ),
        )
    }

    @Test
    fun evaluateHardwareVideoLimitsPicksMaxHardwareDecoderBoundsAndIgnoresEncodersAndSoftware() {
        DecoderCapabilityChecker.codecListReader = DecoderCapabilityChecker.CodecListReader {
            listOf(
                DecoderCapabilityChecker.CodecCapabilityDescriptor(
                    name = "OMX.google.h264.decoder",
                    mimeTypes = setOf("video/avc"),
                    isEncoder = false,
                    isHardwareAccelerated = false,
                    isSoftwareOnly = true,
                    supports1080p = false,
                    maxSizeByMime = mapOf("video/avc" to com.github.mytv.dv.domain.playback.VideoDimensionLimit(4096, 2160)),
                ),
                DecoderCapabilityChecker.CodecCapabilityDescriptor(
                    name = "OMX.hisi.video.encoder.avc",
                    mimeTypes = setOf("video/avc"),
                    isEncoder = true,
                    isHardwareAccelerated = true,
                    isSoftwareOnly = false,
                    supports1080p = false,
                    maxSizeByMime = mapOf("video/avc" to com.github.mytv.dv.domain.playback.VideoDimensionLimit(3840, 2160)),
                ),
                DecoderCapabilityChecker.CodecCapabilityDescriptor(
                    name = "OMX.hisi.video.decoder.avc",
                    mimeTypes = setOf("video/avc"),
                    isEncoder = false,
                    isHardwareAccelerated = true,
                    isSoftwareOnly = false,
                    supports1080p = false,
                    maxSizeByMime = mapOf("video/avc" to com.github.mytv.dv.domain.playback.VideoDimensionLimit(1920, 1088)),
                ),
                DecoderCapabilityChecker.CodecCapabilityDescriptor(
                    name = "OMX.hisi.video.decoder.hevc",
                    mimeTypes = setOf("video/hevc"),
                    isEncoder = false,
                    isHardwareAccelerated = true,
                    isSoftwareOnly = false,
                    supports1080p = true,
                    maxSizeByMime = mapOf("video/hevc" to com.github.mytv.dv.domain.playback.VideoDimensionLimit(1920, 1088)),
                ),
            )
        }

        val limits = DecoderCapabilityChecker.inspectHardwareVideoLimits()
        assertEquals(1920, limits.h264?.maxLongSide)
        assertEquals(1088, limits.h264?.maxShortSide)
        assertTrue(limits.h264!!.supports(1920, 1080))
        assertTrue(limits.h264!!.supports(1080, 1920))
        assertFalse(limits.h264!!.supports(1922, 1080))
        assertEquals(1920, limits.hevc?.maxLongSide)
    }

    @Test
    fun filterDecodersExcludesOversizeHardwareCodecOnlyWhenSoftwareAlternativeExists() {
        data class FakeCodec(val name: String, val isSw: Boolean, val supportsSize: Boolean)

        val hisi = FakeCodec("OMX.hisi.video.decoder.avc", isSw = false, supportsSize = false)
        val google = FakeCodec("OMX.google.h264.decoder", isSw = true, supportsSize = false)

        // 1922x1080 unsupported by hardware -> software decoder takes over so hardware OMX cannot deadlock.
        val filteredOversize = DecoderCapabilityChecker.filterDecodersForVideoFormat(
            orderedInfos = listOf(hisi, google),
            width = 1922,
            height = 1080,
            useSoftwareFallback = false,
            isSoftware = { it.isSw },
            isHardware = { !it.isSw },
            supportsHardwareSize = { it.supportsSize },
        )
        assertEquals(listOf(google), filteredOversize)

        // Normal 1080x1920 supported by hardware -> hardware decoder stays first.
        val hisiOk = hisi.copy(supportsSize = true)
        val filteredNormal = DecoderCapabilityChecker.filterDecodersForVideoFormat(
            orderedInfos = listOf(hisiOk, google),
            width = 1080,
            height = 1920,
            useSoftwareFallback = false,
            isSoftware = { it.isSw },
            isHardware = { !it.isSw },
            supportsHardwareSize = { it.supportsSize },
        )
        assertEquals(listOf(hisiOk, google), filteredNormal)

        // If no software decoder exists, keep original list rather than failing with empty list.
        val filteredNoSw = DecoderCapabilityChecker.filterDecodersForVideoFormat(
            orderedInfos = listOf(hisi),
            width = 1922,
            height = 1080,
            useSoftwareFallback = false,
            isSoftware = { it.isSw },
            isHardware = { !it.isSw },
            supportsHardwareSize = { it.supportsSize },
        )
        assertEquals(listOf(hisi), filteredNoSw)
    }

    @Test
    fun shouldDiscardCodecForFormatChangePreventsOversizeReuseAndStickySoftwareMode() {
        // Switching from normal HW video into oversize 1922x1080 must discard HW codec when SW or another HW can handle it.
        assertTrue(
            DecoderCapabilityChecker.shouldDiscardCodecForFormatChange(
                strategy = DecoderStrategy.H264_FIRST,
                useSoftwareFallback = false,
                activeIsSoftware = false,
                activeSupportsNewSize = false,
                hasSupportedHardwareForNewFormat = false,
                hasSoftwareAlternative = true,
            ),
        )
        assertTrue(
            DecoderCapabilityChecker.shouldDiscardCodecForFormatChange(
                strategy = DecoderStrategy.H264_FIRST,
                useSoftwareFallback = false,
                activeIsSoftware = false,
                activeSupportsNewSize = false,
                hasSupportedHardwareForNewFormat = true,
                hasSoftwareAlternative = false,
            ),
        )
        // Switching from oversize SW video back to normal 1080p must discard SW codec to reclaim HW decoding.
        assertTrue(
            DecoderCapabilityChecker.shouldDiscardCodecForFormatChange(
                strategy = DecoderStrategy.H264_FIRST,
                useSoftwareFallback = false,
                activeIsSoftware = true,
                activeSupportsNewSize = true,
                hasSupportedHardwareForNewFormat = true,
                hasSoftwareAlternative = true,
            ),
        )
        // Under SOFTWARE_FIRST or active useSoftwareFallback, keep SW codec without unnecessary churn.
        assertFalse(
            DecoderCapabilityChecker.shouldDiscardCodecForFormatChange(
                strategy = DecoderStrategy.SOFTWARE_FIRST,
                useSoftwareFallback = false,
                activeIsSoftware = true,
                activeSupportsNewSize = true,
                hasSupportedHardwareForNewFormat = true,
                hasSoftwareAlternative = true,
            ),
        )
        assertFalse(
            DecoderCapabilityChecker.shouldDiscardCodecForFormatChange(
                strategy = DecoderStrategy.H264_FIRST,
                useSoftwareFallback = true,
                activeIsSoftware = true,
                activeSupportsNewSize = true,
                hasSupportedHardwareForNewFormat = true,
                hasSoftwareAlternative = true,
            ),
        )
    }
}
