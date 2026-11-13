package com.github.mytv.dv.network

import com.github.mytv.dv.auth.SessionCookie
import com.github.mytv.dv.data.VideoLibrary
import com.github.mytv.dv.data.VideoRepository
import com.github.mytv.dv.domain.model.UserProfile
import com.github.mytv.dv.domain.pagination.PaginatedListController
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import java.net.URLDecoder
import kotlin.test.*

class ProfileHistoryContractTest {
    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient
    private lateinit var repository: VideoRepository
    private val cookie = SessionCookie.parse("sessionid=synthetic; UIFID=synthetic-device")

    @Before fun setUp() {
        server = MockWebServer().apply { start() }
        client = OkHttpClient()
        repository = VideoRepository(DouyinApiClient(DouyinRequestFactory(RequestSigner { method, _ -> "test-$method" },
            server.url("/")), SignedRequestExecutor(client)))
    }

    @After fun tearDown() {
        client.dispatcher.cancelAll(); client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown(); server.shutdown()
    }

    @Test fun `author profile uses other endpoint and maps full profile`() = runBlocking<Unit> {
        server.enqueue(MockResponse().setBody("""{"status_code":0,"user":{"uid":"author","sec_uid":"secure-author","nickname":"完整资料","signature":"简介","follower_count":12,"following_count":3,"total_favorited":40}}"""))
        val user = repository.fetchUserProfile(cookie, "secure-author")
        assertEquals("简介", user.biography)
        assertEquals(12, user.followerCount)
        assertEquals(40, user.receivedLikeCount)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/aweme/v1/web/user/profile/other/", request.requestUrl!!.encodedPath)
        assertEquals("secure-author", request.requestUrl!!.queryParameter("sec_user_id"))
        assertEquals("channel_pc_web", request.requestUrl!!.queryParameter("source"))
        assertEquals("2", request.requestUrl!!.queryParameter("publish_video_strategy_type"))
        assertEquals("1", request.requestUrl!!.queryParameter("personal_center_strategy"))
        assertEquals("https://www.douyin.com/user/secure-author", request.getHeader("Referer"))
        assertEquals("same-origin", request.getHeader("Sec-Fetch-Site"))
    }

    @Test fun `author profile recovers when upstream returns transient empty 200 body`() = runBlocking<Unit> {
        var signatureCount = 0
        val retryingRepo = VideoRepository(
            DouyinApiClient(
                DouyinRequestFactory(
                    RequestSigner { method, _ -> "sig-$method-${++signatureCount}" },
                    server.url("/"),
                ),
                SignedRequestExecutor(client, emptyBodyRetryDelayMillis = 0L),
            ),
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody(""))
        server.enqueue(MockResponse().setResponseCode(200).setBody(""))
        server.enqueue(
            MockResponse().setBody(
                """{"status_code":0,"user":{"uid":"author","sec_uid":"secure-author","nickname":"重试成功","signature":"稳定加载"}}""",
            ),
        )

        val user = retryingRepo.fetchUserProfile(cookie, "secure-author")
        assertEquals("重试成功", user.nickname)
        assertEquals("稳定加载", user.biography)
        assertEquals(3, signatureCount)
        assertEquals("sig-GET-1", server.takeRequest().requestUrl!!.queryParameter("a_bogus"))
        assertEquals("sig-GET-2", server.takeRequest().requestUrl!!.queryParameter("a_bogus"))
        assertEquals("sig-GET-3", server.takeRequest().requestUrl!!.queryParameter("a_bogus"))
    }

    @Test fun `history is authenticated form post with IDs in body`() = runBlocking<Unit> {
        server.enqueue(MockResponse().setBody("""{"status_code":0}"""))
        repository.recordWatchHistory(cookie, "author-1", "video-2")
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/aweme/v1/web/history/write/", request.requestUrl!!.encodedPath)
        assertEquals("test-POST", request.requestUrl!!.queryParameter("a_bogus"))
        assertNull(request.requestUrl!!.queryParameter("aweme_id"))
        assertEquals("https://www.douyin.com", request.getHeader("Referer"))
        assertEquals(cookie.toRequestHeader(), request.getHeader("Cookie"))
        val body = request.body.readUtf8().split('&').associate {
            val parts = it.split('=', limit = 2)
            URLDecoder.decode(parts[0], "UTF-8") to URLDecoder.decode(parts[1], "UTF-8")
        }
        assertEquals("author-1", body["author_id"])
        assertEquals("video-2", body["aweme_id"])
        assertEquals("DOWNGRADE", request.getHeader("X-Secsdk-Csrf-Token"))
    }

    @Test fun `mismatched profiles and failed history statuses are rejected`() = runBlocking<Unit> {
        server.enqueue(MockResponse().setBody("""{"status_code":0,"user":{"uid":"wrong","sec_uid":"wrong"}}"""))
        assertFailsWith<ApiException.InvalidResponse> { repository.fetchUserProfile(cookie, "expected") }
        server.enqueue(MockResponse().setBody("""{"status_code":8}"""))
        assertFailsWith<ApiException.LoginRequired> { repository.recordWatchHistory(cookie, "author", "video") }
        server.enqueue(MockResponse().setBody("""{"status_code":5}"""))
        assertFailsWith<ApiException.Business> { repository.recordWatchHistory(cookie, "author", "video") }
        server.enqueue(MockResponse().setBody("{}"))
        assertFailsWith<ApiException.InvalidResponse> { repository.recordWatchHistory(cookie, "author", "video") }
    }

