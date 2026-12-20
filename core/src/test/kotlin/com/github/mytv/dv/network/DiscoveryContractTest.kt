package com.github.mytv.dv.network

import com.github.mytv.dv.auth.SessionCookie
import com.github.mytv.dv.data.VideoRepository
import com.github.mytv.dv.domain.pagination.PaginatedListController
import com.github.mytv.dv.network.dto.ApiResponseDecoder
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import kotlin.test.*

class DiscoveryContractTest {
    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient
    private lateinit var api: DouyinApiClient
    private val cookie = SessionCookie.parse("sessionid=synthetic")
    private val decoder = ApiResponseDecoder()
    private fun json(body: String) = Json.parseToJsonElement(body).jsonObject

    @Before fun setUp() {
        server = MockWebServer().apply { start() }
        client = OkHttpClient()
        api = DouyinApiClient(DouyinRequestFactory(RequestSigner { _, _ -> "test-signature" }, server.url("/")), SignedRequestExecutor(client))
    }
    @After fun tearDown() { client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown(); server.shutdown() }

    @Test fun `recommendations use refresh index and filter unplayable entries`() = runBlocking<Unit> {
        server.enqueue(MockResponse().setBody("""{"status_code":0,"has_more":true,"aweme_list":[{"aweme_id":"a","video":{"play_addr":{"url_list":["https://example.test/a.mp4"]}}},{"aweme_id":"empty"}]}"""))
        val page = decoder.decodeRecommendations(api.fetchRecommendations(cookie, 3), 3)
        assertEquals(listOf("a"), page.items.map { it.videoId })
        assertEquals(4, page.nextCursor)
        val request = server.takeRequest().requestUrl!!
        assertEquals("/aweme/v1/web/tab/feed/", request.encodedPath)
        assertEquals("3", request.queryParameter("refresh_index"))
        assertTrue(json(request.queryParameter("aweme_pc_rec_raw_data")!!).containsKey("related_recommend"))
    }

    @Test fun `search encodes keyword once and preserves response cursor`() = runBlocking<Unit> {
        server.enqueue(MockResponse().setBody("""{"status_code":0,"cursor":30,"has_more":1,"data":[{"type":1},{"aweme_info":{"aweme_id":"nested","desc":"result"}}],"aweme_list":[{"aweme_id":"fallback"}]}"""))
        val page = decoder.decodeSearchResults(api.searchVideos(cookie, "中文 A+B", 15))
        assertEquals("nested", page.items.single().videoId)
        assertEquals(30, page.nextCursor)
        assertTrue(page.hasMore)
        val request = server.takeRequest()
        assertEquals("中文 A+B", request.requestUrl!!.queryParameter("keyword"))
        assertEquals("15", request.requestUrl!!.queryParameter("offset"))
        assertEquals("single", request.requestUrl!!.queryParameter("list_type"))
        assertEquals("0", request.requestUrl!!.queryParameter("enable_history"))
        assertEquals("0", request.requestUrl!!.queryParameter("need_filter_settings"))
        assertTrue(request.getHeader("Referer")!!.contains("A%2BB"))
    }

    @Test fun `search falls back when nested results have no videos`() {
        val page = decoder.decodeSearchResults(json("""{"data":[{"type":1}],"aweme_list":[{"aweme_id":"fallback"}],"has_more":false}"""))
        assertEquals("fallback", page.items.single().videoId)
    }

    @Test fun `search surfaces upstream verification gate instead of silent empty page`() = runBlocking<Unit> {
        val payload = json(
            """{"status_code":0,"data":[],"cursor":0,"has_more":0,"search_nil_info":{"search_nil_type":"verify_check","search_nil_item":"verify_check"}}""",
        )
        assertFailsWith<ApiException.VerificationRequired> {
            decoder.decodeSearchResults(payload)
        }
        val controller = PaginatedListController<com.github.mytv.dv.domain.model.VideoItem>(itemKey = { it.videoId }) {
            decoder.decodeSearchResults(payload)
        }
        controller.refresh()
        assertEquals(com.github.mytv.dv.domain.pagination.PageLoadError.VERIFICATION_REQUIRED, controller.state.value.error)
    }

