package com.github.mytv.dv.domain.playback

import com.github.mytv.dv.domain.model.VideoItem
import com.github.mytv.dv.domain.model.BitRate
import com.github.mytv.dv.domain.model.PlayAddress
import com.github.mytv.dv.domain.model.VideoMedia
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PlaybackUrlSelectorTest {
    private val selector = PlaybackUrlSelector()

    @Test
    fun `auto quality uses default address`() {
        val aweme = VideoItem(
            VideoMedia(
                bitRates = listOf(BitRate("720", PlayAddress(listOf("720-url")))),
                playAddress = PlayAddress(listOf("default-url")),
            ),
        )

        assertEquals("default-url", selector.selectPlaybackUrl(aweme, VideoQuality.AUTO))
    }

    @Test
    fun `explicit quality selects matching bitrate`() {
        val aweme = VideoItem(
            VideoMedia(
                bitRates = listOf(BitRate("h264_720", PlayAddress(listOf("720-url")))),
                playAddress = PlayAddress(listOf("default-url")),
            ),
        )

        assertEquals("720-url", selector.selectPlaybackUrl(aweme, VideoQuality.P720))
    }

    @Test
    fun `missing quality falls back to default address`() {
        val aweme = VideoItem(
            VideoMedia(playAddress = PlayAddress(listOf("default-url"))),
        )

        assertEquals("default-url", selector.selectPlaybackUrl(aweme, VideoQuality.P1080))
    }

    @Test
    fun `null video returns null`() {
        assertNull(selector.selectPlaybackUrl(VideoItem(), VideoQuality.AUTO))
    }

    @Test
    fun `https candidates take precedence over cleartext candidates`() {
        val gatewayHttps = VideoItem(
            VideoMedia(
                playAddress = PlayAddress(
                    listOf(
                        "http://www.douyin.com/aweme/v1/play/?video_id=1",
                        "https://v26.douyinvod.com/stream.mp4",
                        "https://www.douyin.com/aweme/v1/play/?video_id=1",
                    ),
                ),
            ),
        )
        assertEquals(
            "https://www.douyin.com/aweme/v1/play/?video_id=1",
            selector.selectPlaybackUrl(gatewayHttps, VideoQuality.AUTO),
        )

        val cdnHttps = VideoItem(
            VideoMedia(
                playAddress = PlayAddress(
                    listOf(
                        "http://www.douyin.com/aweme/v1/play/?video_id=2",
                        "https://v26.douyinvod.com/stream2.mp4",
                    ),
                ),
            ),
        )
        assertEquals(
            "https://v26.douyinvod.com/stream2.mp4",
            selector.selectPlaybackUrl(cdnHttps, VideoQuality.AUTO),
        )
    }

    @Test
    fun `ordered candidate and fallback urls include mirrors and secondary bitrates without duplicates`() {
        val item = VideoItem(
            VideoMedia(
                bitRates = listOf(
                    BitRate(
                        "normal_720_0",
                        PlayAddress(
                            listOf(
                                "http://v9.douyinvod.com/720-http.mp4",
                                "https://v26.douyinvod.com/720-cdn1.mp4",
                                "https://www.douyin.com/aweme/v1/play/?video_id=720",
                            ),
                        ),
                    ),
                    BitRate(
                        "normal_480_0",
                        PlayAddress(listOf("https://v26.douyinvod.com/480-cdn.mp4")),
                    ),
                ),
                playAddress = PlayAddress(
                    listOf(
                        "https://v26.douyinvod.com/720-cdn1.mp4",
                        "https://v3.douyinvod.com/default-cdn2.mp4",
                    ),
                ),
            ),
        )

        val expected720 = listOf(
            "https://www.douyin.com/aweme/v1/play/?video_id=720",
            "https://v26.douyinvod.com/720-cdn1.mp4",
            "http://v9.douyinvod.com/720-http.mp4",
            "https://v3.douyinvod.com/default-cdn2.mp4",
            "https://v26.douyinvod.com/480-cdn.mp4",
        )
        assertEquals(expected720, selector.selectPlaybackUrls(item, VideoQuality.P720))
        assertEquals(expected720.drop(1), selector.selectFallbackUrls(item, VideoQuality.P720))

        val expectedAuto = listOf(
            "https://v26.douyinvod.com/720-cdn1.mp4",
            "https://v3.douyinvod.com/default-cdn2.mp4",
            "https://www.douyin.com/aweme/v1/play/?video_id=720",
            "http://v9.douyinvod.com/720-http.mp4",
            "https://v26.douyinvod.com/480-cdn.mp4",
        )
        assertEquals(expectedAuto, selector.selectPlaybackUrls(item, VideoQuality.AUTO))
        assertEquals(expectedAuto.drop(1), selector.selectFallbackUrls(item, VideoQuality.AUTO))
    }

    @Test
    fun `decoder strategies select dual stream order according to device hevc capability`() {
        val dualItem = VideoItem(
            VideoMedia(
                bitRates = listOf(
                    BitRate(
                        gearName = "1080p",
                        playAddress = PlayAddress(listOf("https://cdn.example/h264-1080.mp4")),
                        playAddressH264 = PlayAddress(listOf("https://cdn.example/h264-1080.mp4")),
                        playAddressHevc = PlayAddress(listOf("https://cdn.example/hevc-1080.mp4")),
                    ),
                ),
                playAddress = PlayAddress(listOf("https://cdn.example/h264-default.mp4")),
                playAddressH264 = PlayAddress(listOf("https://cdn.example/h264-default.mp4")),
                playAddressHevc = PlayAddress(listOf("https://cdn.example/hevc-default.mp4")),
            ),
        )

        val smartWithHevc = selector.selectPlaybackPlan(
            item = dualItem,
            quality = VideoQuality.P1080,
            strategy = DecoderStrategy.SMART,
            deviceSupportsHardwareHevc = true,
        )
        assertEquals(
            listOf(
                PlaybackCandidate("https://cdn.example/hevc-1080.mp4", StreamCodec.HEVC),
                PlaybackCandidate("https://cdn.example/hevc-default.mp4", StreamCodec.HEVC),
                PlaybackCandidate("https://cdn.example/h264-1080.mp4", StreamCodec.H264),
                PlaybackCandidate("https://cdn.example/h264-default.mp4", StreamCodec.H264),
            ),
            smartWithHevc,
        )

        val smartWithoutHevc = selector.selectPlaybackPlan(
            item = dualItem,
            quality = VideoQuality.P1080,
            strategy = DecoderStrategy.SMART,
            deviceSupportsHardwareHevc = false,
        )
        assertEquals(
            listOf(
                PlaybackCandidate("https://cdn.example/h264-1080.mp4", StreamCodec.H264),
                PlaybackCandidate("https://cdn.example/h264-default.mp4", StreamCodec.H264),
            ),
            smartWithoutHevc,
        )

        val softwareFirst = selector.selectPlaybackPlan(
            item = dualItem,
            quality = VideoQuality.P1080,
            strategy = DecoderStrategy.SOFTWARE_FIRST,
            deviceSupportsHardwareHevc = true,
        )
        assertEquals(
            listOf(
                PlaybackCandidate("https://cdn.example/h264-1080.mp4", StreamCodec.H264),
                PlaybackCandidate("https://cdn.example/h264-default.mp4", StreamCodec.H264),
            ),
            softwareFirst,
        )

        val forceH264 = selector.selectPlaybackPlan(
            item = dualItem,
            quality = VideoQuality.AUTO,
            strategy = DecoderStrategy.FORCE_H264,
            deviceSupportsHardwareHevc = true,
        )
        assertEquals(
            listOf(
                PlaybackCandidate("https://cdn.example/h264-default.mp4", StreamCodec.H264),
                PlaybackCandidate("https://cdn.example/h264-1080.mp4", StreamCodec.H264),
            ),
            forceH264,
        )

        val forceHevc = selector.selectPlaybackPlan(
            item = dualItem,
            quality = VideoQuality.AUTO,
            strategy = DecoderStrategy.FORCE_HEVC,
            deviceSupportsHardwareHevc = false,
        )
        assertEquals(
            listOf(
                PlaybackCandidate("https://cdn.example/hevc-default.mp4", StreamCodec.HEVC),
                PlaybackCandidate("https://cdn.example/hevc-1080.mp4", StreamCodec.HEVC),
            ),
            forceHevc,
        )

        val h264First = selector.selectPlaybackPlan(
            item = dualItem,
            quality = VideoQuality.P1080,
            strategy = DecoderStrategy.H264_FIRST,
            deviceSupportsHardwareHevc = true,
        )
        assertEquals(
            listOf(
                PlaybackCandidate("https://cdn.example/h264-1080.mp4", StreamCodec.H264),
                PlaybackCandidate("https://cdn.example/h264-default.mp4", StreamCodec.H264),
                PlaybackCandidate("https://cdn.example/hevc-1080.mp4", StreamCodec.HEVC),
                PlaybackCandidate("https://cdn.example/hevc-default.mp4", StreamCodec.HEVC),
            ),
            h264First,
        )
    }

    @Test
    fun `force strategies respect strict exclusion when only opposite explicit stream exists`() {
        val hevcOnlyItem = VideoItem(
            VideoMedia(
                bitRates = listOf(
                    BitRate(
                        gearName = "normal_720",
                        playAddress = PlayAddress(listOf("https://cdn.example/only-hevc.mp4")),
                        playAddressHevc = PlayAddress(listOf("https://cdn.example/only-hevc.mp4")),
                    ),
                ),
            ),
        )
        assertEquals(
            emptyList(),
            selector.selectPlaybackPlan(hevcOnlyItem, VideoQuality.AUTO, DecoderStrategy.FORCE_H264, true),
        )
        assertEquals(
            listOf(PlaybackCandidate("https://cdn.example/only-hevc.mp4", StreamCodec.HEVC, 1280, 720)),
            selector.selectPlaybackPlan(hevcOnlyItem, VideoQuality.AUTO, DecoderStrategy.SMART, false),
        )
        assertEquals(
            listOf(PlaybackCandidate("https://cdn.example/only-hevc.mp4", StreamCodec.HEVC, 1280, 720)),
            selector.selectPlaybackPlan(hevcOnlyItem, VideoQuality.AUTO, DecoderStrategy.H264_FIRST, true),
        )
    }

    @Test
    fun `oversize 1922x1080 is demoted below hardware-safe 720p while portrait 1080x1920 stays primary`() {
        val hisiLimits = HardwareVideoLimits(
            h264 = VideoDimensionLimit(maxLongSide = 1920, maxShortSide = 1088),
            hevc = VideoDimensionLimit(maxLongSide = 1920, maxShortSide = 1088),
        )
        val fourKLimits = HardwareVideoLimits(
            h264 = VideoDimensionLimit(maxLongSide = 4096, maxShortSide = 2160),
            hevc = VideoDimensionLimit(maxLongSide = 4096, maxShortSide = 2160),
        )

        val oversizeItem = VideoItem(
            VideoMedia(
                width = 1922,
                height = 1080,
                playAddressH264 = PlayAddress(listOf("https://cdn.example/1922x1080.mp4"), width = 1922, height = 1080),
                bitRates = listOf(
                    BitRate(
                        gearName = "normal_1080_7200",
                        playAddressH264 = PlayAddress(listOf("https://cdn.example/1080-high.mp4")),
                    ),
                    BitRate(
                        gearName = "normal_720_0",
                        playAddressH264 = PlayAddress(listOf("https://cdn.example/720.mp4"), width = 1280, height = 720),
                    ),
                    BitRate(
                        gearName = "lower_540_0",
                        playAddressH264 = PlayAddress(listOf("https://cdn.example/540-inferred.mp4")),
                    ),
                ),
            ),
        )

        val hisiPlan = selector.selectPlaybackUrls(
            item = oversizeItem,
            quality = VideoQuality.AUTO,
            strategy = DecoderStrategy.H264_FIRST,
            deviceSupportsHardwareHevc = false,
            hardwareVideoLimits = hisiLimits,
        )
        assertEquals(
            listOf(
                "https://cdn.example/720.mp4",
                "https://cdn.example/540-inferred.mp4",
                "https://cdn.example/1922x1080.mp4",
                "https://cdn.example/1080-high.mp4",
            ),
            hisiPlan,
        )

        // On 4K boxes or SOFTWARE_FIRST, 1922x1080 remains primary.
        assertEquals(
            "https://cdn.example/1922x1080.mp4",
            selector.selectPlaybackUrls(
                item = oversizeItem,
                quality = VideoQuality.AUTO,
                strategy = DecoderStrategy.H264_FIRST,
                deviceSupportsHardwareHevc = false,
                hardwareVideoLimits = fourKLimits,
            ).first(),
        )
        assertEquals(
            "https://cdn.example/1922x1080.mp4",
            selector.selectPlaybackUrls(
                item = oversizeItem,
                quality = VideoQuality.AUTO,
                strategy = DecoderStrategy.SOFTWARE_FIRST,
                deviceSupportsHardwareHevc = false,
                hardwareVideoLimits = hisiLimits,
            ).first(),
        )

        // Normal portrait 1080x1920 fits 1920x1088 in transposed orientation and must NOT be downgraded.
        val portrait1080p = VideoItem(
            VideoMedia(
                width = 1080,
                height = 1920,
                playAddressH264 = PlayAddress(listOf("https://cdn.example/portrait-1080.mp4"), width = 1080, height = 1920),
                bitRates = listOf(
                    BitRate(
                        gearName = "normal_720_0",
                        playAddressH264 = PlayAddress(listOf("https://cdn.example/portrait-720.mp4"), width = 720, height = 1280),
                    ),
                ),
            ),
        )
        assertEquals(
            "https://cdn.example/portrait-1080.mp4",
            selector.selectPlaybackUrls(
                item = portrait1080p,
                quality = VideoQuality.AUTO,
                strategy = DecoderStrategy.H264_FIRST,
                deviceSupportsHardwareHevc = false,
                hardwareVideoLimits = hisiLimits,
            ).first(),
        )

        // Device with H.264 HW cap (1920x1088) and NO hardware HEVC (hevc == null):
        // oversize dual-codec video must NOT promote HEVC ahead of H.264.
        val h264OnlyDeviceLimits = HardwareVideoLimits(
            h264 = VideoDimensionLimit(maxLongSide = 1920, maxShortSide = 1088),
            hevc = null,
        )
        val oversizeDualOnly = VideoItem(
            VideoMedia(
                width = 1922,
                height = 1080,
                playAddressH264 = PlayAddress(listOf("https://cdn.example/oversize-h264.mp4"), width = 1922, height = 1080),
                playAddressHevc = PlayAddress(listOf("https://cdn.example/oversize-hevc.mp4"), width = 1922, height = 1080),
            ),
        )
        assertEquals(
            listOf(
                "https://cdn.example/oversize-h264.mp4",
                "https://cdn.example/oversize-hevc.mp4",
            ),
            selector.selectPlaybackUrls(
                item = oversizeDualOnly,
                quality = VideoQuality.AUTO,
                strategy = DecoderStrategy.H264_FIRST,
                deviceSupportsHardwareHevc = false,
                hardwareVideoLimits = h264OnlyDeviceLimits,
            ),
        )
    }

    @Test
    fun `selectPlaybackPlan propagates explicit and inferred candidate dimensions`() {
        val item = VideoItem(
            VideoMedia(
                width = 1922,
                height = 1080,
                playAddressH264 = PlayAddress(listOf("https://cdn.example/1922.mp4"), width = 1922, height = 1080),
                bitRates = listOf(
                    BitRate(
                        gearName = "normal_720_0",
                        playAddressH264 = PlayAddress(listOf("https://cdn.example/720.mp4"), width = 1280, height = 720),
                    ),
                    BitRate(
                        gearName = "lower_540_0",
                        playAddressH264 = PlayAddress(listOf("https://cdn.example/540.mp4")),
                    ),
                ),
            ),
        )
        val plan = selector.selectPlaybackPlan(
            item = item,
            quality = VideoQuality.AUTO,
            strategy = DecoderStrategy.H264_FIRST,
            deviceSupportsHardwareHevc = false,
            hardwareVideoLimits = HardwareVideoLimits(
                h264 = VideoDimensionLimit(maxLongSide = 1920, maxShortSide = 1088),
            ),
        )
        assertEquals(
            listOf(
                PlaybackCandidate("https://cdn.example/720.mp4", StreamCodec.H264, 1280, 720),
                PlaybackCandidate("https://cdn.example/540.mp4", StreamCodec.H264, 960, 540),
                PlaybackCandidate("https://cdn.example/1922.mp4", StreamCodec.H264, 1922, 1080),
            ),
            plan,
        )
    }
}
