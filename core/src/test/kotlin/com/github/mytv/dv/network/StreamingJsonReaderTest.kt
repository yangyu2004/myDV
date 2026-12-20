package com.github.mytv.dv.network

import com.github.mytv.dv.network.dto.ApiResponseDecoder
import com.github.mytv.dv.network.dto.StreamingFeedJsonParser
import java.io.StringReader
import kotlin.test.*

class StreamingJsonReaderTest {
    private val decoder = ApiResponseDecoder()

    @Test fun `streaming video page isolates dirty entries malformed author and malformed bitrates`() {
        val raw = """{
          "status_code": 0,
          "has_more": 0,
          "max_cursor": "-1",
          "aweme_list": [
            "malformed-card",
            null,
            123,
            {"desc": "missing-id"},
            {"aweme_id": ""},
            {"aweme_id": 7390001, "desc": "hello\u0020\uD83D\uDE00", "create_time": "1700000000",
             "video": {
               "duration": 1.23e3,
               "bit_rate": ["bad", null, {"gear_name": "h264_720", "play_addr": {"url_list": ["https://example.test/720.mp4"]}}],
               "play_addr": "invalid-object"
             },
             "author": "not-an-object",
             "statistics": {"digg_count": "24", "play_count": -5}},
            {"aweme_id": "v2", "author": {"uid": "u2", "sec_uid": ""}, "video": "not-an-object"},
            {"aweme_id": "v3", "author": {"uid": "u3", "sec_uid": "s3", "nickname": "ok", "avatar_thumb": [], "follower_count": "99"}}
          ]
        }"""
        val page = decoder.mapVideoPage(StreamingFeedJsonParser.parseVideoPage(StringReader(raw)))
        assertFalse(page.hasMore)
        assertEquals(0L, page.nextCursor)
        assertEquals(listOf("7390001", "v2", "v3"), page.items.map { it.videoId })

        val first = page.items[0]
        assertEquals("hello \uD83D\uDE00", first.description)
        assertEquals(1230L, first.video!!.durationMillis)
        assertEquals(1, first.video.bitRates.size)
        assertNull(first.author)
        assertEquals(24L, first.statistics.likeCount)
        assertEquals(-5L, first.statistics.playCount)

        assertNull(page.items[1].author)
        assertNull(page.items[1].video)

        assertEquals("ok", page.items[2].author!!.nickname)
        assertEquals(99L, page.items[2].author!!.followerCount)
    }

    @Test fun `streaming video page rejects malformed aweme_list without leaking body`() {
        val raw = """{"status_code":0,"aweme_list":"synthetic-secret"}"""
        val dto = StreamingFeedJsonParser.parseVideoPage(StringReader(raw))
        assertEquals(0, dto.statusCode)
        assertTrue(dto.malformedVideos)
        val err = assertFailsWith<ApiException.InvalidResponse> { decoder.mapVideoPage(dto) }
        assertFalse(err.toString().contains("synthetic-secret"))
    }

    @Test fun `streaming recommendations preserve hasMore for dirty-only cards and tolerate bad cards`() {
        val raw = """{
          "status_code": 0,
          "has_more": 1,
          "cards": [
            "bad-card",
            null,
            {"aweme": "not-json"},
            {"aweme_info": {"aweme_id": "live-1", "aweme_type": 101}}
          ]
        }"""
        val page = decoder.mapRecommendations(StreamingFeedJsonParser.parseRecommendations(StringReader(raw)), 4L)
        assertTrue(page.items.isEmpty())
        assertEquals(5L, page.nextCursor)
        assertTrue(page.hasMore)
    }

    @Test fun `streaming search preserves verify_check when data contains malformed items`() {
        val raw = """{
          "status_code": 0,
          "data": ["bad", null, {"aweme_info": "bad"}, {"aweme_info": []}],
          "search_nil_info": {"search_nil_type": "verify_check"}
        }"""
        assertFailsWith<ApiException.VerificationRequired> {
            decoder.mapSearchResults(StreamingFeedJsonParser.parseSearchResults(StringReader(raw)))
        }
    }

    @Test fun `strict RFC 8259 rejects unquoted keys trailing commas trailing garbage and deep nesting`() {
        val invalidInputs = listOf(
            """{status_code:0}""",
            """{"status_code":0,}""",
            """{"status_code":0,"aweme_list":[1,]}""",
            """{"status_code":0} trailing""",
            """{"status_code":0,"n":01}""",
            """{"status_code":0,"n":1.}""",
            """{"status_code":0,"s":"bad\escape"}""",
            """{"status_code":0,"s":"raw${'\n'}newline"}""",
            """{"status_code":0,"deep":${"[".repeat(130)}${"]".repeat(130)}}""",
        )
        for (bad in invalidInputs) {
            assertFailsWith<ApiException.InvalidResponse>("Expected failure for: ${bad.take(40)}") {
                StreamingFeedJsonParser.parseVideoPage(StringReader(bad))
            }
        }
    }
}
