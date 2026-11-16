package com.github.mytv.dv.feature.browser

import androidx.lifecycle.ViewModelStore
import com.github.mytv.dv.auth.SessionCookie
import com.github.mytv.dv.auth.SessionRepository
import com.github.mytv.dv.auth.SessionStore
import com.github.mytv.dv.data.VideoRepository
import com.github.mytv.dv.domain.model.UserProfile
import com.github.mytv.dv.domain.pagination.PageLoadError
import com.github.mytv.dv.domain.playback.InMemoryRecommendationHistoryStore
import com.github.mytv.dv.domain.search.InMemorySearchHistoryStore
import com.github.mytv.dv.domain.search.SearchHistoryRepository
import com.github.mytv.dv.network.ApiException
import com.github.mytv.dv.network.DouyinApiClient
import com.github.mytv.dv.network.DouyinRequestFactory
import com.github.mytv.dv.network.RequestSigner
import com.github.mytv.dv.network.SignedRequestExecutor
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class BrowserViewModelGuestTest {
    private lateinit var main: ExecutorCoroutineDispatcher
    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient
    private val storeList = mutableListOf<ViewModelStore>()
    private val realUser = UserProfile("real-user", "real-sec", "已登录用户")

    @Before
    fun setUp() {
        main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        kotlinx.coroutines.Dispatchers.setMain(main)
        client = OkHttpClient()
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        runBlocking { withContext(main) { storeList.forEach { it.clear() } } }
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
        server.shutdown()
        kotlinx.coroutines.Dispatchers.resetMain()
        main.close()
    }

    private fun response(fields: String): MockResponse =
        MockResponse().setBody("""{"status_code":0,$fields}""")

    private fun createApi(): DouyinApiClient = DouyinApiClient(
        DouyinRequestFactory(RequestSigner { _, _ -> "synthetic" }, server.url("/")),
        SignedRequestExecutor(client),
    )

    private fun createModel(
        sessionStore: SessionStore,
        prepareGuestCookie: suspend (SessionCookie) -> SessionCookie = { _ -> SessionCookie.parse("ttwid=guest; msToken=g") },
        recommendationHistory: InMemoryRecommendationHistoryStore = InMemoryRecommendationHistoryStore(),
        searchHistory: SearchHistoryRepository = SearchHistoryRepository(InMemorySearchHistoryStore()),
        onSignOutCleanup: () -> Unit = {},
    ): BrowserViewModel {
        val model = BrowserViewModel(
            sessions = SessionRepository(
                store = sessionStore,
                fetchCurrentUser = { realUser },
                prepareGuestCookie = prepareGuestCookie,
            ),
            repository = VideoRepository(createApi(), minRecommendationItems = 1),
            searchHistory = searchHistory,
            onSignOutCleanup = onSignOutCleanup,
            recommendationHistory = recommendationHistory,
            allowGuestMode = true,
        )
        storeList += ViewModelStore().apply { put("browser", model) }
        return model
    }

    private fun defaultDispatcher(
        paths: CopyOnWriteArrayList<String> = CopyOnWriteArrayList(),
        onRequest: ((RecordedRequest) -> MockResponse?)? = null,
    ): Dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.requestUrl!!.encodedPath
            paths += path
            onRequest?.invoke(request)?.let { return it }
            return when (path) {
                "/aweme/v1/web/tab/feed/" -> response(
                    """"aweme_list":[{"aweme_id":"guest-v1","desc":"游客推荐视频","author":{"uid":"author-1","sec_uid":"sec-1","nickname":"创作者A"},"video":{"play_addr":{"url_list":["https://example.test/g1.mp4"]}}}],"has_more":false""",
                )
                "/aweme/v1/web/aweme/post/" -> response(
                    """"aweme_list":[{"aweme_id":"author-v1","desc":"作者公开作品","video":{"play_addr":{"url_list":["https://example.test/a1.mp4"]}}}],"has_more":false""",
                )
                "/aweme/v1/web/user/profile/other/" -> response(
                    """"user":{"uid":"author-1","sec_uid":"sec-1","nickname":"完整创作者A"}""",
                )
                "/aweme/v1/web/history/write/" -> response(""""saved":true""")
                "/aweme/v1/web/hot/search/list/" -> response(""""data":{"word_list":[]}""")
                else -> response(""""data":[]""")
            }
        }
    }

    @Test
    fun coldStartWithoutSavedCookie_entersGuestModeAndSkipsRemoteHistoryWrites() = runBlocking<Unit> {
        val paths = CopyOnWriteArrayList<String>()
        server.dispatcher = defaultDispatcher(paths)
        var persistedCookie: SessionCookie? = null
        val store = object : SessionStore {
            override suspend fun readCookie() = persistedCookie
            override suspend fun writeCookie(cookie: SessionCookie) { persistedCookie = cookie }
            override suspend fun clearCookie() { persistedCookie = null }
        }
        val historyStore = InMemoryRecommendationHistoryStore()

        val model = createModel(store, recommendationHistory = historyStore)
        val ready = withTimeout(5000) {
            model.state.first { !it.isAuthenticating && it.videos.items.isNotEmpty() }
        }

        assertTrue(ready.isGuest)
        assertEquals(SessionRepository.GUEST_USER_ID, ready.currentUser?.userId)
        assertEquals("guest-v1", ready.videos.items.single().videoId)
        assertNull("Guest launch must not persist visitor cookie to account storage", persistedCookie)

        withContext(main) { model.playVideo(ready.videos.items.single()) }
        withTimeout(5000) {
            while (!historyStore.read(SessionRepository.GUEST_USER_ID).watchedIds.contains("guest-v1")) {
                kotlinx.coroutines.delay(10)
            }
        }
        assertFalse(paths.contains("/aweme/v1/web/history/write/"))
    }

    @Test
    fun guestLibraryAndLive_doNotHitAccountEndpointsWhileAuthorPublicWorksRemainAvailable() = runBlocking<Unit> {
        val paths = CopyOnWriteArrayList<String>()
        server.dispatcher = defaultDispatcher(paths)
        val store = object : SessionStore {
            override suspend fun readCookie(): SessionCookie? = null
            override suspend fun writeCookie(cookie: SessionCookie) = Unit
            override suspend fun clearCookie() = Unit
        }
        val model = createModel(store)
        val ready = withTimeout(5000) { model.state.first { it.videos.items.isNotEmpty() } }
        val author = ready.videos.items.single().author!!

        withContext(main) { model.selectSection(BrowserSection.LIVE) }
        val liveState = withTimeout(5000) { model.state.first { it.section == BrowserSection.LIVE && !it.isLoadingLiveRooms } }
        assertTrue(liveState.isGuest)
        assertTrue(liveState.liveRooms.isEmpty())
        assertFalse(paths.contains("/webcast/web/feed/follow/"))

        withContext(main) { model.selectSection(BrowserSection.LIBRARY) }
        val libraryState = withTimeout(5000) { model.state.first { it.section == BrowserSection.LIBRARY } }
        assertTrue(libraryState.isGuest)
        assertFalse(paths.contains("/aweme/v1/web/aweme/post/"))
        assertFalse(paths.contains("/aweme/v1/web/aweme/favorite/"))
        assertFalse(paths.contains("/aweme/v1/web/history/read/"))

        withContext(main) { model.openUser(author) }
        val authorState = withTimeout(5000) {
            model.state.first { it.section == BrowserSection.LIBRARY && it.videos.items.firstOrNull()?.videoId == "author-v1" }
        }
        assertEquals("author-1", authorState.viewedUser?.userId)
        assertTrue(paths.contains("/aweme/v1/web/aweme/post/"))
    }

    @Test
    fun guestOfflineStartup_recoversBootstrapOnRefresh() = runBlocking<Unit> {
        val offline = AtomicBoolean(true)
        val bootstrapAttempts = AtomicInteger(0)
        server.dispatcher = defaultDispatcher { request ->
            if (request.requestUrl!!.encodedPath == "/aweme/v1/web/tab/feed/" && offline.get()) {
                MockResponse().setResponseCode(503)
            } else {
                null
            }
        }
        val store = object : SessionStore {
            override suspend fun readCookie(): SessionCookie? = null
            override suspend fun writeCookie(cookie: SessionCookie) = Unit
            override suspend fun clearCookie() = Unit
        }
        val model = createModel(
            store,
            prepareGuestCookie = { _ ->
                bootstrapAttempts.incrementAndGet()
                if (offline.get()) throw ApiException.Network()
                SessionCookie.parse("ttwid=recovered-guest")
            },
        )

        val errorState = withTimeout(5000) {
            model.state.first { it.isGuest && !it.isAuthenticating && it.videos.error != null }
        }
        assertNull(errorState.authenticationError)
        assertEquals(1, bootstrapAttempts.get())

        offline.set(false)
        withContext(main) { model.refresh() }
        val recovered = withTimeout(5000) { model.state.first { it.videos.items.isNotEmpty() } }
        assertTrue(recovered.isGuest)
        assertEquals("guest-v1", recovered.videos.items.single().videoId)
        assertEquals(2, bootstrapAttempts.get())
    }

    @Test
    fun guestSignInFailurePreservesFeed_andSignOutReturnsDirectlyToGuestMode() = runBlocking<Unit> {
        server.dispatcher = defaultDispatcher()
        var saved: SessionCookie? = null
        var cleanupCalls = 0
        val store = object : SessionStore {
            override suspend fun readCookie() = saved
            override suspend fun writeCookie(cookie: SessionCookie) { saved = cookie }
            override suspend fun clearCookie() { saved = null }
        }
        val model = createModel(store, onSignOutCleanup = { cleanupCalls++ })
        withTimeout(5000) { model.state.first { it.isGuest && it.videos.items.isNotEmpty() } }

        withContext(main) { model.signIn("   ") }
        val failedSignIn = withTimeout(5000) { model.state.first { !it.isAuthenticating && it.authenticationError != null } }
        assertTrue(failedSignIn.isGuest)
        assertFalse("Failed signIn from guest mode must keep visible recommendations", failedSignIn.videos.items.isEmpty())

        withContext(main) { model.signIn("sessionid=real-cookie") }
        val loggedIn = withTimeout(5000) { model.state.first { !it.isGuest && it.currentUser == realUser && it.videos.items.isNotEmpty() } }
        assertEquals("real-cookie", saved?.getValue("sessionid"))
        assertFalse(loggedIn.isGuest)

        withContext(main) { model.search("test-query") }
        withTimeout(5000) { model.state.first { it.searchHistory == listOf("test-query") } }

        withContext(main) { model.signOut() }
        val backToGuest = withTimeout(5000) {
            model.state.first { !it.isAuthenticating && it.isGuest && it.videos.items.isNotEmpty() }
        }
        assertNull(saved)
        assertEquals(1, cleanupCalls)
        assertTrue(backToGuest.searchHistory.isEmpty())
        assertEquals(BrowserSection.RECOMMENDED, backToGuest.section)
    }

    @Test
    fun transientSavedSessionFailureOnStartup_retainsCookieAndAllowsRetryFromGuest() = runBlocking<Unit> {
        val paths = CopyOnWriteArrayList<String>()
        val failProfile = AtomicBoolean(true)
        server.dispatcher = defaultDispatcher(paths) { request ->
            if (request.requestUrl!!.encodedPath == "/aweme/v1/web/tab/feed/") {
                null
            } else {
                null
            }
        }
        var saved: SessionCookie? = SessionCookie.parse("sessionid=saved-cookie")
        val store = object : SessionStore {
            override suspend fun readCookie() = saved
            override suspend fun writeCookie(cookie: SessionCookie) { saved = cookie }
            override suspend fun clearCookie() { saved = null }
        }
        val model = BrowserViewModel(
            sessions = SessionRepository(
                store = store,
                fetchCurrentUser = {
                    if (failProfile.get()) throw ApiException.Http(503)
                    realUser
                },
                prepareGuestCookie = { SessionCookie.parse("ttwid=guest") },
            ),
            repository = VideoRepository(createApi(), minRecommendationItems = 1),
            allowGuestMode = true,
        )
        storeList += ViewModelStore().apply { put("browser", model) }

        val fallbackGuest = withTimeout(5000) {
            model.state.first { it.isGuest && !it.isAuthenticating && it.videos.items.isNotEmpty() }
        }
        assertTrue(fallbackGuest.canRetrySavedSession)
        assertNotNull("Saved cookie must be preserved across transient verification outage", saved)

        failProfile.set(false)
        withContext(main) { model.restoreSession() }
        val recoveredAccount = withTimeout(5000) {
            model.state.first { !it.isGuest && it.currentUser == realUser && it.videos.items.isNotEmpty() }
        }
        assertFalse(recoveredAccount.canRetrySavedSession)
    }

    @Test
    fun guestSearchLoginRequired_neverLogsOutOrWipesGuestSession() = runBlocking<Unit> {
        val paths = CopyOnWriteArrayList<String>()
        server.dispatcher = defaultDispatcher(paths) { request ->
            if (request.requestUrl!!.encodedPath == "/aweme/v1/web/general/search/single/") {
                MockResponse().setBody("""{"status_code":8,"message":"login required"}""")
            } else {
                null
            }
        }
        val store = object : SessionStore {
            override suspend fun readCookie(): SessionCookie? = null
            override suspend fun writeCookie(cookie: SessionCookie) = Unit
            override suspend fun clearCookie() = Unit
        }
        val model = createModel(store)
        withTimeout(5000) { model.state.first { it.isGuest && it.videos.items.isNotEmpty() } }

        withContext(main) { model.search("locked-query") }
        val searchState = withTimeout(5000) {
            model.state.first { it.section == BrowserSection.SEARCH && it.videos.error == PageLoadError.LOGIN_REQUIRED }
        }
        assertTrue(searchState.isGuest)
        assertNotNull(searchState.currentUser)
        assertFalse(paths.contains("/aweme/v1/web/user/profile/self/"))
    }
}
