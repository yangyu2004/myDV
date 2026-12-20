package com.github.mytv.dv.feature.player

import androidx.compose.ui.text.font.FontWeight
import com.github.mytv.dv.feature.auth.extractAuthenticatedDouyinCookie
import com.github.mytv.dv.feature.auth.parseChromiumMajorVersion
import com.github.mytv.dv.playback.MediaTypeResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

class DouyinPlayerFastStartAndOverlayTest {
    private val shanghaiZone: ZoneId = ZoneId.of("Asia/Shanghai")

    @Test
    fun douyinVodHostsAndVideoMimeQuerySkipHttpTypeProbeWhilePreservingHls() {
        val vodByHost = MediaTypeResolver.inferFromHostAndQuery(
            host = "v26-web.douyinvod.com",
            path = "/abc123/video/tos/cn/tos-cn-ve-15/item/",
            mimeTypeParam = null,
        )
        assertNotNull(vodByHost)
        assertFalse(vodByHost!!.isHls)

        for (host in listOf("v3-dy.bytevcloudcdn.com", "v9.zjcdn.com", "play.volcvideo.com")) {
            val resolved = MediaTypeResolver.inferFromHostAndQuery(
                host = host,
                path = "/stream/opaque-token",
                mimeTypeParam = null,
            )
            assertNotNull("Expected fast progressive resolution for $host", resolved)
            assertFalse(resolved!!.isHls)
        }

        val vodByMimeQuery = MediaTypeResolver.inferFromHostAndQuery(
            host = "unknown-cdn.example.net",
            path = "/aweme/v1/play/",
            mimeTypeParam = "video_mp4",
        )
        assertNotNull(vodByMimeQuery)
        assertFalse(vodByMimeQuery!!.isHls)

        for (gatewayHost in listOf("www.douyin.com", "douyin.com", "www.iesdouyin.com", "aweme.snssdk.com.amemv.com")) {
            val gatewayVod = MediaTypeResolver.inferFromHostAndQuery(
                host = gatewayHost,
                path = "/aweme/v1/play/",
                mimeTypeParam = null,
            )
            assertNotNull("Expected fast progressive resolution for gateway $gatewayHost", gatewayVod)
            assertFalse(gatewayVod!!.isHls)
        }

        val gatewayWithoutTrailingSlash = MediaTypeResolver.inferFromHostAndQuery(
            host = "www.douyin.com",
            path = "/aweme/v1/play",
            mimeTypeParam = null,
        )
        assertNotNull(gatewayWithoutTrailingSlash)
        assertFalse(gatewayWithoutTrailingSlash!!.isHls)

        val gatewayHlsOverride = MediaTypeResolver.inferFromHostAndQuery(
            host = "www.douyin.com",
            path = "/aweme/v1/play/playlist.m3u8",
            mimeTypeParam = null,
        )
        assertNotNull(gatewayHlsOverride)
        assertTrue(gatewayHlsOverride!!.isHls)

        val gatewayHlsMimeQuery = MediaTypeResolver.inferFromHostAndQuery(
            host = "www.douyin.com",
            path = "/aweme/v1/play/",
            mimeTypeParam = "application/vnd.apple.mpegurl",
        )
        assertNotNull(gatewayHlsMimeQuery)
        assertTrue(gatewayHlsMimeQuery!!.isHls)

        val vodHostHlsMimeQuery = MediaTypeResolver.inferFromHostAndQuery(
            host = "v26-web.douyinvod.com",
            path = "/abc/stream",
            mimeTypeParam = "hls_m3u8",
        )
        assertNotNull(vodHostHlsMimeQuery)
        assertTrue(vodHostHlsMimeQuery!!.isHls)

        val nonPlayDouyinPath = MediaTypeResolver.inferFromHostAndQuery(
            host = "www.douyin.com",
            path = "/webcast/stream",
            mimeTypeParam = null,
        )
        assertNull(nonPlayDouyinPath)

        val liveHlsOnVodCdn = MediaTypeResolver.inferFromHostAndQuery(
            host = "live.douyinvod.com",
            path = "/live/stream-123.m3u8",
            mimeTypeParam = null,
        )
        assertNotNull(liveHlsOnVodCdn)
        assertTrue(liveHlsOnVodCdn!!.isHls)

        val unknownOpaque = MediaTypeResolver.inferFromHostAndQuery(
            host = "unknown-cdn.example.net",
            path = "/opaque/stream",
            mimeTypeParam = "application_octet",
        )
        assertNull(unknownOpaque)
    }

