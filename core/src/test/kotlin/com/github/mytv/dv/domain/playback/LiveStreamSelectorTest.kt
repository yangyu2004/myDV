package com.github.mytv.dv.domain.playback

import com.github.mytv.dv.domain.model.LiveRoom
import kotlin.test.*

class LiveStreamSelectorTest {
    private fun room(hls: Map<String, String>, flv: Map<String, String>) =
        LiveRoom("room", "live", emptyList(), "", null, hls, flv, 2)

    @Test fun `hls takes precedence over flv`() {
        assertEquals("https://example.test/live.m3u8", LiveStreamSelector().selectStreamUrl(room(
            linkedMapOf("HD1" to "https://example.test/live.m3u8"), mapOf("SD1" to "https://example.test/live.flv"))))
    }

    @Test fun `invalid hls falls back to playable flv`() {
        assertEquals("https://example.test/live.flv", LiveStreamSelector().selectStreamUrl(room(
            mapOf("HD1" to "file:///private/example"), mapOf("SD1" to "https://example.test/live.flv"))))
    }

    @Test fun `missing or invalid addresses are unavailable`() {
        assertNull(LiveStreamSelector().selectStreamUrl(room(emptyMap(), emptyMap())))
        assertNull(LiveStreamSelector().selectStreamUrl(room(mapOf("HD1" to "https://"), emptyMap())))
    }

    @Test fun `selectStreamUrls orders by quality upgrades known tls cdns and keeps flv fallback`() {
        val targetRoom = room(
            hls = linkedMapOf(
                "SD1" to "http://pull-hls.douyincdn.com/live/sd.m3u8",
                "FULL_HD1" to "http://pull-hls.douyincdn.com/live/fhd.m3u8",
                "HD1" to "https://pull-hls.douyinliving.com/live/hd.m3u8",
            ),
            flv = linkedMapOf(
                "FULL_HD1" to "http://pull-flv.douyincdn.com/live/fhd.flv",
            ),
        )
        val p720 = LiveStreamSelector().selectStreamUrls(targetRoom, VideoQuality.P720)
        assertEquals("https://pull-hls.douyinliving.com/live/hd.m3u8", p720.first())
        assertTrue(p720.indexOf("https://pull-hls.douyincdn.com/live/fhd.m3u8") < p720.indexOf("http://pull-hls.douyincdn.com/live/fhd.m3u8"))
        assertTrue(p720.indexOf("http://pull-hls.douyincdn.com/live/sd.m3u8") < p720.indexOf("https://pull-flv.douyincdn.com/live/fhd.flv"))
    }
}