    @Test fun `invalid IDs converge to invalid response and absent login never sends history`() = runBlocking<Unit> {
        assertFailsWith<ApiException.LoginRequired> { repository.recordWatchHistory(SessionCookie.parse(""), "a", "v") }
        assertFailsWith<ApiException.InvalidResponse> { repository.recordWatchHistory(cookie, "", "v") }
        assertFailsWith<ApiException.InvalidResponse> { repository.recordWatchHistory(cookie, "a", "bad\nvalue") }
        assertFailsWith<ApiException.InvalidResponse> { repository.fetchUserProfile(cookie, "x/y") }
        assertEquals(0, server.requestCount)
    }

    @Test fun `collected videos use user referer and paginate cursor across pages`() = runBlocking<Unit> {
        val user = UserProfile(userId = "u1", secureUserId = "sec-u1", nickname = "synthetic-user")
        server.enqueue(
            MockResponse().setBody(
                """{"status_code":0,"has_more":1,"cursor":1700000000000001,"aweme_list":[{"aweme_id":"c1","video":{"play_addr":{"url_list":["https://example.test/c1.mp4"]}}}]}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"status_code":0,"has_more":0,"cursor":0,"aweme_list":[{"aweme_id":"c2","video":{"play_addr":{"url_list":["https://example.test/c2.mp4"]}}}]}""",
            ),
        )

        val controller = PaginatedListController(itemKey = { it.videoId }) { cursor ->
            repository.fetchVideos(VideoLibrary.COLLECTED, cookie, user, cursor)
        }
        controller.refresh()
        assertNull(controller.state.value.error)
        assertEquals(listOf("c1"), controller.state.value.items.map { it.videoId })
        assertEquals(1700000000000001L, controller.state.value.nextCursor)
        assertTrue(controller.state.value.hasMore)

        controller.loadNextPage()
        assertNull(controller.state.value.error)
        assertEquals(listOf("c1", "c2"), controller.state.value.items.map { it.videoId })
        assertFalse(controller.state.value.hasMore)

        val req1 = server.takeRequest()
        assertEquals("POST", req1.method)
        assertEquals("/aweme/v1/web/aweme/listcollection/", req1.requestUrl!!.encodedPath)
        assertEquals("https://www.douyin.com/user/sec-u1", req1.getHeader("Referer"))
        val body1 = req1.body.readUtf8().split('&').associate {
            val parts = it.split('=', limit = 2)
            URLDecoder.decode(parts[0], "UTF-8") to URLDecoder.decode(parts[1], "UTF-8")
        }
        assertEquals("0", body1["cursor"])

        val req2 = server.takeRequest()
        val body2 = req2.body.readUtf8().split('&').associate {
            val parts = it.split('=', limit = 2)
            URLDecoder.decode(parts[0], "UTF-8") to URLDecoder.decode(parts[1], "UTF-8")
        }
        assertEquals("1700000000000001", body2["cursor"])
    }

    @Test fun `following list sends source_type 4 and paginates offset across pages`() = runBlocking<Unit> {
        val user = UserProfile(userId = "u1", secureUserId = "sec-u1", nickname = "synthetic-user")
        server.enqueue(
            MockResponse().setBody(
                """{"status_code":0,"has_more":true,"offset":20,"followings":[{"uid":"f1","sec_uid":"sec-f1","nickname":"follow-1"}]}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"status_code":0,"has_more":false,"offset":40,"followings":[{"uid":"f2","sec_uid":"sec-f2","nickname":"follow-2"}]}""",
            ),
        )

        val controller = PaginatedListController(itemKey = { it.secureUserId }) { offset ->
            repository.fetchFollowing(cookie, user, offset)
        }
        controller.refresh()
        assertNull(controller.state.value.error)
        assertEquals(listOf("sec-f1"), controller.state.value.items.map { it.secureUserId })
        assertEquals(20L, controller.state.value.nextCursor)
        assertTrue(controller.state.value.hasMore)

        controller.loadNextPage()
        assertNull(controller.state.value.error)
        assertEquals(listOf("sec-f1", "sec-f2"), controller.state.value.items.map { it.secureUserId })
        assertFalse(controller.state.value.hasMore)

        val req1 = server.takeRequest().requestUrl!!
        assertEquals("/aweme/v1/web/user/following/list/", req1.encodedPath)
        assertEquals("4", req1.queryParameter("source_type"))
        assertEquals("0", req1.queryParameter("offset"))

        val req2 = server.takeRequest().requestUrl!!
        assertEquals("4", req2.queryParameter("source_type"))
        assertEquals("20", req2.queryParameter("offset"))
    }
}
