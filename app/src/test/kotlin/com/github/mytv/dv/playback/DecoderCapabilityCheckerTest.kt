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
}
