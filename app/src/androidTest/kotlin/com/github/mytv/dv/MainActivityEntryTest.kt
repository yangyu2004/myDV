package com.github.mytv.dv

import android.content.Context
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.lifecycle.Lifecycle
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.net.URI
import java.net.Socket
import java.net.InetSocketAddress
import java.net.ConnectException
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.github.mytv.dv.feature.settings.PlaybackSettingsStore
import com.github.mytv.dv.feature.settings.PlaybackSettings
import com.github.mytv.dv.domain.danmaku.DanmakuSettings
import com.github.mytv.dv.domain.settings.BrowseMode
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.mytv.dv.app.MainActivity
import com.github.mytv.dv.auth.EncryptedSessionStore
import com.github.mytv.dv.auth.SessionCookie
import com.github.mytv.dv.testing.EntryTestApplication
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/** Launches the manifest's real Activity with production repositories, bootstrap and signer. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class MainActivityEntryTest {
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var application: EntryTestApplication
    private lateinit var storage: EncryptedSessionStore
    private var scenario: ActivityScenario<MainActivity>? = null
    private val paths = CopyOnWriteArrayList<String>()
    private val failedContracts = CopyOnWriteArrayList<String>()
    private val rejectProfile = AtomicBoolean(false)

    @Before fun setUp() = runBlocking<Unit> {
        application = ApplicationProvider.getApplicationContext()
        storage = EncryptedSessionStore(application)
        storage.clearCookie()
        for (name in listOf("playback", "appearance", "search-history", "mydv_guest_session", "mydv_douyin_watched_recommendations")) {
            application.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        }
        PlaybackSettingsStore(application).save(PlaybackSettings(browseMode = BrowseMode.GRID_LIST))
        application.respond = { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            paths.add(path)
            val builder = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Synthetic")
            val body = when {
                request.url.host == "ttwid.bytedance.com" && path == "/ttwid/union/register/" -> {
                    if (request.header("Cookie") != null) failedContracts.add("registration contained cookie")
                    builder.addHeader("Set-Cookie", "ttwid=synthetic-device; Path=/; Secure")
                    "{}"
                }
                request.url.host == "www.douyin.com" && path == "/" -> {
                    if (!request.header("Cookie").orEmpty().contains("ttwid=synthetic-device")) failedContracts.add("missing registered device")
                    builder.addHeader("Set-Cookie", "msToken=synthetic-header; Path=/; Secure")
                    """{"msToken":"stale-page","odin_tt":"synthetic-odin","user_unique_id":"12345678"}"""
                }
                request.url.host == "www.douyin.com" && path.startsWith("/aweme/") -> {
                    if (request.url.queryParameter("a_bogus").isNullOrBlank()) failedContracts.add("unsigned api")
                    if (request.url.queryParameter("webid") != "12345678") failedContracts.add("missing webid")
                    if (request.url.queryParameter("msToken") != "synthetic-header") failedContracts.add("wrong token precedence")
                    when (path) {
                        "/aweme/v1/web/user/profile/self/" -> if (rejectProfile.get()) {
                            builder.code(503); "{}"
                        } else """{"status_code":0,"user":{"uid":"entry-user","sec_uid":"entry-sec","nickname":"入口测试账号"}}"""
                        "/aweme/v1/web/tab/feed/" -> """{"status_code":0,"aweme_list":[{"aweme_id":"entry-video","desc":"入口推荐视频","video":{"play_addr":{"url_list":["https://example.invalid/synthetic.mp4"]}}}],"has_more":false}"""
                        "/aweme/v1/web/aweme/post/" -> """{"status_code":0,"aweme_list":[],"has_more":false}"""
                        else -> { failedContracts.add("unexpected api path"); builder.code(404); "{}" }
                    }
                }
                else -> { failedContracts.add("unexpected host/path"); builder.code(404); "{}" }
            }
            builder.body(body.toResponseBody("application/json".toMediaType())).build()
        }
    }

    @After fun tearDown() = runBlocking<Unit> {
        scenario?.close()
        application.respond = null
        storage.clearCookie()
        assertTrue("Request contract failures: $failedContracts", failedContracts.isEmpty())
    }

    @Test fun manualLoginNavigatesAndLogoutRemovesEncryptedSession() = runBlocking<Unit> {
        launch()
        awaitText("入口推荐视频")
        compose.onNodeWithText("登录抖音账号").assertDoesNotExist()
        assertNull(storage.readCookie())
        assertEquals(0, paths.count { it == "/aweme/v1/web/user/profile/self/" })

        compose.onNodeWithText("导航菜单").performClick()
        compose.onNodeWithText("我的").performClick()
        awaitText("登录后查看个人主页")
        compose.onNodeWithText("登录").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("sessionid=synthetic-entry")
        compose.onNode(hasSetTextAction()).performImeAction()
        awaitStoredCookieValue("msToken", "synthetic-header")
        awaitText("入口推荐视频")
        compose.onNodeWithText("登录抖音账号").assertDoesNotExist()
        assertEquals("synthetic-header", storage.readCookie()!!.getValue("msToken"))
        val persisted = application.getSharedPreferences("session", Context.MODE_PRIVATE).getString("cookie", "")!!
        assertFalse(persisted.contains("synthetic-entry"))
        assertEquals(1, paths.count { it == "/aweme/v1/web/user/profile/self/" })

        scenario!!.close()
        launch()
        awaitText("入口推荐视频")
        assertEquals(2, paths.count { it == "/aweme/v1/web/user/profile/self/" })
        compose.onNodeWithText("导航菜单").performClick()
        compose.onNodeWithText("我的").performClick()
        awaitText("入口测试账号")
        compose.onNodeWithText("喜欢").assertIsDisplayed()
        compose.onNodeWithText("退出登录").performClick()
        awaitText("入口推荐视频")
        assertNull(storage.readCookie())

        scenario!!.recreate()
        awaitText("入口推荐视频")
        compose.onNodeWithText("导航菜单").performClick()
        compose.onNodeWithText("我的").performClick()
        awaitText("登录后查看个人主页")
        compose.onNodeWithText("喜欢").assertDoesNotExist()
    }

    @Test fun failedSavedLoginRetainsStorageAndExplicitRetryUsesProductionBootstrap() = runBlocking<Unit> {
        storage.writeCookie(SessionCookie.parse("sessionid=synthetic-saved"))
        rejectProfile.set(true)
        launch()
        awaitText("入口推荐视频")
        assertEquals("synthetic-saved", storage.readCookie()!!.getValue("sessionid"))
        assertNull(storage.readCookie()!!.getValue("msToken"))
        rejectProfile.set(false)
        compose.onNodeWithText("导航菜单").performClick()
        awaitText("重试已保存的登录")
        compose.onNodeWithText("重试已保存的登录").performClick()
        awaitText("入口推荐视频")
        awaitStoredCookieValue("msToken", "synthetic-header")
        assertEquals(2, paths.count { it == "/aweme/v1/web/user/profile/self/" })
        scenario!!.recreate()
        awaitText("入口推荐视频")
        // Configuration recreation retains the ViewModel and must not reauthenticate.
        assertEquals(2, paths.count { it == "/aweme/v1/web/user/profile/self/" })
    }

    @Test fun canceledLoginAndActivityRecreationDoNotRetainUnsubmittedCredentials() {
        launch()
        awaitText("入口推荐视频")
        compose.onNodeWithText("导航菜单").performClick()
        compose.onNodeWithText("登录抖音账号").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("sessionid=synthetic-unsubmitted")
        // A visible system IME consumes the first Back; the next Back dismisses the dialog.
        pressBack()
        if (compose.onAllNodesWithText("登录抖音账号").fetchSemanticsNodes().isNotEmpty()) pressBack()
        compose.onNodeWithText("登录抖音账号").assertDoesNotExist()
        compose.onNodeWithText("导航菜单").performClick()
        compose.onNodeWithText("登录抖音账号").performClick()
        compose.onNode(hasSetTextAction()).assert(SemanticsMatcher.expectValue(
            androidx.compose.ui.semantics.SemanticsProperties.EditableText, androidx.compose.ui.text.AnnotatedString("")))
        compose.onNode(hasSetTextAction()).performTextInput("sessionid=synthetic-unsubmitted")
        scenario!!.recreate()
        awaitText("入口推荐视频")
        compose.onNodeWithText("导航菜单").performClick()
        compose.onNodeWithText("登录抖音账号").performClick()
        compose.onNode(hasSetTextAction()).assert(SemanticsMatcher.expectValue(
            androidx.compose.ui.semantics.SemanticsProperties.EditableText, androidx.compose.ui.text.AnnotatedString("")))
        assertEquals(0, paths.count { it == "/aweme/v1/web/user/profile/self/" })
    }

    @Test fun exhaustedRecommendationsRefreshRetryReplacesVisibleCards() = verifyRefreshRetry(isFollowing = false)

    @Test fun exhaustedFollowingRefreshRetryReplacesVisibleUsers() = verifyRefreshRetry(isFollowing = true)

    private fun verifyRefreshRetry(isFollowing: Boolean) = runBlocking<Unit> {
        val ordinaryResponse = application.respond!!
        val targetPath = if (isFollowing) "/aweme/v1/web/user/following/list/" else "/aweme/v1/web/tab/feed/"
        val cursors = CopyOnWriteArrayList<String>()
        application.respond = { chain ->
            val request = chain.request()
            if (request.url.encodedPath != targetPath) ordinaryResponse(chain)
            else {
                cursors.add(request.url.queryParameter(if (isFollowing) "offset" else "refresh_index").orEmpty())
                val attempt = cursors.size
                val title = if (attempt == 1) "刷新前内容" else "刷新后内容"
                val body = if (isFollowing) {
                    """{"status_code":0,"followings":[{"uid":"retry-$attempt","sec_uid":"retry-sec-$attempt","nickname":"$title"}],"has_more":false}"""
                } else {
                    """{"status_code":0,"aweme_list":[{"aweme_id":"retry-$attempt","desc":"$title","video":{"play_addr":{"url_list":["https://example.invalid/retry.mp4"]}}}],"has_more":false}"""
                }
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(if (attempt == 2) 503 else 200).message("Synthetic")
                    .body(body.toResponseBody("application/json".toMediaType())).build()
            }
        }
        storage.writeCookie(SessionCookie.parse("sessionid=synthetic-retry"))
        launch()
        if (isFollowing) {
            awaitText("入口推荐视频")
            compose.onNodeWithText("导航菜单").performClick()
            compose.onNodeWithText("我的").performClick()
            awaitText("入口测试账号")
            compose.onNodeWithText("关注").performClick()
        }
        awaitText("刷新前内容")
        compose.onNodeWithText("刷新").performClick()
        awaitText("服务暂时无法提供数据，可重试")
        compose.onNodeWithText("刷新前内容").assertIsDisplayed()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(1)
        val retryButton = compose.onNodeWithText("重试加载").performScrollTo()
        retryButton.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus)
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        awaitText("刷新后内容")
        compose.onNodeWithText("刷新前内容").assertDoesNotExist()
        compose.onNodeWithText("重试加载").assertDoesNotExist()
        assertEquals(if (isFollowing) listOf("0", "0", "0") else listOf("1", "1", "1"), cursors)
    }

    @Test fun formalEntryPlaybackSettingsAuthorReturnAndRecreationPreservePausedMedia() = runBlocking<Unit> {
        val media = InstrumentationRegistry.getInstrumentation().context.assets.open("playback-fixture.mp4").use { it.readBytes() }
        val mediaRequests = AtomicInteger()
        val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    mediaRequests.incrementAndGet()
                    return MockResponse().setHeader("Content-Type", "video/mp4").setBody(Buffer().write(media))
                }
            }
            start(InetAddress.getByName("127.0.0.1"), 0)
        }
        try {
            PlaybackSettingsStore(application).save(
                PlaybackSettings(
                    danmaku = DanmakuSettings(isEnabled = false),
                    browseMode = BrowseMode.GRID_LIST,
                ),
            )
            val ordinaryResponse = application.respond!!
            val historyWrites = AtomicInteger()
            val mediaUrl = server.url("/formal-entry.mp4")
            val author = """{"uid":"entry-author","sec_uid":"entry-author-sec","nickname":"入口作者"}"""
            val video = """{"aweme_id":"entry-playable","desc":"正式入口播放视频","author":$author,"video":{"play_addr":{"url_list":["$mediaUrl"]}}}"""
            application.respond = { chain ->
                val request = chain.request()
                val fields = when (request.url.encodedPath) {
                    "/aweme/v1/web/tab/feed/" -> "\"aweme_list\":[$video],\"has_more\":false"
                    "/aweme/v1/web/history/write/" -> { historyWrites.incrementAndGet(); "\"saved\":true" }
                    "/aweme/v1/web/aweme/detail/" -> "\"aweme_detail\":$video"
                    "/aweme/v1/web/user/profile/other/" -> "\"user\":$author"
                    "/aweme/v1/web/aweme/post/" -> "\"aweme_list\":[],\"has_more\":false"
                    else -> null
                }
                if (fields == null) ordinaryResponse(chain)
                else Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Synthetic")
                    .body("{\"status_code\":0,$fields}".toResponseBody("application/json".toMediaType())).build()
            }
            launch()
            awaitText("正式入口播放视频")
            compose.onNodeWithText("导航菜单").performClick()
            compose.onNodeWithText("登录抖音账号").performClick()
            compose.onNode(hasSetTextAction()).performTextInput("sessionid=synthetic-playback")
            compose.onNode(hasSetTextAction()).performImeAction()
            awaitStoredCookieValue("sessionid", "synthetic-playback")
            awaitText("正式入口播放视频")
            compose.onNodeWithText("正式入口播放视频").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus)
            sendKey(KeyEvent.KEYCODE_DPAD_CENTER)
            val original = awaitDecodedPlayer()
            sendKey(KeyEvent.KEYCODE_DPAD_CENTER)
            awaitPlayerCondition(original) { !it.playWhenReady }
            sendKey(KeyEvent.KEYCODE_DPAD_RIGHT)
            awaitPlayerCondition(original) { !it.playWhenReady && it.currentPosition in 5_000..7_000 }
            var pausedPosition = 0L
            compose.runOnIdle { pausedPosition = original.currentPosition }
            sendKey(KeyEvent.KEYCODE_MENU)
            compose.onNodeWithText("播放设置").performClick()
            compose.onNodeWithText("1.5×").performScrollTo().performClick()
            compose.onNodeWithText("保存").performClick()
            awaitPlayerCondition(original) { it.playbackParameters.speed == 1.5f && !it.playWhenReady }
            assertEquals(1.5f, PlaybackSettingsStore(application).read().playbackSpeed)
            sendKey(KeyEvent.KEYCODE_MENU)
            awaitText("查看 入口作者 的作品")
            compose.onNodeWithText("查看 入口作者 的作品").performClick()
            awaitText("入口作者")
            pressBack()
            val returned = awaitDecodedPlayer()
            compose.runOnIdle {
                assertTrue(original.isReleased)
                assertNotSame(original, returned)
                assertFalse(returned.playWhenReady)
                assertEquals(pausedPosition, returned.currentPosition)
            }
            scenario!!.recreate()
            val recreated = awaitDecodedPlayer()
            compose.runOnIdle {
                assertTrue(returned.isReleased)
                assertFalse(recreated.playWhenReady)
                assertEquals(pausedPosition, recreated.currentPosition)
                assertEquals(1.5f, recreated.playbackParameters.speed)
            }
            pressBack()
            compose.onNodeWithText("正式入口播放视频").assertIsDisplayed().assertIsFocused()
            assertEquals(1, historyWrites.get())
            assertTrue(mediaRequests.get() > 0)
        } finally {
            scenario?.close()
            scenario = null
            server.shutdown()
        }
    }

    @Test fun scannedPairingSubmitsThroughRealServerAndCompletesFormalLogin() = runBlocking<Unit> {
        launch()
        awaitText("入口推荐视频")
        val address = openPairingAndDecodeQr()
        val page = pairingRequest(address)
        assertTrue(page.startsWith("HTTP/1.1 200"))
        assertTrue(page.contains("输入登录 Cookie"))
        assertFalse("Initial HTTP page must not contain the QR credential", page.contains(address.fragment))
        val response = pairingRequest(address, "synthetic-paired")
        assertPairingAccepted(response)
        awaitStoredCookieValue("sessionid", "synthetic-paired")
        awaitText("入口推荐视频")
        compose.onNodeWithContentDescription("登录配对二维码").assertDoesNotExist()
        assertEquals(1, paths.count { it == "/aweme/v1/web/user/profile/self/" })
        awaitPairingPortClosed(address)
    }

    @Test fun pairingClosesOnDismissAndBackgroundAndDoesNotReopenOnResume() {
        launch()
        awaitText("入口推荐视频")
        val dismissed = openPairingAndDecodeQr()
        assertTrue(pairingRequest(dismissed).startsWith("HTTP/1.1 200"))
        compose.onNodeWithText("关闭").performClick()
        awaitPairingPortClosed(dismissed)
        val backgrounded = openPairingAndDecodeQr()
        assertTrue("Each attempt must have a fresh QR credential", dismissed.fragment != backgrounded.fragment)
        scenario!!.moveToState(Lifecycle.State.CREATED)
        awaitPairingPortClosed(backgrounded)
        scenario!!.moveToState(Lifecycle.State.RESUMED)
        awaitText("手机扫码登录")
        compose.onNodeWithContentDescription("登录配对二维码").assertDoesNotExist()
        assertEquals("Canceled pairing must not start account profile requests", 0, paths.count { it == "/aweme/v1/web/user/profile/self/" })
    }

    @Test fun acceptedPairingWithFailedVerificationCanStartANewSession() = runBlocking<Unit> {
        rejectProfile.set(true)
        launch()
        awaitText("入口推荐视频")
        val first = openPairingAndDecodeQr()
        assertPairingAccepted(pairingRequest(first, "synthetic-pair-retry"))
        compose.waitUntil(10_000) { paths.count { it == "/aweme/v1/web/user/profile/self/" } == 1 }
        assertNull(storage.readCookie())
        awaitPairingPortClosed(first)
        rejectProfile.set(false)
        val second = openPairingAndDecodeQr()
        assertTrue("Failed verification must not reuse a consumed pairing token", first.fragment != second.fragment)
        assertPairingAccepted(pairingRequest(second, "synthetic-pair-retry"))
        awaitStoredCookieValue("sessionid", "synthetic-pair-retry")
        awaitText("入口推荐视频")
        awaitPairingPortClosed(second)
    }

    private fun openPairingAndDecodeQr(): URI {
        if (compose.onAllNodesWithText("手机扫码登录").fetchSemanticsNodes().isEmpty()) {
            compose.onNodeWithText("导航菜单").performClick()
            compose.onNodeWithText("我的").performClick()
            awaitText("手机扫码登录")
        }
        compose.onNodeWithText("手机扫码登录").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithContentDescription("登录配对二维码").fetchSemanticsNodes().isNotEmpty()
        }
        val bitmap = compose.onNodeWithContentDescription("登录配对二维码").captureToImage().asAndroidBitmap()
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val decoded = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(bitmap.width, bitmap.height, pixels)))).text
        // Never print the decoded URL; it contains a short-lived credential.
        return URI(decoded).also {
            assertEquals("http", it.scheme)
            assertTrue(InetAddress.getByName(it.host).isSiteLocalAddress)
            assertTrue(it.fragment.matches(Regex("[0-9a-f]{64}")))
        }
    }

    /** Models a phone HTTP client. Direct sockets avoid the TV app's outbound cleartext policy. */
    private fun pairingRequest(address: URI, syntheticSession: String? = null): String {
        val body = syntheticSession?.let { "{\"token\":\"${address.fragment}\",\"cookie\":\"sessionid=$it\"}" }?.toByteArray()
        return Socket().use { socket ->
            socket.connect(InetSocketAddress(address.host, address.port), 2_000)
            socket.soTimeout = 5_000
            val header = buildString {
                append(if (body == null) "GET / HTTP/1.1\r\n" else "POST /api/submit HTTP/1.1\r\n")
                append("Host: ${address.host}:${address.port}\r\nConnection: close\r\n")
                if (body != null) append("Origin: http://${address.host}:${address.port}\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\n")
                append("\r\n")
            }
            socket.getOutputStream().apply { write(header.toByteArray()); if (body != null) write(body); flush() }
            socket.getInputStream().bufferedReader().readText().also { response ->
                if (body != null && response.startsWith("HTTP/1.1 200")) confirmPairingReceipt(address)
            }
        }
    }

    private fun confirmPairingReceipt(address: URI) {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(address.host, address.port), 2_000)
            socket.soTimeout = 5_000
            socket.getOutputStream().apply {
                write(("POST /api/acknowledge HTTP/1.1\r\nHost: ${address.host}:${address.port}\r\nOrigin: http://${address.host}:${address.port}\r\nX-Pairing-Token: ${address.fragment}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").toByteArray())
                flush()
            }
            // The server may close the receipt response; the original success body is already read.
            runCatching { socket.getInputStream().readBytes() }
        }
    }

    private fun assertPairingAccepted(response: String) {
        val status = Regex("^HTTP/[0-9.]+ ([0-9]{3})").find(response)?.groupValues?.get(1) ?: "missing"
        assertTrue("Pairing response status=$status bytes=${response.length}", response.startsWith("HTTP/1.1 200"))
        assertTrue("Pairing acknowledgement body must be complete", response.contains("\"success\":true"))
    }

    private fun awaitPairingPortClosed(address: URI) {
        compose.waitUntil(5_000) {
            try {
                Socket().use { it.connect(InetSocketAddress(address.host, address.port), 250) }
                false
            } catch (_: ConnectException) { true }
        }
    }

    private fun awaitStoredCookieValue(key: String, expected: String) {
        compose.waitUntil(10_000) {
            runBlocking { storage.readCookie()?.getValue(key) } == expected
        }
    }

    private fun awaitDecodedPlayer(): ExoPlayer {
        var result: ExoPlayer? = null
        compose.waitUntil(10_000) {
            var ready = false
            scenario!!.onActivity { activity ->
                result = findPlayerView(activity.window.decorView)?.player as? ExoPlayer
                ready = result?.playbackState == Player.STATE_READY && (result?.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > 0
            }
            ready
        }
        return result!!
    }

    private fun findPlayerView(view: View): PlayerView? {
        if (view is PlayerView) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) findPlayerView(view.getChildAt(index))?.let { return it }
        return null
    }

    private fun awaitPlayerCondition(player: ExoPlayer, condition: (ExoPlayer) -> Boolean) {
        compose.waitUntil(5_000) {
            var matches = false
            compose.runOnIdle { matches = condition(player) }
            matches
        }
    }

    private fun sendKey(code: Int) {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(code)
        compose.waitForIdle()
    }

    private fun launch() { scenario = ActivityScenario.launch(MainActivity::class.java) }
    private fun awaitText(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(text).assertIsDisplayed()
    }
    private fun pressBack() {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitForIdle()
    }
}
