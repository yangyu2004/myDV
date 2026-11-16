package com.github.mytv.dv.feature.browser

import androidx.lifecycle.ViewModelStore
import com.github.mytv.dv.auth.SessionCookie
import com.github.mytv.dv.auth.SessionRepository
import com.github.mytv.dv.auth.SessionStore
import com.github.mytv.dv.data.VideoRepository
import com.github.mytv.dv.domain.model.UserProfile
import com.github.mytv.dv.domain.playback.InMemoryRecommendationHistoryStore
import com.github.mytv.dv.domain.playback.RecommendationHistorySnapshot
import com.github.mytv.dv.network.DouyinApiClient
import com.github.mytv.dv.network.DouyinRequestFactory
import com.github.mytv.dv.network.RequestSigner
import com.github.mytv.dv.network.SignedRequestExecutor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
class BrowserViewModelRecommendationDedupTest {
    private lateinit var main: ExecutorCoroutineDispatcher
    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient
    private val user = UserProfile("dedup-user", "dedup-sec", "DedupUser")
    private val feedRefreshIndices = CopyOnWriteArrayList<String>()

    @Before
    fun setUp() {
        main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        client = OkHttpClient.Builder()
            .connectTimeout(1, TimeUnit.SECONDS)
            .readTimeout(1, TimeUnit.SECONDS)
            .build()
        server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val url = request.requestUrl!!
                    return when (url.encodedPath) {
                        "/aweme/v1/web/user/profile/self/" -> MockResponse().setBody(
                            """{"status_code":0,"user":{"uid":"${user.userId}","sec_uid":"${user.secureUserId}","nickname":"${user.nickname}"}}""",
                        )

                        "/aweme/v1/web/tab/feed/" -> {
                            val refreshIndex = url.queryParameter("refresh_index").orEmpty()
                            feedRefreshIndices += refreshIndex
                            val ids = when (refreshIndex) {
                                "1" -> listOf("rec-1", "rec-2", "rec-3", "rec-4", "rec-5", "rec-6", "rec-7", "rec-8")
                                "4" -> listOf("rec-1", "rec-2", "rec-10", "rec-11", "rec-12", "rec-13", "rec-14", "rec-15", "rec-16", "rec-17")
                                "7" -> listOf("rec-1", "rec-10", "rec-20", "rec-21", "rec-22", "rec-23", "rec-24", "rec-25", "rec-26", "rec-27")
                                else -> listOf("rec-30", "rec-31", "rec-32", "rec-33", "rec-34", "rec-35", "rec-36", "rec-37")
                            }
                            MockResponse().setBody(
                                """{"status_code":0,"aweme_list":[${awemeItemsJson(ids)}],"has_more":true}""",
                            )
                        }

                        "/aweme/v1/web/general/search/single/" -> MockResponse().setBody(
                            """{"status_code":0,"aweme_list":[${awemeItemsJson(listOf("search-1", "search-2"))}],"cursor":2,"has_more":false}""",
                        )

                        else -> MockResponse().setBody("""{"status_code":0}""")
                    }
                }
            }
            start()
        }
    }

    @After
    fun tearDown() {
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
        server.shutdown()
        Dispatchers.resetMain()
        main.close()
    }

    @Test
    fun recommendedPlaybackRecordsWatchedAndSkipsAcrossRefreshAndRestart() = runBlocking<Unit> {
        val historyStore = InMemoryRecommendationHistoryStore()
        val firstStore = ViewModelStore()
        val firstModel = withContext(main) {
            createViewModel(historyStore).also { firstStore.put("first", it) }
        }
        try {
            val initialState = withTimeout(5000) {
                firstModel.state.first { it.videos.items.isNotEmpty() && !it.videos.isLoading }
            }
            assertEquals(
                listOf("rec-1", "rec-2", "rec-3", "rec-4", "rec-5", "rec-6", "rec-7", "rec-8"),
                initialState.videos.items.map { it.videoId },
            )

            withContext(main) {
                firstModel.playVideo(initialState.videos.items[0])
                firstModel.playVideo(initialState.videos.items[1])
            }
            awaitWatched(historyStore, user.userId, setOf("rec-1", "rec-2"))
            assertEquals(
                listOf("rec-1", "rec-2", "rec-3", "rec-4", "rec-5", "rec-6", "rec-7", "rec-8"),
                firstModel.state.value.videos.items.map { it.videoId },
            )

            withContext(main) { firstModel.refresh() }
            val refreshedState = try {
                withTimeout(5000) {
                    firstModel.state.first {
                        it.videos.items.firstOrNull()?.videoId == "rec-10" && !it.videos.isLoading
                    }
                }
            } catch (error: Throwable) {
                val snap = firstModel.state.value
                throw AssertionError(
                    "Refresh timeout: indices=${feedRefreshIndices.toList()}, " +
                        "section=${snap.section}, items=${snap.videos.items.map { it.videoId }}, " +
                        "loading=${snap.videos.isLoading}, error=${snap.videos.error}, " +
                        "history=${historyStore.read(user.userId)}",
                    error,
                )
            }
            assertFalse(refreshedState.videos.items.any { it.videoId == "rec-1" || it.videoId == "rec-2" })
            assertEquals(
                listOf("rec-10", "rec-11", "rec-12", "rec-13", "rec-14", "rec-15", "rec-16", "rec-17"),
                refreshedState.videos.items.map { it.videoId },
            )

            withContext(main) {
                firstModel.playVideo(refreshedState.videos.items[0])
            }
            awaitWatched(historyStore, user.userId, setOf("rec-1", "rec-2", "rec-10"))
        } finally {
            withContext(main) { firstStore.clear() }
        }

        val secondStore = ViewModelStore()
        val restartedModel = withContext(main) {
            createViewModel(historyStore).also { secondStore.put("restarted", it) }
        }
        try {
            val restartedState = withTimeout(5000) {
                restartedModel.state.first { it.videos.items.isNotEmpty() && !it.videos.isLoading }
            }
            assertEquals(
                listOf("rec-20", "rec-21", "rec-22", "rec-23", "rec-24", "rec-25", "rec-26", "rec-27"),
                restartedState.videos.items.map { it.videoId },
            )
            assertEquals(1, feedRefreshIndices.count { it == "1" })
            val fourIdx = feedRefreshIndices.indexOf("4")
            val sevenIdx = feedRefreshIndices.indexOf("7")
            assertTrue("Expected cold start progression 4 -> 7, got $feedRefreshIndices", fourIdx in 1 until sevenIdx)
        } finally {
            withContext(main) { secondStore.clear() }
        }
    }

    @Test
    fun searchPlaybackDoesNotRecordWatchedAndSignOutClearsHistory() = runBlocking<Unit> {
        val historyStore = InMemoryRecommendationHistoryStore()
        val store = ViewModelStore()
        val model = withContext(main) {
            createViewModel(historyStore).also { store.put("browser", it) }
        }
        try {
            val initialFeed = withTimeout(5000) {
                model.state.first { it.videos.items.isNotEmpty() && !it.videos.isLoading }
            }

            withContext(main) { model.search("landscape") }
            val searchState = withTimeout(5000) {
                model.state.first {
                    it.section == BrowserSection.SEARCH &&
                        it.videos.items.firstOrNull()?.videoId == "search-1"
                }
            }
            withContext(main) { model.playVideo(searchState.videos.items.first()) }
            delay(100)
            assertTrue(historyStore.read(user.userId).watchedIds.isEmpty())

            withContext(main) { model.selectSection(BrowserSection.RECOMMENDED) }
            withTimeout(5000) {
                model.state.first { it.section == BrowserSection.RECOMMENDED }
            }
            withContext(main) { model.playVideo(initialFeed.videos.items.first()) }
            awaitWatched(historyStore, user.userId, setOf("rec-1"))
            assertFalse(historyStore.read(user.userId).watchedIds.contains("search-1"))

            withContext(main) { model.signOut() }
            withTimeout(2000) {
                while (historyStore.read(user.userId) != RecommendationHistorySnapshot()) {
                    delay(20)
                }
            }
            assertEquals(RecommendationHistorySnapshot(), historyStore.read(user.userId))
        } finally {
            withContext(main) { store.clear() }
        }
    }

    private fun createViewModel(historyStore: InMemoryRecommendationHistoryStore): BrowserViewModel {
        val api = DouyinApiClient(
            DouyinRequestFactory(RequestSigner { _, _ -> "synthetic" }, server.url("/")),
            SignedRequestExecutor(client),
        )
        val sessionStore = object : SessionStore {
            override suspend fun readCookie() = SessionCookie.parse("sessionid=dedup-session")
            override suspend fun writeCookie(cookie: SessionCookie) = Unit
            override suspend fun clearCookie() = Unit
        }
        return BrowserViewModel(
            sessions = SessionRepository(sessionStore) { user },
            repository = VideoRepository(api, minRecommendationItems = 1),
            recommendationHistory = historyStore,
        )
    }

    private suspend fun awaitWatched(
        historyStore: InMemoryRecommendationHistoryStore,
        accountId: String,
        expectedIds: Set<String>,
    ) {
        withTimeout(2000) {
            while (!historyStore.read(accountId).watchedIds.containsAll(expectedIds)) {
                delay(20)
            }
        }
    }

    private fun awemeItemsJson(ids: List<String>): String = ids.joinToString(",") { id ->
        """{"aweme_id":"$id","video":{"width":1920,"height":1080,"play_addr":{"url_list":["https://example.test/$id.mp4"]}},"author":{"uid":"author-$id","sec_uid":"sec-$id"}}"""
    }
}