    @Test fun `live feed decodes nested room and stream quality maps`() = runBlocking<Unit> {
        server.enqueue(MockResponse().setBody("""{"status_code":0,"data":{"data":[{}, {"room":{"room_id":"room1","title":"test live","status":2,"stream_url":{"hls_pull_url_map":{"HD1":"https://example.test/live.m3u8"},"flv_pull_url":{"SD1":"https://example.test/live.flv"}}}}]}}"""))
        val room = decoder.decodeLiveRooms(api.fetchFollowedLiveRooms(cookie)).single()
        assertEquals("room1", room.roomId)
        assertEquals("https://example.test/live.m3u8", room.hlsStreams["HD1"])
        val request = server.takeRequest().requestUrl!!
        assertEquals("/webcast/web/feed/follow/", request.encodedPath)
        assertEquals("aweme_pc_follow_top", request.queryParameter("scene"))
    }

    @Test fun `suggestions hot terms and video details map to named models`() = runBlocking<Unit> {
        server.enqueue(MockResponse().setBody("""{"status_code":0,"data":[{"keyword":"test"},{"content":"fallback"},{"keyword":"test"}]}"""))
        assertEquals(listOf("test", "fallback"), decoder.decodeSearchSuggestions(api.fetchSearchSuggestions(cookie, "te")))
        assertEquals("aweme_video_web", server.takeRequest().requestUrl!!.queryParameter("source"))
        server.enqueue(MockResponse().setBody("""{"status_code":0,"data":{"word_list":[{"word":"hot","position":1,"hot_value":999}]}}"""))
        assertEquals(999, decoder.decodeHotSearches(api.fetchHotSearches(cookie)).single().popularity)
        server.takeRequest()
        server.enqueue(MockResponse().setBody("""{"status_code":0,"aweme_detail":{"aweme_id":"video123","desc":"detail"}}"""))
        assertEquals("detail", decoder.decodeVideoDetail(api.fetchVideoDetail(cookie, "video123")).description)
        assertEquals("https://www.douyin.com/video/video123", server.takeRequest().getHeader("Referer"))
    }

    @Test fun `invalid queries fail before network access`() = runBlocking<Unit> {
        assertFailsWith<IllegalArgumentException> { api.searchVideos(cookie, " ") }
        assertFailsWith<IllegalArgumentException> { api.searchVideos(cookie, "valid", -1) }
        assertFailsWith<IllegalArgumentException> { api.fetchVideoDetail(cookie, "../escape") }
        assertEquals(0, server.requestCount)
    }

    @Test fun `repository recommendations skip live-only batches and stop once playable items arrive`() = runBlocking<Unit> {
        fun playableJson(ids: List<String>, hasMore: Int): String {
            val entries = ids.joinToString(",") { id ->
                """{"aweme_id":"$id","video":{"play_addr":{"url_list":["https://example.test/$id.mp4"]}}}"""
            }
            return """{"status_code":0,"has_more":$hasMore,"aweme_list":[$entries]}"""
        }

        // Batch 0: live-only cards (0 playable, raw=2 -> must NOT stop pagination, advances to batch 1)
        server.enqueue(
            MockResponse().setBody(
                """{"status_code":0,"has_more":1,"aweme_list":[{"aweme_id":"live-1","aweme_type":101,"video":null},{"aweme_id":"live-2","aweme_type":101}]}""",
            ),
        )
        // Batch 1: 2 playable items -> >= 1 playable item, completes Page 1 immediately without extra requests
        server.enqueue(MockResponse().setBody(playableJson(listOf("v1", "v2"), hasMore = 1)))
        // Batch 2: 1 playable item -> Page 2 completes in a single request
        server.enqueue(MockResponse().setBody(playableJson(listOf("v3"), hasMore = 0)))

        val repository = VideoRepository(api, decoder, minRecommendationItems = 1)
        val controller = PaginatedListController(itemKey = { it.videoId }) { cursor ->
            repository.fetchRecommendations(cookie, cursor)
        }

        controller.refresh()
        val p1 = controller.state.value
        assertNull(p1.error)
        assertEquals(listOf("v1", "v2"), p1.items.map { it.videoId })
        assertEquals(2L, p1.nextCursor)
        assertTrue(p1.hasMore)
        assertEquals(2, server.requestCount)

        controller.loadNextPage()
        val p2 = controller.state.value
        assertNull(p2.error)
        assertEquals(listOf("v1", "v2", "v3"), p2.items.map { it.videoId })
        assertEquals(3L, p2.nextCursor)
        assertFalse(p2.hasMore)
        assertEquals(3, server.requestCount)

        assertEquals("0", server.takeRequest().requestUrl!!.queryParameter("refresh_index"))
        assertEquals("1", server.takeRequest().requestUrl!!.queryParameter("refresh_index"))
        assertEquals("2", server.takeRequest().requestUrl!!.queryParameter("refresh_index"))
    }

