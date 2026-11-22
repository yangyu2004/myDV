package com.github.mytv.dv.feature.browser

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import com.github.mytv.dv.auth.SessionCookie
import com.github.mytv.dv.auth.SessionRepository
import com.github.mytv.dv.auth.SessionStorageException
import com.github.mytv.dv.auth.SessionStore
import com.github.mytv.dv.data.VideoRepository
import com.github.mytv.dv.domain.model.UserProfile
import com.github.mytv.dv.domain.search.InMemorySearchHistoryStore
import com.github.mytv.dv.domain.search.SearchHistoryRepository
import com.github.mytv.dv.feature.library.LibraryTab
import com.github.mytv.dv.network.DouyinApiClient
import com.github.mytv.dv.network.DouyinRequestFactory
import com.github.mytv.dv.network.RequestSigner
import com.github.mytv.dv.network.SignedRequestExecutor
import kotlinx.coroutines.CompletableDeferred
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
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class BrowserViewModelTest {
    private lateinit var main: ExecutorCoroutineDispatcher
    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient
    private lateinit var model: BrowserViewModel
    private lateinit var store: ViewModelStore
    private val user = UserProfile("test-user", "test-sec", "test")
    private val cancelledPaths = CopyOnWriteArrayList<String>()
    @Volatile private var feedFields = """"aweme_list":[{"aweme_id":"feed","video":{"play_addr":{"url_list":["https://example.test/feed.mp4"]}}}],"has_more":false"""

    @Before fun setUp() {
        main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        DispatchersCompat.setMain(main)
        server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val url = request.requestUrl!!
                    return when (url.encodedPath) {
                        "/aweme/v1/web/tab/feed/" -> response(feedFields)
                        "/aweme/v1/web/general/search/single/" -> {
                            if (url.queryParameter("keyword") == "stale") MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
                            else response(""""aweme_list":[{"aweme_id":"fresh"}],"has_more":false""")
                        }
                        "/webcast/web/feed/follow/" -> response(""""data":{"data":[{"room":{"room_id":"room","title":"live"}}]}""")
                        "/aweme/v1/web/aweme/detail/" -> response(""""aweme_detail":{"aweme_id":"feed","desc":"detail","author":{"uid":"other","sec_uid":"other-sec"}}""")
                        "/aweme/v1/web/aweme/post/" -> response(""""aweme_list":[{"aweme_id":"author-video"}],"has_more":false""")
                        else -> response(""""data":[]""")
                    }
                }
            }
            start()
        }
        client = OkHttpClient.Builder().eventListener(object : okhttp3.EventListener() {
            override fun callFailed(call: okhttp3.Call, ioe: java.io.IOException) {
                if (call.isCanceled()) cancelledPaths += call.request().url.encodedPath
            }
        }).build()
        val api = DouyinApiClient(DouyinRequestFactory(RequestSigner { _, _ -> "synthetic" }, server.url("/")), SignedRequestExecutor(client))
        val sessionStore = object : SessionStore {
            override suspend fun readCookie() = SessionCookie.parse("sessionid=synthetic")
            override suspend fun writeCookie(cookie: SessionCookie) = Unit
            override suspend fun clearCookie() = Unit
        }
        model = BrowserViewModel(SessionRepository(sessionStore) { user }, VideoRepository(api))
        store = ViewModelStore().apply { put("browser", model) }
    }

    @After fun tearDown() {
        runBlocking { withContext(main) { store.clear() } }
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
        server.shutdown()
        DispatchersCompat.resetMain()
        main.close()
    }

    private object DispatchersCompat {
        fun setMain(dispatcher: ExecutorCoroutineDispatcher) = kotlinx.coroutines.Dispatchers.setMain(dispatcher)
        fun resetMain() = kotlinx.coroutines.Dispatchers.resetMain()
    }

    private suspend fun recreateFromNavigation(
        checkpoint: BrowserNavigationCheckpoint?,
        restoredUser: UserProfile = user,
        existingHandle: SavedStateHandle? = null,
        minRecommendationItems: Int = 12,
    ): SavedStateHandle {
        val initialMap = buildMap<String, Any?> {
            checkpoint?.encode()?.let { put("browser_navigation", it) }
            existingHandle?.get<String>("browser_navigation_session")?.let { put("browser_navigation_session", it) }
        }
        val handle = SavedStateHandle(initialMap)
        withContext(main) {
            store.clear()
            val api = DouyinApiClient(DouyinRequestFactory(RequestSigner { _, _ -> "synthetic" }, server.url("/")), SignedRequestExecutor(client))
            val sessionStore = object : SessionStore {
                override suspend fun readCookie() = SessionCookie.parse("sessionid=synthetic")
                override suspend fun writeCookie(cookie: SessionCookie) = Unit
                override suspend fun clearCookie() = Unit
            }
            model = BrowserViewModel(
                SessionRepository(sessionStore) { restoredUser },
                VideoRepository(api, minRecommendationItems = minRecommendationItems),
                savedState = handle,
            )
            store = ViewModelStore().apply { put("browser", model) }
        }
        return handle
    }

    private fun route(
        id: Long,
        section: BrowserSection,
        query: String = "",
        author: UserProfile = user,
        tab: LibraryTab = LibraryTab.PUBLISHED,
        count: Int = 1,
        videoId: String? = null,
    ) = BrowserPageRoute(id, section, tab, query, author.userId, author.secureUserId, author.nickname, count, videoId, null, false)

    @Test fun returningFromAuthorAfterProcessRecreationDoesNotReopenDismissedDetails() = runBlocking<Unit> {
        waitForFeed()
        val handle = recreateFromNavigation(null)
        val feed = waitForFeed()
        withContext(main) { model.playVideo(feed.videos.items.single()); model.showVideoDetail() }
        val detail = withTimeout(5000) { model.state.first { it.videoDetail != null } }.videoDetail!!
        withContext(main) { model.openUser(detail.author!!) }
        withTimeout(5000) { model.state.first { it.videos.items.firstOrNull()?.videoId == "author-video" && !it.isLoadingProfile } }
        val checkpoint = withContext(main) { BrowserNavigationCheckpoint.decode(handle.get<ArrayList<String>>("browser_navigation")!!)!! }
        recreateFromNavigation(checkpoint, existingHandle = handle)
        withTimeout(5000) { model.state.first { !it.isRestoringPage && it.videos.items.firstOrNull()?.videoId == "author-video" } }
        withContext(main) { model.navigateBack() }
        withTimeout(5000) { model.state.first { !it.isRestoringPage && !it.isLoadingDetail && it.playingVideoId == "feed" } }
        withContext(main) {
            val returned = model.state.value
            assertEquals(feed.pageEntryId, returned.pageEntryId)
            assertFalse("Returning from author must match the in-memory player destination", returned.isDetailVisible)
            model.navigateBack()
            assertNull(model.state.value.playingVideoId)
        }
    }

    @Test fun processRecreationKeepsDetailsWhenTheyAreTheCurrentDestination() = runBlocking<Unit> {
        waitForFeed()
        val handle = recreateFromNavigation(null)
        val feed = waitForFeed()
        withContext(main) { model.playVideo(feed.videos.items.single()); model.showVideoDetail() }
        withTimeout(5000) { model.state.first { it.videoDetail != null } }
        val checkpoint = withContext(main) { BrowserNavigationCheckpoint.decode(handle.get<ArrayList<String>>("browser_navigation")!!)!! }
        recreateFromNavigation(checkpoint, existingHandle = handle)
        val restored = withTimeout(5000) { model.state.first { it.videoDetail != null && !it.isRestoringPage } }
        assertTrue(restored.isDetailVisible)
        assertEquals("feed", restored.playingVideoId)
        assertEquals(feed.pageEntryId, restored.pageEntryId)
    }

    @Test fun freshViewModelRestoresNestedAuthorsAndSearchPaginationFromIdentifiers() = runBlocking<Unit> {
        waitForFeed()
        val requests = CopyOnWriteArrayList<String>()
        val previous = server.dispatcher
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                if (url.encodedPath == "/aweme/v1/web/general/search/single/") {
                    val offset = url.queryParameter("offset")!!.toInt()
                    requests += "${url.queryParameter("keyword")}:$offset"
                    return response("\"aweme_list\":[{\"aweme_id\":\"saved-$offset\"}],\"cursor\":${offset + 10},\"has_more\":true")
                }
                return previous.dispatch(request)
            }
        }
        val source = route(12, BrowserSection.SEARCH, query = "original", count = 2, videoId = "saved-10")
        val author = route(13, BrowserSection.LIBRARY, author = UserProfile("author-a", "sec-a", "A"))
        val current = route(14, BrowserSection.LIBRARY, author = UserProfile("author-b", "sec-b", "B"))
        recreateFromNavigation(BrowserNavigationCheckpoint(user.userId, emptyList(), listOf(source, author), current))
        withTimeout(5000) { model.state.first { it.pageEntryId == 14L && it.videos.items.isNotEmpty() } }
        assertEquals("author-b", model.state.value.viewedUser?.userId)
        withContext(main) { model.navigateBack() }
        withTimeout(5000) { model.state.first { it.pageEntryId == 13L && it.videos.items.isNotEmpty() } }
        withContext(main) { model.navigateBack() }
        withTimeout(5000) { model.state.first { it.pageEntryId == 12L && it.playingVideoId == "saved-10" } }
        assertEquals(listOf("original:0", "original:10"), requests.toList())
        assertEquals(listOf("saved-0", "saved-10"), model.state.value.videos.items.map { it.videoId })
        withContext(main) { model.closePlayer(); model.loadNextPage() }
        withTimeout(5000) { model.state.first { it.videos.items.size == 3 } }
        assertEquals("original:20", requests.last())
    }

    @Test fun restoringAnotherAccountDiscardsRoutesAndLogoutErasesSavedNavigation() = runBlocking<Unit> {
        waitForFeed()
        val checkpoint = BrowserNavigationCheckpoint("old-account", emptyList(), emptyList(), route(99, BrowserSection.SEARCH, "private query"))
        val handle = recreateFromNavigation(checkpoint)
        waitForFeed()
        assertEquals(BrowserSection.RECOMMENDED, model.state.value.section)
        assertEquals("", model.state.value.searchQuery)
        assertFalse(handle.get<ArrayList<String>>("browser_navigation").orEmpty().contains("private query"))
        withContext(main) { model.search("new query") }
        withTimeout(5000) { model.state.first { it.videos.items.firstOrNull()?.videoId == "fresh" } }
        assertTrue(handle.get<ArrayList<String>>("browser_navigation").orEmpty().contains("new query"))
        withContext(main) { model.signOut() }
        assertNull(handle.get<ArrayList<String>>("browser_navigation"))
    }

    @Test fun restoredRootLibraryTabAndSearchLandingRemainIndependent() = runBlocking<Unit> {
        waitForFeed()
        val saved = BrowserNavigationCheckpoint(
            user.userId,
            listOf(route(8, BrowserSection.LIBRARY, tab = LibraryTab.LIKED, count = 0)),
            emptyList(),
            route(9, BrowserSection.SEARCH, count = 0),
        )
        val handle = recreateFromNavigation(saved)
        withTimeout(5000) { model.state.first { it.pageEntryId == 9L } }
        assertEquals("", model.state.value.searchQuery)
        withContext(main) { model.selectSection(BrowserSection.LIBRARY) }
        withTimeout(5000) { model.state.first { it.pageEntryId == 8L } }
        assertEquals(LibraryTab.LIKED, model.state.value.selectedTab)
        withContext(main) { model.selectSection(BrowserSection.SEARCH) }
        assertEquals(9L, model.state.value.pageEntryId)
        val encoded = handle.get<ArrayList<String>>("browser_navigation")!!
        val restored = BrowserNavigationCheckpoint.decode(encoded)!!
        assertEquals(9L, restored.currentPage.pageEntryId)
        assertFalse(encoded.any { it.contains("synthetic") || it.contains("https://") })
    }

    @Test fun failedPageRestorationKeepsTargetForRetryAndLeavingCancelsRecovery() = runBlocking<Unit> {
        waitForFeed()
        val previous = server.dispatcher
        var failSearch = true
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.requestUrl!!.encodedPath == "/aweme/v1/web/general/search/single/" && failSearch) {
                    return MockResponse().setResponseCode(503)
                }
                return previous.dispatch(request)
            }
        }
        val target = route(80, BrowserSection.SEARCH, "recover", videoId = "fresh")
        val handle = recreateFromNavigation(BrowserNavigationCheckpoint(user.userId, emptyList(), emptyList(), target))
        withTimeout(5000) { model.state.first { it.restorationError != null } }
        assertFalse(model.state.value.isRestoringPage)
        assertNull(model.state.value.playingVideoId)
        assertEquals(target, BrowserNavigationCheckpoint.decode(handle.get<ArrayList<String>>("browser_navigation")!!)!!.currentPage)
        failSearch = false
        withContext(main) { model.retryPageRestoration() }
        withTimeout(5000) { model.state.first { it.playingVideoId == "fresh" && !it.isRestoringPage } }
        assertNull(model.state.value.restorationError)
        val pending = route(81, BrowserSection.SEARCH, "stale")
        recreateFromNavigation(BrowserNavigationCheckpoint(user.userId, emptyList(), emptyList(), pending))
        withTimeout(5000) { model.state.first { it.isRestoringPage } }
        withContext(main) { model.selectSection(BrowserSection.LIVE) }
        withTimeout(5000) { model.state.first { it.liveRooms.isNotEmpty() } }
        assertNull(model.state.value.restorationError)
        assertFalse(model.state.value.isRestoringPage)
    }

    @Test fun unavailableRestoredVideoCanBeDismissedWithoutWritingHistoryOrOpeningAnotherVideo() = runBlocking<Unit> {
        waitForFeed()
        val target = route(83, BrowserSection.SEARCH, "changed", videoId = "deleted-video")
        val handle = recreateFromNavigation(BrowserNavigationCheckpoint(user.userId, emptyList(), emptyList(), target))
        withTimeout(5000) { model.state.first { it.restorationError != null } }
        assertEquals("fresh", model.state.value.videos.items.single().videoId)
        assertNull(model.state.value.playingVideoId)
        withContext(main) { model.dismissPageRestoration() }
        assertNull(model.state.value.restorationError)
        assertFalse(model.state.value.isRestoringPage)
        assertEquals("fresh", model.state.value.videos.items.single().videoId)
        assertNull(BrowserNavigationCheckpoint.decode(handle.get<ArrayList<String>>("browser_navigation")!!)!!.currentPage.playingVideoId)
    }

    @Test fun freshViewModelResolvesLiveRoomFromNewResponseInsteadOfSavingStreamUrls() = runBlocking<Unit> {
        waitForFeed()
        val target = route(84, BrowserSection.LIVE, count = 0).copy(playingLiveRoomId = "room")
        val handle = recreateFromNavigation(BrowserNavigationCheckpoint(user.userId, emptyList(), emptyList(), target))
        withTimeout(5000) { model.state.first { it.playingLiveRoom?.roomId == "room" && !it.isRestoringPage } }
        assertEquals("live", model.state.value.playingLiveRoom?.title)
        assertFalse(handle.get<ArrayList<String>>("browser_navigation")!!.any { it.contains("http") })
    }

    private fun response(fields: String) = MockResponse().setBody("{\"status_code\":0,$fields}")
    private suspend fun waitForFeed() = withTimeout(5000) { model.state.first { it.videos.items.firstOrNull()?.videoId == "feed" } }

    @Test fun portraitFilterCanRestoreOriginalFeedWithoutReloading() = runBlocking<Unit> {
        waitForFeed()
        val wideEntries = (1..8).joinToString(",") { i ->
            """{"aweme_id":"wide-$i","video":{"width":1920,"height":1080,"play_addr":{"url_list":["https://example.test/wide-$i.mp4"]}}}"""
        }
        val tallEntries = (1..4).joinToString(",") { i ->
            """{"aweme_id":"tall-$i","video":{"width":1080,"height":1920,"play_addr":{"url_list":["https://example.test/tall-$i.mp4"]}}}"""
        }
        feedFields = """"aweme_list":[$wideEntries,$tallEntries],"has_more":true"""
        withContext(main) { model.refresh() }
        val original = withTimeout(5000) { model.state.first { it.videos.items.size == 12 } }
        val requests = server.requestCount
        withContext(main) {
            model.playVideo(original.videos.items.last())
            model.setHidePortraitVideos(true)
        }
        assertEquals((1..8).map { "wide-$it" }, model.state.value.videos.items.map { it.videoId })
        assertNull(model.state.value.playingVideoId)
        assertEquals(original.videos.nextCursor, model.state.value.videos.nextCursor)
        assertTrue(model.state.value.videos.hasMore)
        withContext(main) { model.setHidePortraitVideos(false) }
        assertEquals(original.videos, model.state.value.videos)
        assertEquals(requests, server.requestCount)
    }

    @Test fun portraitFilterDoesNotRemoveSearchOrLibraryResults() = runBlocking<Unit> {
        waitForFeed()
        withContext(main) { model.setHidePortraitVideos(true); model.search("fresh") }
        val result = withTimeout(5000) { model.state.first { it.videos.items.firstOrNull()?.videoId == "fresh" } }
        assertEquals(BrowserSection.SEARCH, result.section)
        withContext(main) { model.returnToCurrentUser() }
        val library = withTimeout(5000) { model.state.first { it.videos.items.firstOrNull()?.videoId == "author-video" } }
        assertEquals(BrowserSection.LIBRARY, library.section)
    }

    @Test fun searchingRecordsHistoryAndDeleteAndClearUpdateVisibleState() = runBlocking<Unit> {
        waitForFeed()
        withContext(main) { model.search("  alpha  ") }
        withTimeout(5000) { model.state.first { it.searchHistory == listOf("alpha") } }
        withContext(main) { model.search("beta") }
        withTimeout(5000) { model.state.first { it.searchHistory == listOf("beta", "alpha") } }
        withContext(main) { model.removeSearchHistory("alpha") }
        withTimeout(5000) { model.state.first { it.searchHistory == listOf("beta") } }
        withContext(main) { model.clearSearchHistory() }
        withTimeout(5000) { model.state.first { it.searchHistory.isEmpty() } }
        assertNull(model.state.value.searchHistoryError)
    }

    @Test fun switchingSearchCancelsPreviousResults() = runBlocking<Unit> {
        waitForFeed()
        withContext(main) { model.search("stale") }
        var staleRequest: RecordedRequest? = null
        while (staleRequest == null) {
            val candidate = server.takeRequest(2, TimeUnit.SECONDS)!!
            if (candidate.requestUrl!!.encodedPath == "/aweme/v1/web/general/search/single/") {
                staleRequest = candidate
            }
        }
        assertEquals("stale", staleRequest.requestUrl!!.queryParameter("keyword"))
        withContext(main) { model.search("fresh") }
        val state = withTimeout(5000) { model.state.first { it.videos.items.firstOrNull()?.videoId == "fresh" } }
        assertEquals("fresh", state.searchQuery)
        assertEquals(BrowserSection.SEARCH, state.section)
        assertFalse(state.videos.isLoading)
    }

    @Test fun switchingToLiveClearsVideoPaginationAndLoadsRooms() = runBlocking<Unit> {
        waitForFeed()
        withContext(main) { model.selectSection(BrowserSection.LIVE) }
        val state = withTimeout(5000) { model.state.first { it.liveRooms.isNotEmpty() } }
        assertTrue(state.videos.items.isEmpty())
        assertFalse(state.isLoadingLiveRooms)
        withContext(main) { model.playLiveRoom(state.liveRooms.single()) }
        assertEquals("room", model.state.value.playingLiveRoom?.roomId)
        withContext(main) { model.closePlayer() }
        assertNull(model.state.value.playingLiveRoom)
    }

    @Test fun videoDetailsCanOpenAuthorAndReturnToOwnProfile() = runBlocking<Unit> {
        val state = waitForFeed()
        withContext(main) { model.playVideo(state.videos.items.single()); model.showVideoDetail() }
        val detail = withTimeout(5000) { model.state.first { it.videoDetail != null } }.videoDetail!!
        assertEquals("detail", detail.description)
        withContext(main) { model.openUser(detail.author!!) }
        val authorState = withTimeout(5000) { model.state.first { it.videos.items.firstOrNull()?.videoId == "author-video" } }
        assertEquals("other", authorState.viewedUser?.userId)
        assertFalse(authorState.isDetailVisible)
        assertNull(authorState.playingVideoId)
        withContext(main) { model.returnToCurrentUser() }
        assertEquals(user.userId, model.state.value.viewedUser?.userId)
    }

    @Test fun returningFromAuthorRestoresSearchPlayerAndItsPaginationWithoutReloading() = runBlocking<Unit> {
        waitForFeed()
        val previousDispatcher = server.dispatcher
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                if (url.encodedPath != "/aweme/v1/web/general/search/single/") return previousDispatcher.dispatch(request)
                val offset = url.queryParameter("offset") ?: "0"
                return response("\"aweme_list\":[{\"aweme_id\":\"result-$offset\"}],\"cursor\":${offset.toInt() + 10},\"has_more\":true")
            }
        }
        withContext(main) { model.search("original query") }
        withTimeout(5000) { model.state.first { it.videos.items.firstOrNull()?.videoId == "result-0" } }
        withContext(main) { model.loadNextPage() }
        val source = withTimeout(5000) { model.state.first { it.videos.items.size == 2 } }
        withContext(main) {
            model.playVideo(source.videos.items.last())
            model.openUser(UserProfile("author", "author-sec", "Author"))
        }
        withTimeout(5000) { model.state.first { it.videos.items.firstOrNull()?.videoId == "author-video" && !it.isLoadingProfile } }
        val requests = server.requestCount
        withContext(main) { model.navigateBack() }
        assertEquals(source.pageEntryId, model.state.value.pageEntryId)
        assertEquals("original query", model.state.value.searchQuery)
        assertEquals("result-10", model.state.value.playingVideoId)
        assertEquals(source.videos, model.state.value.videos)
        assertEquals(requests, server.requestCount)
        withContext(main) { model.closePlayer(); model.loadNextPage() }
        val restored = withTimeout(5000) { model.state.first { it.videos.items.size == 3 } }
        assertEquals(listOf("result-0", "result-10", "result-20"), restored.videos.items.map { it.videoId })
    }

    @Test fun nestedAuthorsUnwindToTheOriginalLibraryTab() = runBlocking<Unit> {
        waitForFeed()
        withContext(main) { model.returnToCurrentUser() }
        withTimeout(5000) { model.state.first { it.videos.items.isNotEmpty() } }
        withContext(main) { model.selectTab(LibraryTab.FOLLOWING) }
        withTimeout(5000) { model.state.first { !it.following.isLoading } }
        val sourceId = model.state.value.pageEntryId
        withContext(main) { model.openUser(UserProfile("first", "first-sec", "First")) }
        withTimeout(5000) { model.state.first { it.videos.items.isNotEmpty() } }
        val firstId = model.state.value.pageEntryId
        withContext(main) { model.openUser(UserProfile("second", "second-sec", "Second")) }
        withTimeout(5000) { model.state.first { it.videos.items.isNotEmpty() } }
        withContext(main) { model.navigateBack() }
        assertEquals("first", model.state.value.viewedUser?.userId)
        assertEquals(firstId, model.state.value.pageEntryId)
        withContext(main) { model.navigateBack() }
        assertEquals(user, model.state.value.viewedUser)
        assertEquals(LibraryTab.FOLLOWING, model.state.value.selectedTab)
        assertEquals(sourceId, model.state.value.pageEntryId)
        assertFalse(model.state.value.hasPreviousPage)
    }

    @Test fun rootSectionsKeepTheirListsAndLeavingAuthorClearsOnlyTheNestedStack() = runBlocking<Unit> {
        val feed = waitForFeed()
        withContext(main) { model.search("saved query") }
        val search = withTimeout(5000) { model.state.first { it.videos.items.firstOrNull()?.videoId == "fresh" } }
        withContext(main) { model.openUser(UserProfile("other", "other-sec", "Other")) }
        withTimeout(5000) { model.state.first { it.videos.items.firstOrNull()?.videoId == "author-video" && !it.isLoadingProfile } }
        val requests = server.requestCount
        withContext(main) { model.selectSection(BrowserSection.RECOMMENDED) }
        assertEquals(feed.videos, model.state.value.videos)
        assertFalse(model.state.value.hasPreviousPage)
        withContext(main) { model.selectSection(BrowserSection.SEARCH) }
        assertEquals(search.pageEntryId, model.state.value.pageEntryId)
        assertEquals(search.videos, model.state.value.videos)
        assertEquals(requests, server.requestCount)
        assertEquals(2, model.state.value.retainedPageIds.size)
    }

    @Test fun returningToAnInterruptedSearchDoesNotLeaveAnInfiniteSpinner() = runBlocking<Unit> {
        waitForFeed()
        withContext(main) { model.search("stale") }
        withTimeout(5000) { model.state.first { it.videos.isLoading } }
        withContext(main) { model.openUser(UserProfile("other", "other-sec", "Other")) }
        withTimeout(5000) { model.state.first { it.videos.items.firstOrNull()?.videoId == "author-video" } }
        withContext(main) { model.navigateBack() }
        val restored = withTimeout(5000) { model.state.first { it.section == BrowserSection.SEARCH && !it.videos.isLoading } }
        assertTrue(restored.videos.hasMore)
        assertTrue(restored.videos.items.isEmpty())
        assertEquals("stale", restored.searchQuery)
    }

    @Test fun signOutDiscardsNavigationPagesAndCannotRestorePreviousAccountData() = runBlocking<Unit> {
        waitForFeed()
        withContext(main) { model.openUser(UserProfile("other", "other-sec", "Other")) }
        withTimeout(5000) { model.state.first { it.videos.items.isNotEmpty() } }
        withContext(main) { model.signOut() }
        withTimeout(5000) { model.state.first { it.currentUser == null } }
        withContext(main) { model.navigateBack() }
        assertTrue(model.state.value.videos.items.isEmpty())
        assertTrue(model.state.value.retainedPageIds.isEmpty())
        assertFalse(model.state.value.hasPreviousPage)
    }

    @Test fun authorProfileRefreshUpdatesHeaderAndFailureKeepsWorksAvailable() = runBlocking<Unit> {
        waitForFeed()
        val previous = server.dispatcher
        var fail = true
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.requestUrl!!.encodedPath != "/aweme/v1/web/user/profile/other/") return previous.dispatch(request)
                return if (fail) MockResponse().setResponseCode(503) else response(
                    """"user":{"uid":"author","sec_uid":"author-sec","nickname":"完整作者","signature":"完整简介","follower_count":42}""",
                )
            }
        }
        withContext(main) { model.openUser(UserProfile("author", "author-sec", "摘要作者")) }
        val failed = withTimeout(5000) { model.state.first { it.profileError != null && it.videos.items.isNotEmpty() } }
        assertEquals("摘要作者", failed.viewedUser?.nickname)
        assertEquals("author-video", failed.videos.items.single().videoId)
        fail = false
        withContext(main) { model.refresh() }
        val updated = withTimeout(5000) { model.state.first { it.viewedUser?.biography == "完整简介" } }
        assertEquals("完整作者", updated.viewedUser?.nickname)
        assertEquals(42L, updated.viewedUser?.followerCount)
        assertNull(updated.profileError)
        assertFalse(updated.isLoadingProfile)
    }

    @Test fun leavingAuthorCancelsProfileRequestAndCannotOverwriteRestoredSource() = runBlocking<Unit> {
        waitForFeed()
        val previous = server.dispatcher
        val profileRequests = CopyOnWriteArrayList<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.requestUrl!!.encodedPath != "/aweme/v1/web/user/profile/other/") return previous.dispatch(request)
                profileRequests += request.requestUrl!!.queryParameter("sec_user_id")!!
                return MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
            }
        }
        withContext(main) { model.openUser(UserProfile("slow", "slow-sec", "Slow")) }
        withTimeout(5000) { while (profileRequests.isEmpty()) delay(10) }
        withContext(main) { model.navigateBack() }
        withTimeout(5000) { while (!cancelledPaths.contains("/aweme/v1/web/user/profile/other/")) delay(10) }
        assertEquals(BrowserSection.RECOMMENDED, model.state.value.section)
        assertEquals(user, model.state.value.viewedUser)
        assertFalse(model.state.value.isLoadingProfile)
    }

    @Test fun selectingVideoRecordsHistoryOnceAndFailureDoesNotInterruptPlayback() = runBlocking<Unit> {
        waitForFeed()
        val writes = CopyOnWriteArrayList<String>()
        val previous = server.dispatcher
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.requestUrl!!.encodedPath != "/aweme/v1/web/history/write/") return previous.dispatch(request)
                writes += request.body.readUtf8()
                return MockResponse().setResponseCode(503)
            }
        }
        feedFields = """"aweme_list":[{"aweme_id":"recordable","author":{"uid":"author","sec_uid":"author-sec"},"video":{"play_addr":{"url_list":["https://example.test/a.mp4"]}}}],"has_more":false"""
        withContext(main) { model.refresh() }
        val item = withTimeout(5000) { model.state.first { it.videos.items.firstOrNull()?.videoId == "recordable" } }.videos.items.single()
        withContext(main) { model.playVideo(item); model.playVideo(item) }
        withTimeout(5000) { while (writes.isEmpty() || client.dispatcher.runningCallsCount() > 0) delay(10) }
        assertEquals(1, writes.size)
        assertTrue(writes.single().contains("aweme_id=recordable"))
        assertEquals("recordable", model.state.value.playingVideoId)
        assertNull(model.state.value.discoveryError)
        withContext(main) { model.closePlayer(); model.playVideo(item) }
        withTimeout(5000) { while (writes.size < 2) delay(10) }
    }

    @Test fun signingOutCancelsPendingHistoryAndDoesNotReplayItOnSignIn() = runBlocking<Unit> {
        waitForFeed()
        val writes = CopyOnWriteArrayList<String>()
        val previous = server.dispatcher
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.requestUrl!!.encodedPath != "/aweme/v1/web/history/write/") return previous.dispatch(request)
                writes += request.body.readUtf8()
                return MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
            }
        }
        feedFields = """"aweme_list":[{"aweme_id":"recordable","author":{"uid":"author","sec_uid":"author-sec"},"video":{"play_addr":{"url_list":["https://example.test/a.mp4"]}}}],"has_more":false"""
        withContext(main) { model.refresh() }
        val item = withTimeout(5000) { model.state.first { it.videos.items.firstOrNull()?.videoId == "recordable" } }.videos.items.single()
        withContext(main) { model.playVideo(item) }
        withTimeout(5000) { while (writes.isEmpty()) delay(10) }
        withContext(main) { model.signOut() }
        withTimeout(5000) { model.state.first { it.currentUser == null } }
        withTimeout(5000) { while (!cancelledPaths.contains("/aweme/v1/web/history/write/")) delay(10) }
        withContext(main) { model.signIn("sessionid=new-synthetic") }
        withTimeout(5000) { model.state.first { it.currentUser != null && it.videos.items.isNotEmpty() } }
        assertEquals(1, writes.size)
        assertNull(model.state.value.playingVideoId)
    }

    @Test fun signOutRemovesAuthenticatedUiBeforeSlowStorageFinishes() = runBlocking<Unit> {
        val clearStarted = CompletableDeferred<Unit>()
        val finishClear = CompletableDeferred<Unit>()
        var saved: SessionCookie? = SessionCookie.parse("sessionid=synthetic")
        val sessionStore = object : SessionStore {
            override suspend fun readCookie() = saved
            override suspend fun writeCookie(cookie: SessionCookie) { saved = cookie }
            override suspend fun clearCookie() { clearStarted.complete(Unit); finishClear.await(); saved = null }
        }
        replaceSessionStore(sessionStore)
        val item = waitForFeed().videos.items.single()
        try {
            withContext(main) { model.playVideo(item); model.signOut() }
            withTimeout(5000) { clearStarted.await() }
            withContext(main) {
                assertNull(model.state.value.currentUser)
                assertTrue(model.state.value.isAuthenticating)
                assertNull(model.state.value.playingVideoId)
                assertTrue(model.state.value.retainedPageIds.isEmpty())
                model.search("must-not-send")
                model.openUser(UserProfile("other", "other-sec", "other"))
                model.playVideo(item)
                assertEquals(BrowserSection.RECOMMENDED, model.state.value.section)
                assertNull(model.state.value.playingVideoId)
            }
        } finally { finishClear.complete(Unit) }
        withTimeout(5000) { model.state.first { !it.isAuthenticating && it.currentUser == null } }
        assertNull(saved)
    }

    @Test fun failedLogoutShowsStorageErrorOnLoginScreenAndCanRetry() = runBlocking<Unit> {
        var shouldFail = true
        var saved: SessionCookie? = SessionCookie.parse("sessionid=synthetic")
        val sessionStore = object : SessionStore {
            override suspend fun readCookie() = saved
            override suspend fun writeCookie(cookie: SessionCookie) { saved = cookie }
            override suspend fun clearCookie() {
                if (shouldFail) throw SessionStorageException()
                saved = null
            }
        }
        replaceSessionStore(sessionStore)
        waitForFeed()
        withContext(main) { model.signOut() }
        val failed = withTimeout(5000) { model.state.first { it.authenticationError != null } }
        assertNull(failed.currentUser)
        assertFalse(failed.isAuthenticating)
        assertNotNull("Failed storage removal must remain visible, not reported as a success", saved)
        withContext(main) { shouldFail = false; model.signOut() }
        withTimeout(5000) { model.state.first { !it.isAuthenticating && it.authenticationError == null } }
        assertNull(saved)
        withContext(main) { model.restoreSession() }
        withTimeout(5000) { model.state.first { !it.isAuthenticating } }
        assertNull(model.state.value.currentUser)
    }

    @Test fun adjacentLiveRoomAndPlaybackUrlRefreshUpdateVisibleState() = runBlocking<Unit> {
        waitForFeed()
        val previous = server.dispatcher
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.requestUrl!!.encodedPath) {
                    "/webcast/web/feed/follow/" -> response(
                        """"data":{"data":[{"room":{"room_id":"room-1","title":"Live 1"}},{"room":{"room_id":"room-2","title":"Live 2"}}]}""",
                    )
                    "/aweme/v1/web/aweme/detail/" -> response(
                        """"aweme_detail":{"aweme_id":"feed","desc":"refreshed","video":{"play_addr":{"url_list":["https://example.test/refreshed.mp4"]}}}""",
                    )
                    else -> previous.dispatch(request)
                }
            }
        }
        val refreshedUrl = withContext(main) {
            assertNull(model.refreshVideoPlaybackUrl("../invalid"))
            model.refreshVideoPlaybackUrl("feed")
        }
        assertEquals("https://example.test/refreshed.mp4", refreshedUrl)
        assertEquals("refreshed", model.state.value.videos.items.single().description)

        withContext(main) { model.selectSection(BrowserSection.LIVE) }
        val liveState = withTimeout(5000) { model.state.first { it.liveRooms.size == 2 } }
        withContext(main) {
            model.playLiveRoom(liveState.liveRooms.first())
            assertEquals("room-1", model.state.value.playingLiveRoom?.roomId)
            model.playAdjacentLiveRoom(1)
            assertEquals("room-2", model.state.value.playingLiveRoom?.roomId)
            model.playAdjacentLiveRoom(1)
            assertEquals("room-2", model.state.value.playingLiveRoom?.roomId)
            model.playAdjacentLiveRoom(-1)
            assertEquals("room-1", model.state.value.playingLiveRoom?.roomId)
        }
    }

    @Test fun detailDialogSyncsAcrossAdjacentPlayClosePlayerAndPortraitFilter() = runBlocking<Unit> {
        waitForFeed()
        val previous = server.dispatcher
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                if (url.encodedPath == "/aweme/v1/web/aweme/detail/") {
                    val id = url.queryParameter("aweme_id")!!
                    return response(""""aweme_detail":{"aweme_id":"$id","desc":"detail-$id"}""")
                }
                return previous.dispatch(request)
            }
        }
        feedFields = """"aweme_list":[
            {"aweme_id":"wide-1","video":{"width":1920,"height":1080,"play_addr":{"url_list":["https://example.test/1.mp4"]}}},
            {"aweme_id":"tall-2","video":{"width":1080,"height":1920,"play_addr":{"url_list":["https://example.test/2.mp4"]}}}
        ],"has_more":false"""
        withContext(main) { model.refresh() }
        val loaded = withTimeout(5000) { model.state.first { it.videos.items.size == 2 } }

        withContext(main) {
            model.playVideo(loaded.videos.items.first())
            model.showVideoDetail()
        }
        withTimeout(5000) { model.state.first { it.videoDetail?.videoId == "wide-1" } }

        // Switching to adjacent video reloads detail for the new video instead of showing stale detail.
        withContext(main) { model.playAdjacentVideo(1) }
        val secondDetail = withTimeout(5000) { model.state.first { it.videoDetail?.videoId == "tall-2" } }
        assertTrue(secondDetail.isDetailVisible)
        assertEquals("detail-tall-2", secondDetail.videoDetail?.description)

        // Portrait filter removing playingVideoId also closes detail dialog.
        withContext(main) { model.setHidePortraitVideos(true) }
        assertNull(model.state.value.playingVideoId)
        assertFalse(model.state.value.isDetailVisible)
        assertNull(model.state.value.videoDetail)

        // Closing player explicitly also dismisses detail dialog.
        withContext(main) {
            model.setHidePortraitVideos(false)
            model.playVideo(model.state.value.videos.items.first())
            model.showVideoDetail()
        }
        withTimeout(5000) { model.state.first { it.videoDetail?.videoId == "wide-1" } }
        withContext(main) { model.closePlayer() }
        assertFalse(model.state.value.isDetailVisible)
        assertNull(model.state.value.videoDetail)
    }

    @Test fun loginRequiredClearsExpiredSessionAndSignOutCleansHistoryAndMediaCache() = runBlocking<Unit> {
        var saved: SessionCookie? = SessionCookie.parse("sessionid=synthetic")
        var cleanupCalls = 0
        val history = SearchHistoryRepository(InMemorySearchHistoryStore())
        val api = DouyinApiClient(DouyinRequestFactory(RequestSigner { _, _ -> "synthetic" }, server.url("/")), SignedRequestExecutor(client))
        val sessionStore = object : SessionStore {
            override suspend fun readCookie() = saved
            override suspend fun writeCookie(cookie: SessionCookie) { saved = cookie }
            override suspend fun clearCookie() { saved = null }
        }
        withContext(main) {
            store.clear()
            model = BrowserViewModel(
                SessionRepository(sessionStore) { user },
                VideoRepository(api),
                searchHistory = history,
                onSignOutCleanup = { cleanupCalls++ },
            )
            store = ViewModelStore().apply { put("browser", model) }
        }
        waitForFeed()
        withContext(main) { model.search("cleanup-query") }
        withTimeout(5000) { model.state.first { it.searchHistory == listOf("cleanup-query") } }
        withContext(main) { model.signOut() }
        withTimeout(5000) { model.state.first { !it.isAuthenticating && it.currentUser == null } }
        assertTrue(model.state.value.searchHistory.isEmpty())
        assertEquals(1, cleanupCalls)
        assertNull(saved)

        // Sign back in, then trigger ApiException.LoginRequired (status_code = 8).
        withContext(main) { model.signIn("sessionid=relogin") }
        waitForFeed()
        assertNotNull(saved)
        val previous = server.dispatcher
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.requestUrl!!.encodedPath == "/webcast/web/feed/follow/" ||
                    request.requestUrl!!.encodedPath == "/aweme/v1/web/user/profile/self/") {
                    return MockResponse().setBody("""{"status_code":8}""")
                }
                return previous.dispatch(request)
            }
        }
        withContext(main) { model.selectSection(BrowserSection.LIVE) }
        val expired = withTimeout(5000) { model.state.first { !it.isAuthenticating && it.currentUser == null && it.authenticationError != null } }
        assertEquals("登录已失效，请重新登录", expired.authenticationError)
        assertNull(saved)
        assertEquals(2, cleanupCalls)
    }

    @Test fun cancelledSignOutCannotSupersedeRapidSubsequentSignIn() = runBlocking<Unit> {
        var saved: SessionCookie? = SessionCookie.parse("sessionid=old-user")
        val api = DouyinApiClient(DouyinRequestFactory(RequestSigner { _, _ -> "synthetic" }, server.url("/")), SignedRequestExecutor(client))
        val cleanupEntered = CompletableDeferred<Unit>()
        val allowCleanupFinish = CompletableDeferred<Unit>()
        val sessionStore = object : SessionStore {
            override suspend fun readCookie() = saved
            override suspend fun writeCookie(cookie: SessionCookie) { saved = cookie }
            override suspend fun clearCookie() { saved = null }
        }
        withContext(main) {
            store.clear()
            model = BrowserViewModel(
                SessionRepository(sessionStore) { user },
                VideoRepository(api),
                onSignOutCleanup = {
                    cleanupEntered.complete(Unit)
                    runBlocking { allowCleanupFinish.await() }
                },
            )
            store = ViewModelStore().apply { put("browser", model) }
        }
        waitForFeed()
        withContext(main) { model.signOut() }
        withTimeout(5000) { cleanupEntered.await() }

        // User signs back in while slow disk cleanup from the previous sign-out is still running.
        withContext(main) { model.signIn("sessionid=fresh-relogin") }
        allowCleanupFinish.complete(Unit)

        val relogged = withTimeout(5000) {
            model.state.first { !it.isAuthenticating && it.currentUser != null && it.videos.items.isNotEmpty() }
        }
        assertNull(relogged.authenticationError)
        assertEquals("fresh-relogin", saved?.getValue("sessionid"))
    }

    @Test fun searchWithQuerySkipsHotSearchAndInterruptedDiscoveryRecoversOnReturn() = runBlocking<Unit> {
        waitForFeed()
        val hotSearchCalls = AtomicInteger(0)
        var stallLive = true
        var stallHot = true
        val previous = server.dispatcher
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.requestUrl!!.encodedPath) {
                    "/aweme/v1/web/hot/search/list/" -> {
                        hotSearchCalls.incrementAndGet()
                        if (stallHot) MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
                        else MockResponse().setBody("""{"status_code":0,"data":{"word_list":[{"word":"热门词","position":1}]}}""")
                    }
                    "/webcast/web/feed/follow/" -> {
                        if (stallLive) MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
                        else previous.dispatch(request)
                    }
                    else -> previous.dispatch(request)
                }
            }
        }

        // Start LIVE, interrupt before completion, switch back once live server responds.
        withContext(main) { model.selectSection(BrowserSection.LIVE) }
        withTimeout(5000) { model.state.first { it.isLoadingLiveRooms } }
        withContext(main) { model.selectSection(BrowserSection.RECOMMENDED) }
        stallLive = false
        withContext(main) { model.selectSection(BrowserSection.LIVE) }
        val recoveredLive = withTimeout(5000) { model.state.first { it.liveRooms.isNotEmpty() && !it.isLoadingLiveRooms } }
        assertEquals("room", recoveredLive.liveRooms.single().roomId)

        // Start SEARCH hot-search landing, interrupt before completion, return and recover.
        withContext(main) { model.selectSection(BrowserSection.SEARCH) }
        withTimeout(5000) { while (hotSearchCalls.get() == 0) delay(10) }
        withContext(main) { model.selectSection(BrowserSection.RECOMMENDED) }
        stallHot = false
        withContext(main) { model.selectSection(BrowserSection.SEARCH) }
        val recoveredHot = withTimeout(5000) { model.state.first { it.hotSearches.isNotEmpty() } }
        assertEquals("热门词", recoveredHot.hotSearches.single().keyword)

        // Explicit search must not trigger another hot-search request.
        val beforeExplicitSearch = hotSearchCalls.get()
        withContext(main) { model.search("fresh") }
        withTimeout(5000) { model.state.first { it.videos.items.firstOrNull()?.videoId == "fresh" } }
        assertEquals(beforeExplicitSearch, hotSearchCalls.get())
    }

    @Test fun allPortraitRecommendationsAutoLoadAtMostTwoExtraPagesAndStackCapsAt64Pages() = runBlocking<Unit> {
        val handle = recreateFromNavigation(null, minRecommendationItems = 1)
        val firstSessionId = withTimeout(5000) { model.state.first { it.navigationSessionId.isNotEmpty() } }.navigationSessionId
        waitForFeed()

        val feedCalls = AtomicInteger(0)
        val previous = server.dispatcher
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.requestUrl!!.encodedPath == "/aweme/v1/web/tab/feed/") {
                    val pageNum = feedCalls.incrementAndGet()
                    return response(
                        """"aweme_list":[{"aweme_id":"portrait-$pageNum","video":{"width":1080,"height":1920,"play_addr":{"url_list":["https://example.test/$pageNum.mp4"]}}}],"cursor":$pageNum,"has_more":true""",
                    )
                }
                return previous.dispatch(request)
            }
        }
        withContext(main) {
            model.setHidePortraitVideos(true)
            model.refresh()
        }
        withTimeout(5000) {
            while (feedCalls.get() < 4) delay(10)
            model.state.first { !it.videos.isLoading }
        }
        delay(100)
        assertEquals("Initial page + at most 3 sparse auto-continuations", 4, feedCalls.get())
        assertTrue(model.state.value.videos.items.isEmpty())
        assertTrue(model.state.value.videos.hasMore)

        // Opening 70 nested authors caps total saved routes at 64 and keeps root page intact.
        withContext(main) {
            for (i in 1..70) {
                model.openUser(UserProfile("author-$i", "sec-$i", "Author $i"))
            }
        }
        withTimeout(5000) { model.state.first { it.viewedUser?.userId == "author-70" } }
        val encoded = handle.get<ArrayList<String>>("browser_navigation")
        assertNotNull("64-page cap must keep navigation checkpoint valid", encoded)
        val decoded = BrowserNavigationCheckpoint.decode(encoded!!)!!
        assertEquals(64, decoded.rootPages.size + decoded.previousPages.size + 1)
        assertEquals(BrowserSection.RECOMMENDED, decoded.previousPages.first().section)

        // Process restoration reuses navigationSessionId; manual sign-in rotates it.
        val restoredHandle = recreateFromNavigation(decoded, existingHandle = handle, minRecommendationItems = 1)
        val restoredSessionId = withTimeout(5000) { model.state.first { it.navigationSessionId.isNotEmpty() } }.navigationSessionId
        assertEquals(firstSessionId, restoredSessionId)
        assertEquals(firstSessionId, restoredHandle.get<String>("browser_navigation_session"))
        withContext(main) { model.signIn("sessionid=manual-relogin") }
        val reloginSessionId = withTimeout(5000) {
            model.state.first { it.navigationSessionId.isNotEmpty() && it.navigationSessionId != firstSessionId }
        }.navigationSessionId
        assertNotEquals(firstSessionId, reloginSessionId)
    }

    @Test fun sparseRecommendationsAutoTopUpUntilEightVisibleCards() = runBlocking<Unit> {
        recreateFromNavigation(null, minRecommendationItems = 1)
        waitForFeed()
        val feedCalls = AtomicInteger(0)
        val previous = server.dispatcher
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.requestUrl!!.encodedPath == "/aweme/v1/web/tab/feed/") {
                    val pageNum = feedCalls.incrementAndGet()
                    val wideItems = (1..3).joinToString(",") { idx ->
                        val id = "wide-$pageNum-$idx"
                        """{"aweme_id":"$id","video":{"width":1920,"height":1080,"play_addr":{"url_list":["https://example.test/$id.mp4"]}}}"""
                    }
                    val tallItem = """{"aweme_id":"tall-$pageNum","video":{"width":1080,"height":1920,"play_addr":{"url_list":["https://example.test/t-$pageNum.mp4"]}}}"""
                    return response(""""aweme_list":[$wideItems,$tallItem],"cursor":$pageNum,"has_more":true""")
                }
                return previous.dispatch(request)
            }
        }
        withContext(main) {
            model.setHidePortraitVideos(true)
            model.refresh()
        }
        val filled = withTimeout(5000) {
            model.state.first { !it.videos.isLoading && it.videos.items.size >= 8 }
        }
        delay(80)
        // 3 wide items per page -> 3 pages = 9 wide items (>= 8), stops without fetching 4th page!
        assertEquals(9, filled.videos.items.size)
        assertEquals(3, feedCalls.get())
    }

    @Test fun playerRollingAheadBufferPrefetchesAtTenRemainingAndQueuesTailAdvance() = runBlocking<Unit> {
        waitForFeed()
        val searchCalls = AtomicInteger(0)
        val releaseThirdPage = CompletableDeferred<Unit>()
        val previous = server.dispatcher
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                if (url.encodedPath != "/aweme/v1/web/general/search/single/") return previous.dispatch(request)
                val callIndex = searchCalls.incrementAndGet()
                val offset = url.queryParameter("offset")?.toIntOrNull() ?: 0
                return when (callIndex) {
                    1 -> {
                        val items = (0 until 12).joinToString(",") { i ->
                            """{"aweme_id":"s-$i","video":{"play_addr":{"url_list":["https://example.test/s-$i.mp4"]}}}"""
                        }
                        response(""""aweme_list":[$items],"cursor":12,"has_more":true""")
                    }
                    2 -> {
                        val items = (12 until 14).joinToString(",") { i ->
                            """{"aweme_id":"s-$i","video":{"play_addr":{"url_list":["https://example.test/s-$i.mp4"]}}}"""
                        }
                        response(""""aweme_list":[$items],"cursor":14,"has_more":true""")
                    }
                    else -> {
                        runBlocking { releaseThirdPage.await() }
                        response(""""aweme_list":[{"aweme_id":"s-$offset","video":{"play_addr":{"url_list":["https://example.test/s-$offset.mp4"]}}}],"cursor":${offset + 1},"has_more":false""")
                    }
                }
            }
        }

        try {
            withContext(main) { model.search("rolling") }
            val initial = withTimeout(5000) { model.state.first { it.videos.items.size == 12 && !it.videos.isLoading } }
            assertEquals(1, searchCalls.get())

            // Playing #1 (index 0, 11 ahead >= 10) and #2 (index 1, 10 ahead >= 10) keeps buffer satisfied.
            withContext(main) {
                model.playVideo(initial.videos.items[0])
                model.playAdjacentVideo(1)
            }
            assertEquals("s-1", model.state.value.playingVideoId)
            assertEquals(1, searchCalls.get())

            // Stepping to #3 (index 2, 9 ahead < 10) immediately prefetches page 2 -> 14 items (11 ahead >= 10)!
            withContext(main) { model.playAdjacentVideo(1) }
            assertEquals("s-2", model.state.value.playingVideoId)
            val buffered = withTimeout(5000) { model.state.first { it.videos.items.size == 14 && !it.videos.isLoading } }
            assertEquals(2, searchCalls.get())

            // Jump to the last currently loaded item (s-13) and press DPAD_DOWN while page 3 is still loading.
            withContext(main) {
                model.playVideo(buffered.videos.items.last())
                model.playAdjacentVideo(1)
            }
            assertEquals("s-13", model.state.value.playingVideoId)
            assertTrue("Pressing down at loading tail must queue advance instead of dropping input", model.state.value.isWaitingForNextVideo)
            withTimeout(5000) { while (searchCalls.get() < 3) delay(10) }

            // Once page 3 arrives, player smoothly auto-advances to s-14 and clears waiting banner!
            releaseThirdPage.complete(Unit)
            val advanced = withTimeout(5000) {
                model.state.first { it.playingVideoId == "s-14" && !it.isWaitingForNextVideo }
            }
            assertEquals("s-14", advanced.playingVideoId)
            assertFalse(advanced.isWaitingForNextVideo)
        } finally {
            releaseThirdPage.complete(Unit)
        }
    }

    @Test fun optimisticInteractionsPersistAcrossRecreationAndSurviveTransientUpstreamFailure() = runBlocking<Unit> {
        val interactionStore = InMemoryInteractionStateStore()
        val syncBodies = CopyOnWriteArrayList<String>()
        var failSync = false
        val previous = server.dispatcher
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl!!.encodedPath
                return when (path) {
                    "/aweme/v1/web/commit/item/digg/",
                    "/aweme/v1/web/aweme/collect/",
                    "/aweme/v1/web/commit/follow/user/",
                    -> {
                        syncBodies += "$path:${request.body.readUtf8()}"
                        if (failSync) MockResponse().setResponseCode(503) else response(""""is_digg":0""")
                    }
                    "/aweme/v1/web/aweme/detail/" -> response(
                        """"aweme_detail":{"aweme_id":"v-interact","desc":"#测试 详情","statistics":{"digg_count":10,"collect_count":5},"author":{"uid":"author-1","sec_uid":"sec-author-1","nickname":"创作者"}}""",
                    )
                    else -> previous.dispatch(request)
                }
            }
        }
        feedFields = """"aweme_list":[{"aweme_id":"v-interact","desc":"测试作品","statistics":{"digg_count":10,"collect_count":5},"author":{"uid":"author-1","sec_uid":"sec-author-1","nickname":"创作者"},"video":{"play_addr":{"url_list":["https://example.test/v.mp4"]}}}],"has_more":false"""

        val api = DouyinApiClient(DouyinRequestFactory(RequestSigner { _, _ -> "synthetic" }, server.url("/")), SignedRequestExecutor(client))
        val sessionStore = object : SessionStore {
            override suspend fun readCookie() = SessionCookie.parse("sessionid=synthetic")
            override suspend fun writeCookie(cookie: SessionCookie) = Unit
            override suspend fun clearCookie() = Unit
        }
        withContext(main) {
            store.clear()
            model = BrowserViewModel(
                SessionRepository(sessionStore) { user },
                VideoRepository(api, minRecommendationItems = 1),
                interactionStore = interactionStore,
            )
            store = ViewModelStore().apply { put("browser", model) }
        }
        val initial = withTimeout(5000) { model.state.first { it.videos.items.firstOrNull()?.videoId == "v-interact" } }
        val video = initial.videos.items.single()

        withContext(main) {
            model.playVideo(video)
            model.likeVideo("v-interact")
            model.likeVideo("v-interact")
            assertTrue(model.toggleVideoCollect("v-interact"))
            assertTrue(model.toggleUserFollow(video.author!!))
            model.toggleVideoDetail()
        }

        val updatedItem = model.state.value.videos.items.single()
        assertTrue(updatedItem.isLiked)
        assertEquals(11L, updatedItem.statistics.likeCount)
        assertTrue(updatedItem.isCollected)
        assertEquals(6L, updatedItem.statistics.collectionCount)
        assertTrue(updatedItem.author!!.isFollowed)
        assertTrue(model.state.value.isDetailVisible)

        val detailState = withTimeout(5000) { model.state.first { it.videoDetail != null } }
        assertTrue(detailState.videoDetail!!.isLiked)
        assertTrue(detailState.videoDetail!!.isCollected)
        assertTrue(detailState.videoDetail!!.author!!.isFollowed)
        withTimeout(5000) { while (syncBodies.size < 3) delay(10) }

        // Toggling detail again via MENU key closes it cleanly.
        withContext(main) { model.toggleVideoDetail() }
        assertFalse(model.state.value.isDetailVisible)

        // Upstream 503 when toggling unlike must retain optimistic UI & persisted local override.
        failSync = true
        withContext(main) {
            assertFalse(model.toggleVideoLike("v-interact"))
        }
        assertFalse(model.state.value.videos.items.single().isLiked)
        assertEquals(10L, model.state.value.videos.items.single().statistics.likeCount)
        withTimeout(5000) { while (syncBodies.size < 4) delay(10) }

        // Recreating BrowserViewModel restores persisted overrides even when upstream returns default false flags.
        withContext(main) {
            store.clear()
            model = BrowserViewModel(
                SessionRepository(sessionStore) { user },
                VideoRepository(api, minRecommendationItems = 1),
                interactionStore = interactionStore,
            )
            store = ViewModelStore().apply { put("browser", model) }
        }
        val recreated = withTimeout(5000) { model.state.first { it.videos.items.firstOrNull()?.videoId == "v-interact" } }
        val restoredVideo = recreated.videos.items.single()
        assertFalse(restoredVideo.isLiked)
        assertTrue(restoredVideo.isCollected)
        assertEquals(6L, restoredVideo.statistics.collectionCount)
        assertTrue(restoredVideo.author!!.isFollowed)
    }

    private suspend fun replaceSessionStore(sessionStore: SessionStore) {
        val api = DouyinApiClient(DouyinRequestFactory(RequestSigner { _, _ -> "synthetic" }, server.url("/")), SignedRequestExecutor(client))
        withContext(main) {
            store.clear()
            model = BrowserViewModel(SessionRepository(sessionStore) { user }, VideoRepository(api))
            store = ViewModelStore().apply { put("browser", model) }
        }
    }

    @Test fun interactionStatus8WithValidProfileDoesNotClearSessionAndShowsNotice() = runBlocking<Unit> {
        val interactionStore = InMemoryInteractionStateStore()
        val diggAttempts = AtomicInteger(0)
        val profileAttempts = AtomicInteger(0)
        var savedCookie: SessionCookie? = SessionCookie.parse("sessionid=retained-session")

        val previous = server.dispatcher
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl!!.encodedPath
                return when (path) {
                    "/aweme/v1/web/commit/item/digg/" -> {
                        diggAttempts.incrementAndGet()
                        MockResponse().setBody("""{"status_code":8}""")
                    }
                    "/aweme/v1/web/user/profile/self/" -> {
                        profileAttempts.incrementAndGet()
                        MockResponse().setBody("""{"status_code":0,"user":{"uid":"author-1","sec_uid":"sec-author-1","nickname":"测试创作者"}}""")
                    }
                    else -> previous.dispatch(request)
                }
            }
        }
        feedFields = """"aweme_list":[{"aweme_id":"v-test-8","desc":"测试作品","statistics":{"digg_count":10,"collect_count":5},"author":{"uid":"author-1","sec_uid":"sec-author-1","nickname":"创作者"},"video":{"play_addr":{"url_list":["https://example.test/v.mp4"]}}}],"has_more":false"""

        val api = DouyinApiClient(DouyinRequestFactory(RequestSigner { _, _ -> "synthetic" }, server.url("/")), SignedRequestExecutor(client))
        val sessionStore = object : SessionStore {
            override suspend fun readCookie() = savedCookie
            override suspend fun writeCookie(cookie: SessionCookie) { savedCookie = cookie }
            override suspend fun clearCookie() { savedCookie = null }
        }

        withContext(main) {
            store.clear()
            model = BrowserViewModel(
                SessionRepository(sessionStore) { user },
                VideoRepository(api, minRecommendationItems = 1),
                interactionStore = interactionStore,
                interactionRetryDelaysMs = listOf(10L, 20L),
            )
            store = ViewModelStore().apply { put("browser", model) }
        }
        val initial = withTimeout(5000) { model.state.first { it.videos.items.firstOrNull()?.videoId == "v-test-8" } }
        val video = initial.videos.items.single()

        withContext(main) {
            model.playVideo(video)
            model.likeVideo("v-test-8")
        }

        val updatedState = withTimeout(5000) { model.state.first { it.interactionError != null } }
        assertEquals(3, diggAttempts.get()) // 1 initial + 2 retries
        assertEquals(1, profileAttempts.get()) // 1 profile/self verification
        assertNotNull(savedCookie) // Cookie NOT cleared
        assertNotNull(updatedState.currentUser) // User still logged in
        assertNull(updatedState.authenticationError) // No login expired error
        assertEquals("操作失败，请重试", updatedState.interactionError)
        assertTrue(updatedState.videos.items.single().isLiked) // Optimistic UI retained

        withContext(main) { model.dismissInteractionError() }
        assertNull(model.state.value.interactionError)
    }

    @Test fun interactionStatus8WithExpiredProfileSignsOutCleanly() = runBlocking<Unit> {
        val interactionStore = InMemoryInteractionStateStore()
        val diggAttempts = AtomicInteger(0)
        val profileAttempts = AtomicInteger(0)
        var savedCookie: SessionCookie? = SessionCookie.parse("sessionid=expired-session")

        val previous = server.dispatcher
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl!!.encodedPath
                return when (path) {
                    "/aweme/v1/web/commit/item/digg/" -> {
                        diggAttempts.incrementAndGet()
                        MockResponse().setBody("""{"status_code":8}""")
                    }
                    "/aweme/v1/web/user/profile/self/" -> {
                        profileAttempts.incrementAndGet()
                        MockResponse().setBody("""{"status_code":8}""")
                    }
                    else -> previous.dispatch(request)
                }
            }
        }
        feedFields = """"aweme_list":[{"aweme_id":"v-test-expired","desc":"测试作品","statistics":{"digg_count":10,"collect_count":5},"author":{"uid":"author-1","sec_uid":"sec-author-1","nickname":"创作者"},"video":{"play_addr":{"url_list":["https://example.test/v.mp4"]}}}],"has_more":false"""

        val api = DouyinApiClient(DouyinRequestFactory(RequestSigner { _, _ -> "synthetic" }, server.url("/")), SignedRequestExecutor(client))
        val sessionStore = object : SessionStore {
            override suspend fun readCookie() = savedCookie
            override suspend fun writeCookie(cookie: SessionCookie) { savedCookie = cookie }
            override suspend fun clearCookie() { savedCookie = null }
        }

        withContext(main) {
            store.clear()
            model = BrowserViewModel(
                SessionRepository(sessionStore) { user },
                VideoRepository(api, minRecommendationItems = 1),
                interactionStore = interactionStore,
                interactionRetryDelaysMs = listOf(10L, 20L),
            )
            store = ViewModelStore().apply { put("browser", model) }
        }
        val initial = withTimeout(5000) { model.state.first { it.videos.items.firstOrNull()?.videoId == "v-test-expired" } }
        val video = initial.videos.items.single()

        withContext(main) {
            model.playVideo(video)
            model.likeVideo("v-test-expired")
        }

        val signedOut = withTimeout(5000) {
            model.state.first { !it.isAuthenticating && it.currentUser == null && it.authenticationError != null }
        }
        assertEquals(3, diggAttempts.get())
        assertEquals(1, profileAttempts.get())
        assertNull(savedCookie)
        assertEquals("登录已失效，请重新登录", signedOut.authenticationError)
    }

    @Test fun interactionRecoversOnSecondRetryWithoutErrorNotice() = runBlocking<Unit> {
        val interactionStore = InMemoryInteractionStateStore()
        val diggAttempts = AtomicInteger(0)

        val previous = server.dispatcher
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl!!.encodedPath
                return when (path) {
                    "/aweme/v1/web/commit/item/digg/" -> {
                        val count = diggAttempts.incrementAndGet()
                        if (count < 2) MockResponse().setResponseCode(503) else response(""""is_digg":1""")
                    }
                    else -> previous.dispatch(request)
                }
            }
        }
        feedFields = """"aweme_list":[{"aweme_id":"v-test-retry","desc":"测试作品","statistics":{"digg_count":10,"collect_count":5},"author":{"uid":"author-1","sec_uid":"sec-author-1","nickname":"创作者"},"video":{"play_addr":{"url_list":["https://example.test/v.mp4"]}}}],"has_more":false"""

        val api = DouyinApiClient(DouyinRequestFactory(RequestSigner { _, _ -> "synthetic" }, server.url("/")), SignedRequestExecutor(client))
        val sessionStore = object : SessionStore {
            override suspend fun readCookie() = SessionCookie.parse("sessionid=relogin")
            override suspend fun writeCookie(cookie: SessionCookie) = Unit
            override suspend fun clearCookie() = Unit
        }

        withContext(main) {
            store.clear()
            model = BrowserViewModel(
                SessionRepository(sessionStore) { user },
                VideoRepository(api, minRecommendationItems = 1),
                interactionStore = interactionStore,
                interactionRetryDelaysMs = listOf(10L, 20L),
            )
            store = ViewModelStore().apply { put("browser", model) }
        }
        val initial = withTimeout(5000) { model.state.first { it.videos.items.firstOrNull()?.videoId == "v-test-retry" } }
        val video = initial.videos.items.single()

        withContext(main) {
            model.playVideo(video)
            model.likeVideo("v-test-retry")
        }

        withTimeout(5000) { while (diggAttempts.get() < 2) delay(10) }
        delay(100)
        assertEquals(2, diggAttempts.get())
        assertNull(model.state.value.interactionError)
        assertTrue(model.state.value.videos.items.single().isLiked)
    }

    @Test fun concurrentFailingWritesCoalesceToSingleProfileVerificationCall() = runBlocking<Unit> {
        val interactionStore = InMemoryInteractionStateStore()
        val profileAttempts = AtomicInteger(0)
        var savedCookie: SessionCookie? = SessionCookie.parse("sessionid=concurrent-session")

        val previous = server.dispatcher
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl!!.encodedPath
                return when (path) {
                    "/aweme/v1/web/commit/item/digg/",
                    "/aweme/v1/web/aweme/collect/" -> MockResponse().setBody("""{"status_code":8}""")
                    "/aweme/v1/web/user/profile/self/" -> {
                        profileAttempts.incrementAndGet()
                        Thread.sleep(50)
                        MockResponse().setBody("""{"status_code":0,"user":{"uid":"author-1","sec_uid":"sec-author-1","nickname":"创作者"}}""")
                    }
                    else -> previous.dispatch(request)
                }
            }
        }
        feedFields = """"aweme_list":[{"aweme_id":"v-test-concurrent","desc":"并发测试作品","statistics":{"digg_count":10,"collect_count":5},"author":{"uid":"author-1","sec_uid":"sec-author-1","nickname":"创作者"},"video":{"play_addr":{"url_list":["https://example.test/v.mp4"]}}}],"has_more":false"""

        val api = DouyinApiClient(DouyinRequestFactory(RequestSigner { _, _ -> "synthetic" }, server.url("/")), SignedRequestExecutor(client))
        val sessionStore = object : SessionStore {
            override suspend fun readCookie() = savedCookie
            override suspend fun writeCookie(cookie: SessionCookie) { savedCookie = cookie }
            override suspend fun clearCookie() { savedCookie = null }
        }

        withContext(main) {
            store.clear()
            model = BrowserViewModel(
                SessionRepository(sessionStore) { user },
                VideoRepository(api, minRecommendationItems = 1),
                interactionStore = interactionStore,
                interactionRetryDelaysMs = listOf(5L, 10L),
            )
            store = ViewModelStore().apply { put("browser", model) }
        }
        val initial = withTimeout(5000) { model.state.first { it.videos.items.firstOrNull()?.videoId == "v-test-concurrent" } }
        val video = initial.videos.items.single()

        withContext(main) {
            model.playVideo(video)
            model.likeVideo("v-test-concurrent")
            model.toggleVideoCollect("v-test-concurrent")
        }

        withTimeout(5000) { model.state.first { it.interactionError != null } }
        delay(150)
        assertEquals(1, profileAttempts.get())
        assertNotNull(savedCookie)
        assertNotNull(model.state.value.currentUser)
    }

    @Test fun writeFailurePreservesSessionWhenProfileVerificationFailsWithNetworkError() = runBlocking<Unit> {
        val interactionStore = InMemoryInteractionStateStore()
        var savedCookie: SessionCookie? = SessionCookie.parse("sessionid=network-fail-session")

        val previous = server.dispatcher
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl!!.encodedPath
                return when (path) {
                    "/aweme/v1/web/commit/item/digg/" -> MockResponse().setBody("""{"status_code":8}""")
                    "/aweme/v1/web/user/profile/self/" -> MockResponse().setResponseCode(503)
                    else -> previous.dispatch(request)
                }
            }
        }
        feedFields = """"aweme_list":[{"aweme_id":"v-test-netfail","desc":"网络失败测试","statistics":{"digg_count":10,"collect_count":5},"author":{"uid":"author-1","sec_uid":"sec-author-1","nickname":"创作者"},"video":{"play_addr":{"url_list":["https://example.test/v.mp4"]}}}],"has_more":false"""

        val api = DouyinApiClient(DouyinRequestFactory(RequestSigner { _, _ -> "synthetic" }, server.url("/")), SignedRequestExecutor(client))
        val sessionStore = object : SessionStore {
            override suspend fun readCookie() = savedCookie
            override suspend fun writeCookie(cookie: SessionCookie) { savedCookie = cookie }
            override suspend fun clearCookie() { savedCookie = null }
        }

        withContext(main) {
            store.clear()
            model = BrowserViewModel(
                SessionRepository(sessionStore) { user },
                VideoRepository(api, minRecommendationItems = 1),
                interactionStore = interactionStore,
                interactionRetryDelaysMs = listOf(5L, 10L),
            )
            store = ViewModelStore().apply { put("browser", model) }
        }
        val initial = withTimeout(5000) { model.state.first { it.videos.items.firstOrNull()?.videoId == "v-test-netfail" } }
        val video = initial.videos.items.single()

        withContext(main) {
            model.playVideo(video)
            model.likeVideo("v-test-netfail")
        }

        withTimeout(5000) { model.state.first { it.interactionError != null } }
        assertNotNull(savedCookie)
        assertNotNull(model.state.value.currentUser)
        assertNull(model.state.value.authenticationError)
    }

    @Test fun hotSearchFailureNeverEvictsSession() = runBlocking<Unit> {
        var savedCookie: SessionCookie? = SessionCookie.parse("sessionid=search-session")
        val previous = server.dispatcher
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl!!.encodedPath
                return when (path) {
                    "/aweme/v1/web/hot/search/list/" -> MockResponse().setBody("""{"status_code":8}""")
                    else -> previous.dispatch(request)
                }
            }
        }

        val api = DouyinApiClient(DouyinRequestFactory(RequestSigner { _, _ -> "synthetic" }, server.url("/")), SignedRequestExecutor(client))
        val sessionStore = object : SessionStore {
            override suspend fun readCookie() = savedCookie
            override suspend fun writeCookie(cookie: SessionCookie) { savedCookie = cookie }
            override suspend fun clearCookie() { savedCookie = null }
        }

        withContext(main) {
            store.clear()
            model = BrowserViewModel(
                SessionRepository(sessionStore) { user },
                VideoRepository(api, minRecommendationItems = 1),
            )
            store = ViewModelStore().apply { put("browser", model) }
        }
        waitForFeed()

        withContext(main) { model.selectSection(BrowserSection.SEARCH) }
        val state = withTimeout(5000) { model.state.first { it.discoveryError != null } }
        assertEquals("热搜暂时无法加载，仍可输入关键词搜索", state.discoveryError)
        assertNotNull(savedCookie)
        assertNotNull(state.currentUser)
        assertNull(state.authenticationError)
    }

    @Test fun disabledWriteInteractionsNeverSendCommitRequests() = runBlocking<Unit> {
        val writePaths = CopyOnWriteArrayList<String>()
        val previous = server.dispatcher
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl!!.encodedPath
                if (path in setOf(
                        "/aweme/v1/web/commit/item/digg/",
                        "/aweme/v1/web/aweme/collect/",
                        "/aweme/v1/web/commit/follow/user/",
                    )
                ) {
                    writePaths += path
                }
                return previous.dispatch(request)
            }
        }
        val api = DouyinApiClient(DouyinRequestFactory(RequestSigner { _, _ -> "synthetic" }, server.url("/")), SignedRequestExecutor(client))
        val sessionStore = object : SessionStore {
            override suspend fun readCookie() = SessionCookie.parse("sessionid=readonly-session")
            override suspend fun writeCookie(cookie: SessionCookie) = Unit
            override suspend fun clearCookie() = Unit
        }
        withContext(main) {
            store.clear()
            model = BrowserViewModel(
                SessionRepository(sessionStore) { user },
                VideoRepository(api, minRecommendationItems = 1),
                enableWriteInteractions = false,
            )
            store = ViewModelStore().apply { put("browser", model) }
        }
        val feedState = waitForFeed()
        val video = feedState.videos.items.first()
        val author = UserProfile("other", "other-sec", "作者", isFollowed = false)

        withContext(main) {
            model.likeVideo(video.videoId)
            assertFalse(model.toggleVideoLike(video.videoId))
            assertFalse(model.toggleVideoCollect(video.videoId))
            assertFalse(model.toggleUserFollow(author))
        }
        delay(200)
        assertTrue(writePaths.isEmpty())
        val updated = model.state.value.videos.items.first { it.videoId == video.videoId }
        assertFalse(updated.isLiked)
        assertFalse(updated.isCollected)
        assertNull(model.state.value.interactionError)
    }
}
