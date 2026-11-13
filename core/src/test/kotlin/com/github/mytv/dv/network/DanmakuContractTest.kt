package com.github.mytv.dv.network

import com.github.mytv.dv.auth.SessionCookie
import com.github.mytv.dv.domain.danmaku.DanmakuAccessToken
import com.github.mytv.dv.network.dto.ApiResponseDecoder
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.*
import kotlin.test.*

class DanmakuContractTest {
    @Test fun `request uses millisecond ranges and decoder rejects ads and hidden comments`() = runBlocking<Unit> {
        val server = MockWebServer().apply { start() }
        val client = OkHttpClient()
        try {
            val api = DouyinApiClient(DouyinRequestFactory(RequestSigner { _, _ -> "signature" }, server.url("/")), SignedRequestExecutor(client))
            server.enqueue(MockResponse().setBody("""{"status_code":0,"danmaku_list":[
                {"danmaku_id":"ok","text":"弹幕","offset_time":65000,"status":1},
                {"danmaku_id":"ad","text":"广告","offset_time":65000,"status":1,"is_ad":true},
                {"danmaku_id":"hidden","text":"隐藏","status":2},
                {"danmaku_id":"invalid","text":"空时间","offset_time":-1,"status":1}
            ]}"""))
            val result = ApiResponseDecoder().decodeDanmaku(api.fetchDanmaku(SessionCookie.parse("sessionid=synthetic"),
                "v1", 60_000, 120_000, 150_000, DanmakuAccessToken("synthetic+A/B=")))
            assertEquals(listOf("ok"), result.map { it.commentId })
            assertEquals(65_000L, result.single().offsetMillis)
            val request = server.takeRequest()
            val url = request.requestUrl!!
            assertEquals("/aweme/v1/web/danmaku/get_v2/", url.encodedPath)
            assertEquals("v1", url.queryParameter("group_id"))
            assertEquals("v1", url.queryParameter("item_id"))
            assertEquals("60000", url.queryParameter("start_time"))
            assertEquals("120000", url.queryParameter("end_time"))
            assertEquals("150000", url.queryParameter("duration"))
            assertEquals("synthetic+A/B=", url.queryParameter("authentication_token"))
            assertEquals("https://www.douyin.com/video/v1", request.getHeader("Referer"))
            assertFailsWith<IllegalArgumentException> { api.fetchDanmaku(SessionCookie.parse(""), "v1", 0, 60_001, 70_000, DanmakuAccessToken("x")) }
            assertEquals(1, server.requestCount)
        } finally { client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown(); server.shutdown() }
    }

    @Test fun `both video token locations map and absent list is valid`() {
        val decoder = ApiResponseDecoder()
        val item = decoder.decodeVideoDetail(Json.parseToJsonElement("""{"aweme_detail":{"aweme_id":"v","authentication_token":"outer","video":{"authentication_token":"inner"}}}""").jsonObject)
        assertEquals("outer", item.danmakuToken!!.toRequestValue())
        assertEquals("inner", item.video!!.danmakuToken!!.toRequestValue())
        assertTrue(decoder.decodeDanmaku(buildJsonObject {}).isEmpty())
        assertFailsWith<ApiException.InvalidResponse> { decoder.decodeDanmaku(Json.parseToJsonElement("""{"danmaku_list":"invalid"}""").jsonObject) }
    }
}