    @Test fun `default repository recommendations fill at least 8 unique playable videos per page`() = runBlocking<Unit> {
        fun playableEntry(id: String) =
            """{"aweme_id":"$id","video":{"play_addr":{"url_list":["https://example.test/$id.mp4"]}}}"""

        // Page 1, Batch 0 (refresh_index=0): cold-start sparse batch (1 live + 1 image album + 1 playable v1)
        server.enqueue(
            MockResponse().setBody(
                """{"status_code":0,"has_more":1,"aweme_list":[
                    {"aweme_id":"live-0","aweme_type":101,"video":null},
                    {"aweme_id":"album-0","aweme_type":68,"video":{"play_addr":{"url_list":["https://example.test/bgm.mp3"]}}},
                    ${playableEntry("v1")}
                ]}""",
            ),
        )
        // Page 1, Batch 1 (refresh_index=1): duplicate v1 + v2..v6 -> 6 unique total (< 8)
        val batch1 = (listOf("v1") + (2..6).map { "v$it" }).joinToString(",", transform = ::playableEntry)
        server.enqueue(MockResponse().setBody("""{"status_code":0,"has_more":1,"aweme_list":[$batch1]}"""))
        // Page 1, Batch 2 (refresh_index=2): duplicate v6 + v7..v10 -> 10 unique total (>= 8, completes Page 1)
        val batch2 = (listOf("v6") + (7..10).map { "v$it" }).joinToString(",", transform = ::playableEntry)
        server.enqueue(MockResponse().setBody("""{"status_code":0,"has_more":1,"aweme_list":[$batch2]}"""))

        // Page 2, Batch 3 (refresh_index=3): v11..v17 -> 7 unique (< 8)
        val batch3 = (11..17).map { "v$it" }.joinToString(",", transform = ::playableEntry)
        server.enqueue(MockResponse().setBody("""{"status_code":0,"has_more":1,"aweme_list":[$batch3]}"""))
        // Page 2, Batch 4 (refresh_index=4): duplicate v17 + v18..v21 -> 11 unique (>= 8, completes Page 2)
        val batch4 = (listOf("v17") + (18..21).map { "v$it" }).joinToString(",", transform = ::playableEntry)
        server.enqueue(MockResponse().setBody("""{"status_code":0,"has_more":0,"aweme_list":[$batch4]}"""))

        val repository = VideoRepository(api, decoder, recommendationConcurrency = 1)
        val controller = PaginatedListController(itemKey = { it.videoId }) { cursor ->
            repository.fetchRecommendations(cookie, cursor)
        }

        controller.refresh()
        val p1 = controller.state.value
        assertNull(p1.error)
        assertEquals((1..10).map { "v$it" }, p1.items.map { it.videoId })
        assertEquals(3L, p1.nextCursor)
        assertTrue(p1.hasMore)
        assertEquals(3, server.requestCount)

        controller.loadNextPage()
        val p2 = controller.state.value
        assertNull(p2.error)
        assertEquals((1..21).map { "v$it" }, p2.items.map { it.videoId })
        assertEquals(5L, p2.nextCursor)
        assertFalse(p2.hasMore)
        assertEquals(5, server.requestCount)

        for (expectedIndex in 0..4) {
            assertEquals(expectedIndex.toString(), server.takeRequest().requestUrl!!.queryParameter("refresh_index"))
        }
    }

