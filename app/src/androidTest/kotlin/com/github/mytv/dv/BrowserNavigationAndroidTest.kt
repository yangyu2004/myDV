package com.github.mytv.dv

import android.content.Context
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import com.github.mytv.dv.testing.RestorationTestActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.mytv.dv.auth.*
import com.github.mytv.dv.data.VideoRepository
import com.github.mytv.dv.domain.model.UserProfile
import com.github.mytv.dv.domain.settings.BrowseMode
import com.github.mytv.dv.feature.browser.*
import com.github.mytv.dv.feature.library.LibraryTab
import com.github.mytv.dv.feature.player.VideoDetailDialog
import com.github.mytv.dv.feature.settings.PlaybackSettings
import com.github.mytv.dv.network.*
import com.github.mytv.dv.playback.MediaCache
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.*
import okio.Buffer
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger

@UnstableApi
@RunWith(AndroidJUnit4::class)
class BrowserNavigationAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<RestorationTestActivity>()
    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient
    private lateinit var model: BrowserViewModel
    private lateinit var store: ViewModelStore
    private lateinit var cache: MediaCache
    private lateinit var directory: File
    private var visible by mutableStateOf(true)
    private var exits = 0
    private val searchRequests = AtomicInteger()
    private val searchKeywords = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val followingRequests = AtomicInteger()

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        directory = File(context.cacheDir, "navigation-${System.nanoTime()}")
        cache = MediaCache(context, directory)
        val media = InstrumentationRegistry.getInstrumentation().context.assets.open("playback-fixture.mp4").use { it.readBytes() }
        server = MockWebServer().apply { start(InetAddress.getByName("127.0.0.1"), 0) }
        val mediaUrl = server.url("/fixture.mp4").toString()
        val videos = (0..39).joinToString(",") { """{"aweme_id":"video-$it","desc":"视频 $it","author":{"uid":"author-$it","sec_uid":"sec-$it","nickname":"作者 $it"},"video":{"play_addr":{"url_list":["$mediaUrl"]}}}""" }
        val users = (0..39).joinToString(",") { """{"uid":"author-$it","sec_uid":"sec-$it","nickname":"作者 $it"}""" }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.requestUrl!!.encodedPath) {
                "/fixture.mp4" -> MockResponse().setHeader("Content-Type", "video/mp4").setBody(Buffer().write(media))
                "/aweme/v1/web/tab/feed/" -> response("\"aweme_list\":[$videos],\"has_more\":false")
                "/aweme/v1/web/general/search/single/" -> {
                    searchRequests.incrementAndGet()
                    searchKeywords.add(request.requestUrl!!.queryParameter("keyword").orEmpty())
                    response("\"aweme_list\":[$videos],\"has_more\":false")
                }
                "/aweme/v1/web/user/following/list/" -> {
                    followingRequests.incrementAndGet()
                    response("\"followings\":[$users],\"has_more\":false")
                }
                "/aweme/v1/web/aweme/post/" -> response(""""aweme_list":[{"aweme_id":"author-work","desc":"作者作品"}],"has_more":false""")
                "/aweme/v1/web/aweme/detail/" -> response(""""aweme_detail":{"aweme_id":"video-30","desc":"来源视频详情","author":{"uid":"author-30","sec_uid":"sec-30","nickname":"作者 30"}}""")
                else -> response(""""data":[]""")
            }
        }
        client = OkHttpClient()
        val api = DouyinApiClient(DouyinRequestFactory(RequestSigner { _, _ -> "synthetic" }, server.url("/")), SignedRequestExecutor(client))
        val sessionStore = object : SessionStore {
            override suspend fun readCookie() = SessionCookie.parse("sessionid=synthetic")
            override suspend fun writeCookie(cookie: SessionCookie) = Unit
            override suspend fun clearCookie() = Unit
        }
        compose.runOnIdle {
            model = BrowserViewModel(SessionRepository(sessionStore) { UserProfile("own", "own-sec", "我的主页") }, VideoRepository(api))
            store = ViewModelStore().apply { put("browser", model) }
        }
        compose.runOnIdle {
            RestorationTestActivity.content = {
                MaterialTheme {
                    if (visible) {
                        val state by model.state.collectAsState()
                        BrowserContent(
                            model,
                            state,
                            PlaybackSettings(
                                preloadCount = 1,
                                danmaku = com.github.mytv.dv.domain.danmaku.DanmakuSettings(isEnabled = false),
                                browseMode = BrowseMode.GRID_LIST,
                            ),
                            cache,
                            {},
                            {},
                            onExit = { exits++ },
                        )
                        if (state.isDetailVisible) VideoDetailDialog(state.videoDetail, state.isLoadingDetail, state.detailError,
                            model::showVideoDetail, model::openUser, model::closeVideoDetail)
                    }
                }
            }
        }
        awaitState { it.videos.items.size == 40 }
    }

    @After fun tearDown() {
        compose.runOnIdle { visible = false; RestorationTestActivity.content = null; RestorationTestActivity.discardViewModelsOnDestroy = false; store.clear(); compose.activity.viewModelStore.clear() }
        compose.waitForIdle()
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
        server.shutdown()
        cache.close()
        directory.deleteRecursively()
    }

    @Test fun followingAuthorHardwareBackRestoresOriginalScrolledUserCard() {
        compose.runOnIdle { model.returnToCurrentUser() }
        awaitState { it.videos.items.firstOrNull()?.videoId == "author-work" }
        compose.runOnIdle { model.selectTab(LibraryTab.FOLLOWING) }
        awaitState { it.following.items.size == 40 }
        val sourceId = model.state.value.pageEntryId
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(30)
        compose.onNodeWithText("作者 30").performClick()
        awaitState { it.viewedUser?.userId == "author-30" && it.videos.items.isNotEmpty() }
        compose.onNodeWithText("返回来源").assertIsDisplayed()
        pressBack()
        awaitState { it.pageEntryId == sourceId }
        compose.onNodeWithText("作者 30").assertIsDisplayed().assertIsFocused()
        assertEquals(LibraryTab.FOLLOWING, model.state.value.selectedTab)
        assertEquals(1, followingRequests.get())
    }

    @Test fun playingRecordsHistoryAndAuthorDetailsRefreshWithoutLosingTheReturnStack() {
        val previous = server.dispatcher
        val writes = java.util.concurrent.CopyOnWriteArrayList<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.requestUrl!!.encodedPath) {
                "/aweme/v1/web/history/write/" -> {
                    writes += request.body.readUtf8()
                    response("\"saved\":true")
                }
                "/aweme/v1/web/user/profile/other/" -> response(""""user":{"uid":"author-30","sec_uid":"sec-30","nickname":"作者 30 完整资料","signature":"这是从作者接口补全的简介","follower_count":42,"following_count":8,"total_favorited":126}""")
                else -> previous.dispatch(request)
            }
        }
        compose.runOnIdle { model.search("资料与历史") }
        awaitState { it.section == BrowserSection.SEARCH && it.videos.items.size == 40 }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(30)
        compose.onNodeWithText("视频 30").performClick()
        val player = awaitPlayer()
        compose.waitUntil(5000) { writes.isNotEmpty() }
        assertTrue(writes.single().contains("aweme_id=video-30"))
        assertTrue(writes.single().contains("author_id=author-30"))
        compose.runOnIdle { player.pause(); player.seekTo(4000) }
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_MENU)
        compose.waitUntil(5000) { model.state.value.videoDetail != null }
        compose.onNodeWithText("查看 作者 30 的作品").performClick()
        awaitState { !it.isLoadingProfile && it.viewedUser?.biography?.isNotBlank() == true }
        compose.onNodeWithText("作者 30 完整资料").assertIsDisplayed()
        compose.onNodeWithText("这是从作者接口补全的简介").assertIsDisplayed()
        compose.onNodeWithText("获赞 126    粉丝 42    关注 8").assertIsDisplayed()
        compose.onNodeWithText("来源视频详情").assertDoesNotExist()
        // Compose can be idle before the native dialog window finishes fading out.
        var profileFrame: android.graphics.Bitmap? = null
        var unchangedProfileFrames = 0
        compose.waitUntil(5000) {
            val frame = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            unchangedProfileFrames = if (profileFrame?.sameAs(frame) == true) unchangedProfileFrames + 1 else 0
            profileFrame?.recycle()
            profileFrame = frame
            unchangedProfileFrames >= 2
        }
        val context = ApplicationProvider.getApplicationContext<Context>()
        File(context.cacheDir, "author-profile-preview.png").outputStream().use {
            profileFrame!!.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        profileFrame!!.recycle()
        pressBack()
        val restored = awaitPlayer()
        compose.runOnIdle { assertFalse(restored.playWhenReady) }
        assertEquals("Restoring source playback must not duplicate its history write", 1, writes.size)
        pressBack()
        compose.onNodeWithText("视频 30").assertIsDisplayed().assertIsFocused()
    }

    @Test fun searchedVideoReturnsFromAuthorWithPositionAndPauseThenRestoresCardFocus() {
        compose.runOnIdle { model.search("来源搜索") }
        awaitState { it.section == BrowserSection.SEARCH && it.videos.items.size == 40 }
        val sourceId = model.state.value.pageEntryId
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(30)
        compose.onNodeWithText("视频 30").performClick()
        val original = awaitPlayer()
        compose.runOnIdle { original.pause(); original.seekTo(4000) }
        compose.waitUntil(5000) { var ready = false; compose.runOnIdle { ready = original.playbackState == Player.STATE_READY && original.currentPosition in 3950..4050 }; ready }
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_MENU)
        compose.waitUntil(5000) { model.state.value.videoDetail != null }
        compose.onNodeWithText("查看 作者 30 的作品").performClick()
        awaitState { it.viewedUser?.userId == "author-30" && it.videos.items.isNotEmpty() }
        pressBack()
        awaitState { it.pageEntryId == sourceId && it.playingVideoId == "video-30" }
        val restored = awaitPlayer()
        compose.runOnIdle {
            assertNotSame(original, restored)
            assertTrue(original.isReleased)
            assertFalse(restored.playWhenReady)
            assertTrue("Return must resume the paused source position", restored.currentPosition in 3950..4050)
        }
        pressBack()
        awaitState { it.playingVideoId == null }
        compose.onNodeWithText("视频 30").assertIsDisplayed().assertIsFocused()
        assertEquals("来源搜索", model.state.value.searchQuery)
        assertEquals(1, searchRequests.get())
    }

    @Test fun navigationDrawerOwnsFocusChangesSectionsAndDoesNotConsumeExitConfirmation() {
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(30)
        compose.onNodeWithText("视频 30").performSemanticsAction(SemanticsActions.RequestFocus)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_MENU)
        compose.onNode(hasText("推荐") and hasClickAction()).assertIsFocused()
        var previousFrame: android.graphics.Bitmap? = null
        var unchangedFrames = 0
        compose.waitUntil(5000) {
            val frame = instrumentation.uiAutomation.takeScreenshot()
            unchangedFrames = if (previousFrame?.sameAs(frame) == true) unchangedFrames + 1 else 0
            previousFrame?.recycle()
            previousFrame = frame
            unchangedFrames >= 2
        }
        val screenshot = previousFrame!!
        val context = ApplicationProvider.getApplicationContext<Context>()
        File(context.cacheDir, "navigation-drawer-preview.png").outputStream().use {
            screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        screenshot.recycle()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.runOnIdle { assertNull(model.state.value.playingVideoId) }
        pressBack()
        compose.onNodeWithText("视频 30").assertIsFocused()
        compose.runOnIdle { assertEquals(0, exits) }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_MENU)
        compose.onNode(hasText("搜索") and hasClickAction()).performClick()
        awaitState { it.section == BrowserSection.SEARCH }
        compose.onNodeWithText("输入关键词").assertIsDisplayed()
        compose.onNode(hasText("导航菜单") and hasClickAction()).assertIsFocused()
        pressBack()
        awaitState { it.section == BrowserSection.RECOMMENDED }
        pressBack()
        compose.runOnIdle { assertEquals(0, exits) }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_MENU)
        pressBack()
        pressBack()
        compose.runOnIdle { assertEquals("Opening the drawer clears the pending exit confirmation", 0, exits) }
        pressBack()
        compose.runOnIdle { assertEquals(1, exits) }
    }

    @Test fun topicShortcutSubmitsLiteralKeywordAndCanReturnToHotSearches() {
        compose.runOnIdle { model.selectSection(BrowserSection.SEARCH) }
        awaitState { it.section == BrowserSection.SEARCH }
        compose.onNodeWithText("音乐").performClick()
        awaitState { it.searchQuery == "音乐" && it.videos.items.size == 40 }
        assertEquals(listOf("音乐"), searchKeywords.toList())
        compose.waitUntil(5000) { "音乐" in model.state.value.searchHistory }
        compose.onNode(hasText("热门搜索") and hasClickAction()).performClick()
        awaitState { it.searchQuery.isEmpty() }
        compose.onNodeWithText("音乐").assertIsDisplayed()
        assertTrue(model.state.value.videos.items.isEmpty())
        assertEquals(1, searchRequests.get())
    }

    @Test fun keyboardMenuAliasOpensAndClosesDrawerWithoutMovingTheUnderlyingCard() {
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(30)
        compose.onNodeWithText("视频 30").performSemanticsAction(SemanticsActions.RequestFocus)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_H)
        compose.onNode(hasText("推荐") and hasClickAction()).assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_H)
        compose.onNode(hasText("推荐") and hasClickAction()).assertDoesNotExist()
        compose.onNodeWithText("视频 30").assertIsFocused()
        compose.runOnIdle { assertNull(model.state.value.playingVideoId) }
    }

    @Test fun activityRecreationKeepsPausedVideoAndReturnsToTheScrolledSearchCard() {
        compose.runOnIdle { model.search("重建来源") }
        awaitState { it.section == BrowserSection.SEARCH && it.videos.items.size == 40 }
        val sourceId = model.state.value.pageEntryId
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(30)
        compose.onNodeWithText("视频 30").performClick()
        val original = awaitPlayer()
        compose.runOnIdle { original.pause(); original.seekTo(4000) }
        compose.waitUntil(5000) {
            var ready = false
            compose.runOnIdle { ready = original.playbackState == Player.STATE_READY && original.currentPosition in 3950..4050 }
            ready
        }
        val previousActivity = compose.activity
        compose.activityRule.scenario.recreate()
        val restored = awaitPlayer()
        compose.runOnIdle {
            assertNotSame(previousActivity, compose.activity)
            assertNotSame(original, restored)
            assertTrue(original.isReleased)
            assertEquals(sourceId, model.state.value.pageEntryId)
            assertFalse("Recreation must keep the explicit pause", restored.playWhenReady)
            assertTrue("Recreation must keep the video position", restored.currentPosition in 3950..4050)
        }
        pressBack()
        compose.onNodeWithText("视频 30").assertIsDisplayed().assertIsFocused()
        assertEquals("重建来源", model.state.value.searchQuery)
        assertEquals(1, searchRequests.get())
    }

    @Test fun systemSavedStateRecreatesViewModelAndReturnsFromAuthorToPausedSearchVideo() {
        val createdModels = installSavedStateViewModel()
        compose.runOnIdle { model.search("新进程来源") }
        awaitState { it.section == BrowserSection.SEARCH && it.videos.items.size == 40 }
        val sourceId = model.state.value.pageEntryId
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(30)
        compose.onNodeWithText("视频 30").performClick()
        val original = awaitPlayer()
        compose.runOnIdle { original.pause(); original.seekTo(4000) }
        compose.waitUntil(5000) {
            var ready = false
            compose.runOnIdle { ready = original.playbackState == Player.STATE_READY && original.currentPosition in 3950..4050 }
            ready
        }
        compose.runOnIdle { model.openUser(UserProfile("author-30", "sec-30", "作者 30")) }
        awaitState { it.viewedUser?.userId == "author-30" && it.videos.items.isNotEmpty() }
        val oldModel = model
        val authorPageId = model.state.value.pageEntryId
        compose.activityRule.scenario.recreate()
        compose.waitUntil(10000) { createdModels.get() == 2 && model !== oldModel &&
            model.state.value.pageEntryId == authorPageId && !model.state.value.isRestoringPage && model.state.value.videos.items.isNotEmpty() }
        compose.onNodeWithText("返回来源").assertIsDisplayed()
        pressBack()
        awaitState { it.pageEntryId == sourceId && it.playingVideoId == "video-30" && !it.isRestoringPage }
        val restored = awaitPlayer()
        compose.runOnIdle {
            assertTrue(original.isReleased)
            assertFalse(restored.playWhenReady)
            assertTrue("Source playback checkpoint survives a fresh ViewModel", restored.currentPosition in 3950..4050)
        }
        pressBack()
        compose.onNodeWithText("视频 30").assertIsDisplayed().assertIsFocused()
        assertEquals("新进程来源", model.state.value.searchQuery)
        assertEquals("A new process reloads source results using the saved query", 2, searchRequests.get())
    }

    @Test fun freshViewModelRestoresActivePausedVideoAfterFailedReloadAndExplicitRetry() {
        val createdModels = installSavedStateViewModel()
        compose.runOnIdle { model.search("直接恢复") }
        awaitState { it.section == BrowserSection.SEARCH && it.videos.items.size == 40 }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(30)
        compose.onNodeWithText("视频 30").performClick()
        val original = awaitPlayer()
        compose.runOnIdle { original.pause(); original.seekTo(4000) }
        compose.waitUntil(5000) {
            var ready = false
            compose.runOnIdle { ready = original.playbackState == Player.STATE_READY && original.currentPosition in 3950..4050 }
            ready
        }
        val oldModel = model
        val previousDispatcher = server.dispatcher
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.requestUrl!!.encodedPath == "/aweme/v1/web/general/search/single/") MockResponse().setResponseCode(503)
                else previousDispatcher.dispatch(request)
        }
        compose.activityRule.scenario.recreate()
        compose.waitUntil(10000) { createdModels.get() == 2 && model !== oldModel && model.state.value.restorationError != null }
        compose.onNodeWithText("页面恢复").assertIsDisplayed()
        compose.onNodeWithText("返回已加载列表").assertIsDisplayed()
        server.dispatcher = previousDispatcher
        compose.onNodeWithText("重试").performClick()
        awaitState { it.playingVideoId == "video-30" && !it.isRestoringPage }
        val restored = awaitPlayer()
        compose.runOnIdle {
            assertTrue(original.isReleased)
            assertFalse(restored.playWhenReady)
            assertTrue("Pending player state must survive the restore error dialog", restored.currentPosition in 3950..4050)
        }
        pressBack()
        compose.onNodeWithText("视频 30").assertIsDisplayed().assertIsFocused()
        assertEquals(2, searchRequests.get())
    }

    @Test fun changedAccountDoesNotConsumeThePreviousAccountsSavedGridState() {
        var user = UserProfile("own", "own-sec", "我的主页")
        val createdModels = installSavedStateViewModel { user }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(30)
        compose.onNodeWithText("视频 30").performClick()
        awaitPlayer()
        pressBack()
        compose.onNodeWithText("视频 30").assertIsDisplayed().assertIsFocused()
        compose.runOnIdle { user = UserProfile("different", "different-sec", "另一账号") }
        val oldModel = model
        compose.activityRule.scenario.recreate()
        compose.waitUntil(10000) { createdModels.get() == 2 && model !== oldModel &&
            model.state.value.currentUser?.userId == "different" && model.state.value.videos.items.size == 40 }
        compose.onNodeWithText("视频 0").assertIsDisplayed()
        compose.onNodeWithText("视频 30").assertIsNotDisplayed()
        compose.runOnIdle { assertNull(model.state.value.playingVideoId); assertFalse(model.state.value.hasPreviousPage) }
    }

    private fun installSavedStateViewModel(restoredUser: () -> UserProfile = { UserProfile("own", "own-sec", "我的主页") }): AtomicInteger {
        val createdModels = AtomicInteger()
        val api = DouyinApiClient(DouyinRequestFactory(RequestSigner { _, _ -> "synthetic" }, server.url("/")), SignedRequestExecutor(client))
        val sessionStore = object : SessionStore {
            override suspend fun readCookie() = SessionCookie.parse("sessionid=synthetic")
            override suspend fun writeCookie(cookie: SessionCookie) = Unit
            override suspend fun clearCookie() = Unit
        }
        compose.runOnIdle {
            store.clear()
            RestorationTestActivity.discardViewModelsOnDestroy = true
            RestorationTestActivity.content = {
                val restoredModel: BrowserViewModel = viewModel(factory = object : ViewModelProvider.Factory {
                    override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                        createdModels.incrementAndGet()
                        @Suppress("UNCHECKED_CAST")
                        return BrowserViewModel(SessionRepository(sessionStore) { restoredUser() },
                            VideoRepository(api), savedState = extras.createSavedStateHandle()) as T
                    }
                })
                SideEffect { model = restoredModel }
                val state by restoredModel.state.collectAsState()
                MaterialTheme {
                    if (visible && state.currentUser != null) {
                        BrowserContent(
                            restoredModel,
                            state,
                            PlaybackSettings(
                                preloadCount = 1,
                                danmaku = com.github.mytv.dv.domain.danmaku.DanmakuSettings(isEnabled = false),
                                browseMode = BrowseMode.GRID_LIST,
                            ),
                            cache,
                            {},
                            {},
                        )
                        if (state.isDetailVisible) VideoDetailDialog(state.videoDetail, state.isLoadingDetail, state.detailError,
                            restoredModel::showVideoDetail, restoredModel::openUser, restoredModel::closeVideoDetail)
                    }
                }
            }
        }
        compose.waitUntil(5000) { createdModels.get() == 1 && model.state.value.videos.items.size == 40 }
        return createdModels
    }

    private fun awaitState(predicate: (BrowserUiState) -> Boolean) = compose.waitUntil(5000) { predicate(model.state.value) }
    private fun pressBack() {
        compose.waitForIdle()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitForIdle()
    }
    private fun awaitPlayer(): ExoPlayer {
        var result: ExoPlayer? = null
        compose.waitUntil(10000) {
            compose.runOnIdle { result = findPlayerView(compose.activity.window.decorView)?.player as? ExoPlayer }
            var ready = false
            compose.runOnIdle { ready = result?.playbackState == Player.STATE_READY }
            ready
        }
        return result!!
    }
    private fun findPlayerView(view: View): PlayerView? {
        if (view is PlayerView) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) findPlayerView(view.getChildAt(index))?.let { return it }
        return null
    }
    private fun response(fields: String) = MockResponse().setBody("{\"status_code\":0,$fields}")
}