    @Test
    fun publishDateUsesAsiaShanghaiCurrentYearWithoutHardcodedDates() {
        val nowInstant = Instant.now()
        val nowShanghai = nowInstant.atZone(shanghaiZone)

        val sameYearDate = ZonedDateTime.of(nowShanghai.year, 8, 26, 14, 30, 0, 0, shanghaiZone)
        val crossYearDate = ZonedDateTime.of(nowShanghai.year - 1, 12, 31, 23, 55, 0, 0, shanghaiZone)

        assertEquals(
            "8月26日",
            formatDouyinPublishDateJavaTime(sameYearDate.toEpochSecond(), nowInstant),
        )
        assertEquals(
            "${nowShanghai.year - 1}年12月31日",
            formatDouyinPublishDateJavaTime(crossYearDate.toEpochSecond(), nowInstant),
        )
        assertEquals(
            "8月26日",
            formatDouyinPublishDateCalendar(sameYearDate.toEpochSecond(), nowInstant.toEpochMilli()),
        )
        assertEquals(
            "${nowShanghai.year - 1}年12月31日",
            formatDouyinPublishDateCalendar(crossYearDate.toEpochSecond(), nowInstant.toEpochMilli()),
        )
        assertNull(formatDouyinPublishDateJavaTime(0L, nowInstant))
        assertNull(formatDouyinPublishDateCalendar(-5L, nowInstant.toEpochMilli()))
        assertNull(formatDouyinPublishDateJavaTime(Long.MAX_VALUE, nowInstant))
        assertNull(formatDouyinPublishDateCalendar(Long.MAX_VALUE, nowInstant.toEpochMilli()))
    }

    @Test
    fun descriptionAnnotatedStringHighlightsHashtagTopicsInWarmGold() {
        val text = "今晚看投影仪沉浸测试 #抖音网页版 #AndroidTV 真丝滑"
        val annotated = buildDouyinDescriptionAnnotatedString(text)
        assertEquals(text, annotated.text)
        assertEquals(2, annotated.spanStyles.size)

        val firstSpan = annotated.spanStyles[0]
        assertEquals("#抖音网页版", text.substring(firstSpan.start, firstSpan.end))
        assertEquals(DouyinWebColors.TopicGold, firstSpan.item.color)
        assertEquals(FontWeight.SemiBold, firstSpan.item.fontWeight)

        val secondSpan = annotated.spanStyles[1]
        assertEquals("#AndroidTV", text.substring(secondSpan.start, secondSpan.end))
        assertEquals(DouyinWebColors.TopicGold, secondSpan.item.color)
    }

    @Test
    fun webQrLoginCookieExtractionAndChromiumMajorDetectionWorkCleanly() {
        assertEquals(
            66,
            parseChromiumMajorVersion(
                "Mozilla/5.0 (Linux; Android 9; Projector) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/66.0.3359.158 Mobile Safari/537.36",
            ),
        )
        assertEquals(
            126,
            parseChromiumMajorVersion(
                "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.6478.122 Safari/537.36",
            ),
        )
        assertNull(parseChromiumMajorVersion(null))

        assertNull(
            extractAuthenticatedDouyinCookie(
                "ttwid=1%7Cabc; s_v_web_id=verify_123",
                "passport_csrf_token=csrf_456; sessionid=deleted",
            ),
        )

        val merged = extractAuthenticatedDouyinCookie(
            "ttwid=1%7Cabc; passport_csrf_token=csrf_main",
            "passport_csrf_token=csrf_sso; sessionid_ss=real_sso_token; sid_tt=sid_123",
        )
        assertNotNull(merged)
        assertEquals("real_sso_token", merged!!.getValue("sessionid_ss"))
        assertEquals("1%7Cabc", merged.getValue("ttwid"))
        assertEquals("sid_123", merged.getValue("sid_tt"))
    }

    @Test
    fun playerClockTimeFormatsZeroPaddedHoursAndMinutesInAsiaShanghai() {
        val baseDay = ZonedDateTime.now(shanghaiZone).withSecond(42).withNano(0)
        val midnightWindow = baseDay.withHour(0).withMinute(5).toInstant()
        val eveningWindow = baseDay.withHour(21).withMinute(9).toInstant()

        assertEquals("00:05", formatPlayerClockTimeJavaTime(midnightWindow))
        assertEquals("00:05", formatPlayerClockTimeCalendar(midnightWindow.toEpochMilli()))
        assertEquals("21:09", formatPlayerClockTimeJavaTime(eveningWindow))
        assertEquals("21:09", formatPlayerClockTimeCalendar(eveningWindow.toEpochMilli()))
    }
}