    @Test fun `default parallel wave aggregates sparse cold-start batches in single concurrent wave`() = runBlocking<Unit> {
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                val idx = request.requestUrl!!.queryParameter("refresh_index")!!.toInt()
                val ids = if (idx == 0) {
                    listOf("v0")
                } else {
                    val start = (idx - 1) * 4 + 1
                    listOf("v${start - 1}") + (start until start + 4).map { "v$it" }
                }
                val entries = ids.joinToString(",") { id ->
                    """{"aweme_id":"$id","video":{"play_addr":{"url_list":["https://example.test/$id.mp4"]}}}"""
                }
                return MockResponse().setBody("""{"status_code":0,"has_more":1,"aweme_list":[$entries]}""")
            }
        }

        val repository = VideoRepository(api, decoder)
        val p1 = repository.fetchRecommendations(cookie, 0L)
        assertEquals((0..8).map { "v$it" }, p1.items.map { it.videoId })
        assertEquals(3L, p1.nextCursor)
        assertTrue(p1.hasMore)
        assertEquals(3, server.requestCount)

        val p2 = repository.fetchRecommendations(cookie, p1.nextCursor)
        assertEquals((8..20).map { "v$it" }, p2.items.map { it.videoId })
        assertEquals(6L, p2.nextCursor)
        assertTrue(p2.hasMore)
        assertEquals(6, server.requestCount)
    }

    @Test fun `recommendations preserve partial batch items and retry cursor on transient mid-page failure`() = runBlocking<Unit> {
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                val idx = request.requestUrl!!.queryParameter("refresh_index")
                return if (idx == "0") {
                    MockResponse().setBody(
                        """{"status_code":0,"has_more":1,"aweme_list":[{"aweme_id":"v1","video":{"play_addr":{"url_list":["https://example.test/v1.mp4"]}}}]}""",
                    )
                } else {
                    MockResponse().setResponseCode(503)
                }
            }
        }

        val repository = VideoRepository(api, decoder, minRecommendationItems = 4, maxRecommendationBatches = 4)
        val page = repository.fetchRecommendations(cookie, 0)
        assertEquals(listOf("v1"), page.items.map { it.videoId })
        assertEquals(1L, page.nextCursor)
        assertTrue(page.hasMore)
    }

    @Test fun `video like collect and user follow send signed form posts with expected referers`() = runBlocking<Unit> {
        val repository = VideoRepository(api, decoder)
        repeat(6) { server.enqueue(MockResponse().setBody("""{"status_code":0}""")) }

        repository.setVideoLiked(cookie, "vid_100", liked = true)
        repository.setVideoLiked(cookie, "vid_100", liked = false)
        repository.setVideoCollected(cookie, "vid_200", collected = true)
        repository.setVideoCollected(cookie, "vid_200", collected = false)
        repository.setUserFollowed(cookie, "uid_300", "sec_uid_300", followed = true)
        repository.setUserFollowed(cookie, "uid_300", "sec_uid_300", followed = false)

        fun decodeForm(raw: String): Map<String, String> = raw.split('&').associate { pair ->
            val parts = pair.split('=', limit = 2)
            java.net.URLDecoder.decode(parts[0], "UTF-8") to java.net.URLDecoder.decode(parts[1], "UTF-8")
        }

        val likeReq = server.takeRequest()
        assertEquals("POST", likeReq.method)
        assertEquals("/aweme/v1/web/commit/item/digg/", likeReq.requestUrl!!.encodedPath)
        assertEquals("test-signature", likeReq.requestUrl!!.queryParameter("a_bogus"))
        assertEquals("https://www.douyin.com/video/vid_100", likeReq.getHeader("Referer"))
        val likeBody = decodeForm(likeReq.body.readUtf8())
        assertEquals("vid_100", likeBody["aweme_id"])
        assertEquals("0", likeBody["item_type"])
        assertEquals("1", likeBody["type"])

        val unlikeBody = decodeForm(server.takeRequest().body.readUtf8())
        assertEquals("0", unlikeBody["type"])

        val collectReq = server.takeRequest()
        assertEquals("POST", collectReq.method)
        assertEquals("/aweme/v1/web/aweme/collect/", collectReq.requestUrl!!.encodedPath)
        assertEquals("https://www.douyin.com/video/vid_200", collectReq.getHeader("Referer"))
        val collectBody = decodeForm(collectReq.body.readUtf8())
        assertEquals("vid_200", collectBody["aweme_id"])
        assertEquals("1", collectBody["action"])
        assertEquals("0", collectBody["aweme_type"])

        val uncollectBody = decodeForm(server.takeRequest().body.readUtf8())
        assertEquals("0", uncollectBody["action"])

        val followReq = server.takeRequest()
        assertEquals("POST", followReq.method)
        assertEquals("/aweme/v1/web/commit/follow/user/", followReq.requestUrl!!.encodedPath)
        assertEquals("https://www.douyin.com/user/sec_uid_300", followReq.getHeader("Referer"))
        val followBody = decodeForm(followReq.body.readUtf8())
        assertEquals("uid_300", followBody["user_id"])
        assertEquals("sec_uid_300", followBody["sec_user_id"])
        assertEquals("1", followBody["type"])
        assertEquals("3", followBody["channel_id"])
        assertEquals("19", followBody["from"])
        assertEquals("13", followBody["from_pre"])

        val unfollowBody = decodeForm(server.takeRequest().body.readUtf8())
        assertEquals("0", unfollowBody["type"])

        val countBeforeValidation = server.requestCount
        assertFailsWith<ApiException.LoginRequired> { repository.setVideoLiked(SessionCookie.parse(""), "vid_100", true) }
        assertFailsWith<ApiException.LoginRequired> { repository.setVideoCollected(SessionCookie.parse(""), "vid_200", true) }
        assertFailsWith<ApiException.LoginRequired> { repository.setUserFollowed(SessionCookie.parse(""), "u", "s", true) }
        assertFailsWith<ApiException.InvalidResponse> { repository.setVideoLiked(cookie, "../bad", true) }
        assertFailsWith<ApiException.InvalidResponse> { repository.setVideoCollected(cookie, " ", true) }
        assertFailsWith<ApiException.InvalidResponse> { repository.setUserFollowed(cookie, "", "sec_uid_300", true) }
        assertFailsWith<ApiException.InvalidResponse> { repository.setUserFollowed(cookie, "uid_300", "bad/sec", true) }
        assertEquals(countBeforeValidation, server.requestCount)
    }

    @Test fun `streaming recommendations skip large unknown fields handle cards fallback and stop at 1 batch when concurrency is 1`() = runBlocking<Unit> {
        val padding = "x".repeat(512 * 1024)
        val entries = (1..8).joinToString(",") { i ->
            """{"aweme_id":"s$i","unknown_blob":"$padding","video":{"play_addr":{"url_list":["https://example.test/s$i.mp4"]}}}"""
        }
        server.enqueue(MockResponse().setBody("""{"status_code":0,"has_more":1,"aweme_list":[$entries]}"""))
        // Should never be requested because batch 0 already yields 8 playable items and concurrency = 1.
        server.enqueue(MockResponse().setBody("""{"status_code":0,"has_more":1,"aweme_list":[]}"""))

        val serialRepo = VideoRepository(api, decoder, recommendationConcurrency = 1)
        val page1 = serialRepo.fetchRecommendations(cookie, 0L)
        assertEquals((1..8).map { "s$it" }, page1.items.map { it.videoId })
        assertEquals(1L, page1.nextCursor)
        assertTrue(page1.hasMore)
        assertEquals(1, server.requestCount)

        // Drain the unused second mock response cleanly by verifying cards fallback on next request.
        val cardsJson = """{
            "status_code":0,"has_more":1,
            "cards":[
                {"aweme":"{\"aweme_id\":\"card-str\",\"video\":{\"play_addr\":{\"url_list\":[\"https://example.test/cs.mp4\"]}}}"},
                {"aweme_info":{"aweme_id":"card-obj","video":{"play_addr":{"url_list":["https://example.test/co.mp4"]}}}},
                {"aweme":"not-valid-json"},
                {"aweme":{"aweme_id":"album","aweme_type":68,"video":{"play_addr":{"url_list":["https://example.test/a.mp3"]}}}}
            ]
        }"""
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse =
                MockResponse().setBody(cardsJson)
        }
        val cardsRepo = VideoRepository(api, decoder, minRecommendationItems = 1, recommendationConcurrency = 1)
        val cardsPage = cardsRepo.fetchRecommendations(cookie, 5L)
        assertEquals(listOf("card-str", "card-obj"), cardsPage.items.map { it.videoId })
        assertEquals(6L, cardsPage.nextCursor)
        assertTrue(cardsPage.hasMore)
    }
}
