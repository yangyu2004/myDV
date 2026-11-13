package com.github.mytv.dv

import android.content.Context
import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.mytv.dv.auth.SessionCookie
import com.github.mytv.dv.data.VideoRepository
import com.github.mytv.dv.domain.danmaku.*
import com.github.mytv.dv.domain.model.VideoItem
import com.github.mytv.dv.feature.player.MediaPlaybackScreen
import com.github.mytv.dv.network.*
import com.github.mytv.dv.playback.MediaCache
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.*
import okio.Buffer
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@UnstableApi
@RunWith(AndroidJUnit4::class)
class DanmakuPlaybackAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient
    private lateinit var repository: VideoRepository
    private lateinit var cache: MediaCache
    private lateinit var directory: File
    private lateinit var mediaUrl: String
    private var visible by mutableStateOf(true)
    private var videoId by mutableStateOf("first")
    private var settings by mutableStateOf(DanmakuSettings())
    private val requests = CopyOnWriteArrayList<Pair<String, Long>>()
    private val cancelledVideos = CopyOnWriteArrayList<String>()
    @Volatile private var blockedVideo: String? = null
    @Volatile private var shouldFail = false
    @Volatile private var shouldStallSegment = false
    private val segmentGate = CountDownLatch(1)

    private val owner = object : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }

    @Before fun setUp() {
        compose.mainClock.autoAdvance = false
        val context = ApplicationProvider.getApplicationContext<Context>()
        directory = File(context.cacheDir, "danmaku-media-${System.nanoTime()}")
        cache = MediaCache(context, directory)
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val media = assets.open("danmaku-long-fixture.mp4").use { it.readBytes() }
        val hls = assets.list("streams")!!.associateWith { name -> assets.open("streams/$name").use { it.readBytes() } }
        server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val url = request.requestUrl!!
                    if (url.encodedPath.startsWith("/hls/")) {
                        val name = url.encodedPath.removePrefix("/hls/")
                        if (name == "segment-2.m4s" && shouldStallSegment && !segmentGate.await(20, TimeUnit.SECONDS)) {
                            return MockResponse().setResponseCode(503)
                        }
                        val body = hls[name] ?: return MockResponse().setResponseCode(404)
                        return MockResponse().setHeader("Content-Type", if (name.endsWith("m3u8")) "application/vnd.apple.mpegurl" else "video/mp4")
                            .setBody(Buffer().write(body))
                    }
                    if (url.encodedPath == "/fixture.mp4") {
                        val range = request.getHeader("Range")?.removePrefix("bytes=")?.split('-')
                        val start = range?.firstOrNull()?.toIntOrNull() ?: 0
                        if (start >= media.size) return MockResponse().setResponseCode(416)
                            .setHeader("Content-Range", "bytes */${media.size}")
                        val end = minOf(range?.getOrNull(1)?.toIntOrNull() ?: media.lastIndex, media.lastIndex)
                        return MockResponse().setResponseCode(if (range == null) 200 else 206)
                            .setHeader("Content-Type", "video/mp4")
                            .apply { if (range != null) setHeader("Content-Range", "bytes $start-$end/${media.size}") }
                            .setBody(Buffer().write(media, start, end - start + 1))
                    }
                    if (url.encodedPath == "/aweme/v1/web/aweme/detail/") {
                        val id = url.queryParameter("aweme_id")!!
                        return MockResponse().setBody("""{"status_code":0,"aweme_detail":{"aweme_id":"$id","authentication_token":"synthetic"}}""")
                    }
                    if (url.encodedPath == "/aweme/v1/web/danmaku/get_v2/") {
                        val id = url.queryParameter("item_id")!!
                        val start = url.queryParameter("start_time")!!.toLong()
                        requests += id to start
                        if (blockedVideo == id) return MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
                        if (shouldFail) return MockResponse().setResponseCode(503)
                        return MockResponse().setBody("""{"status_code":0,"danmaku_list":[{"danmaku_id":"$id-$start","text":"SYNC $id $start","offset_time":$start,"status":1}]}""")
                    }
                    return MockResponse().setResponseCode(404)
                }
            }
            start(InetAddress.getByName("127.0.0.1"), 0)
        }
        mediaUrl = server.url("/fixture.mp4").toString()
        client = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS)
            .eventListener(object : EventListener() {
                override fun callFailed(call: Call, ioe: IOException) {
                    if (call.isCanceled()) call.request().url.queryParameter("item_id")?.let(cancelledVideos::add)
                }
            }).build()
        repository = VideoRepository(DouyinApiClient(
            DouyinRequestFactory(RequestSigner { _, _ -> "synthetic" }, server.url("/")), SignedRequestExecutor(client)))
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
    }

    @After fun tearDown() {
        segmentGate.countDown()
        try {
            compose.runOnIdle { visible = false; owner.registry.currentState = Lifecycle.State.DESTROYED }
            compose.mainClock.advanceTimeBy(32)
            compose.waitForIdle()
        } finally {
            client.dispatcher.cancelAll()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
            server.shutdown()
            cache.close()
            directory.deleteRecursively()
        }
    }

    @Test fun realDecoderClockPausesSeeksAndDrivesDanmakuAtDoubleSpeed() {
        val player = showPlayer()
        seekPaused(player, 4000)
        val first = awaitText()
        val stationary = pixels(first)
        advanceFramesForWallTime(500)
        assertArrayEquals("Pausing the decoder must also freeze the overlay", stationary, pixels(surface()))
        seekPaused(player, 9000)
        awaitNoText()
        seekPaused(player, 4000)
        assertArrayEquals("Backward seek restores the same media-time positions", stationary, pixels(awaitText()))
        val initialLeft = whitePixelBounds(first).first
        compose.runOnIdle { player.setPlaybackSpeed(2f); player.play() }
        awaitPlayer(player) { player.currentPosition >= 5500 }
        compose.runOnIdle { player.pause() }
        val moved = awaitText()
        assertTrue("Text must move left with the advancing media clock", whitePixelBounds(moved).first < initialLeft - 50)
        compose.runOnIdle { assertEquals(2f, player.playbackParameters.speed) }
        seekPaused(player, 4000)
        awaitText()
        val screen = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        var yellowPixels = 0
        for (y in 0 until screen.height step 4) for (x in 0 until screen.width step 4) {
            val color = screen.getPixel(x, y)
            if (android.graphics.Color.red(color) > 180 && android.graphics.Color.green(color) > 100 &&
                android.graphics.Color.blue(color) < 80) yellowPixels++
        }
        assertTrue("The compositor screenshot must contain the decoded yellow video square", yellowPixels > 1000)
        val context = ApplicationProvider.getApplicationContext<Context>()
        File(context.cacheDir, "danmaku-real-decoder.png").outputStream().use {
            screen.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test fun maximumTwoWindowDensityKeepsRealPlaybackPauseSeekAndDoubleSpeedDeterministic() {
        val previousDispatcher = server.dispatcher
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                if (url.encodedPath != "/aweme/v1/web/danmaku/get_v2/") return previousDispatcher.dispatch(request)
                val start = url.queryParameter("start_time")!!.toLong()
                val id = url.queryParameter("item_id")!!
                requests += id to start
                val comments = (0 until 2000).joinToString(",") { index ->
                    """{"danmaku_id":"$id-$start-$index","text":"DENSE $start $index","offset_time":${start + index * 30L},"status":1}"""
                }
                return MockResponse().setBody("""{"status_code":0,"danmaku_list":[$comments]}""")
            }
        }
        val player = showPlayer()
        // A seek cancels an unfinished window request. Establish a rendered,
        // successfully cached first window before asserting subsequent reuse.
        seekPaused(player, 2_000)
        awaitText()
        seekPaused(player, 64_000)
        awaitRequest("first", 60_000)
        val paused = pixels(awaitText())
        advanceFramesForWallTime(500)
        assertArrayEquals(paused, pixels(surface()))
        seekPaused(player, 110_000)
        awaitText()
        seekPaused(player, 64_000)
        assertArrayEquals("Four thousand input comments must retain backward-seek determinism", paused, pixels(awaitText()))
        compose.runOnIdle { player.setPlaybackSpeed(2f); player.play() }
        awaitPlayer(player) { player.currentPosition >= 65_500 }
        compose.runOnIdle { player.pause() }
        assertFalse(paused.contentEquals(pixels(awaitText())))
        compose.runOnIdle { assertNull(player.playerError); assertEquals(2f, player.playbackParameters.speed) }
        assertEquals(listOf("first" to 0L, "first" to 60_000L), requests.toList())
    }

    @Test fun actualMinuteSeeksReuseWindowsAndBackgroundSuspendsRequests() {
        val player = showPlayer()
        seekPaused(player, 4000)
        awaitText()
        seekPaused(player, 64_000)
        awaitRequest("first", 60_000L)
        awaitText()
        seekPaused(player, 4000)
        awaitText()
        assertEquals(listOf("first" to 0L, "first" to 60_000L), requests.toList())
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.CREATED; player.seekTo(124_000) }
        awaitPlayer(player) { player.currentPosition in 123_950..124_050 && player.playbackState == Player.STATE_READY }
        advanceFramesForWallTime(300)
        assertFalse(requests.contains("first" to 120_000L))
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        awaitRequest("first", 120_000L)
        awaitText()
        compose.runOnIdle { assertFalse("Manual pause survives backgrounding", player.playWhenReady) }
    }

    @Test fun changingVideoCancelsOldRequestAndDisabledDanmakuDoesNotBlockPlayback() {
        blockedVideo = "first"
        val player = showPlayer()
        awaitRequest("first", 0L)
        compose.runOnIdle { videoId = "second" }
        awaitPlayer(player) { player.currentMediaItem?.mediaId == "second" && player.playbackState == Player.STATE_READY }
        compose.waitUntil(5000) { cancelledVideos.contains("first") }
        seekPaused(player, 4000)
        awaitText()
        assertEquals(1, requests.count { it.first == "second" })
        compose.runOnIdle { settings = settings.copy(isEnabled = false); player.play() }
        awaitNoText()
        awaitPlayer(player) { player.isPlaying && player.currentPosition > 4500 }
        compose.runOnIdle { player.pause(); settings = settings.copy(isEnabled = true) }
        awaitText()
        assertEquals("Re-enabling reuses this video's successful window", 1, requests.count { it.first == "second" })
    }

    @Test fun failingDanmakuRequestCanRetryWithoutRestartingOrResumingVideo() {
        shouldFail = true
        val player = showPlayer()
        seekPaused(player, 4000)
        compose.waitUntil(5000) {
            compose.mainClock.advanceTimeBy(32)
            compose.onAllNodesWithText("弹幕加载失败，点击重试").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("弹幕加载失败，点击重试").assertIsDisplayed()
        shouldFail = false
        compose.onNodeWithText("弹幕加载失败，点击重试").performClick()
        awaitText()
        compose.onNodeWithText("弹幕加载失败，点击重试").assertDoesNotExist()
        compose.runOnIdle {
            assertFalse(player.playWhenReady)
            assertTrue(player.currentPosition in 3950..4050)
        }
        assertEquals(2, requests.count { it.first == "first" })
    }

    @Test fun networkBufferingFreezesDanmakuUntilMediaResumes() {
        shouldStallSegment = true
        mediaUrl = server.url("/hls/video.m3u8").toString()
        val player = showPlayer()
        awaitPlayer(player) { player.playbackState == Player.STATE_BUFFERING && player.currentPosition > 2000 }
        val frozen = pixels(awaitText())
        advanceFramesForWallTime(400)
        assertArrayEquals("A buffering media clock must freeze text despite new UI frames", frozen, pixels(surface()))
        var frozenPosition = 0L
        compose.runOnIdle { frozenPosition = player.currentPosition; assertTrue(player.playWhenReady) }
        segmentGate.countDown()
        awaitPlayer(player) { player.isPlaying && player.currentPosition > frozenPosition + 500 }
        compose.runOnIdle { player.pause() }
        assertFalse("Text resumes when buffered video resumes", frozen.contentEquals(pixels(awaitText())))
    }

    @Test fun explicitRetryFetchesANewVideoTokenAndKeepsPausedPlayback() {
        val previous = server.dispatcher
        val details = java.util.concurrent.atomic.AtomicInteger()
        val tokens = CopyOnWriteArrayList<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                if (url.encodedPath == "/aweme/v1/web/aweme/detail/") {
                    details.incrementAndGet()
                    return MockResponse().setBody("""{"status_code":0,"aweme_detail":{"aweme_id":"first","authentication_token":"refreshed-synthetic"}}""")
                }
                if (url.encodedPath == "/aweme/v1/web/danmaku/get_v2/") {
                    val token = url.queryParameter("authentication_token")!!
                    tokens += token
                    if (token != "refreshed-synthetic") return MockResponse().setResponseCode(403)
                }
                return previous.dispatch(request)
            }
        }
        val player = showPlayer()
        seekPaused(player, 4000)
        compose.waitUntil(5000) {
            compose.mainClock.advanceTimeBy(32)
            compose.onAllNodesWithText("弹幕加载失败，点击重试").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(0, details.get())
        compose.onNodeWithText("弹幕加载失败，点击重试").performClick()
        awaitText()
        assertEquals(1, details.get())
        assertEquals(listOf("synthetic", "refreshed-synthetic"), tokens.toList())
        compose.onNodeWithText("弹幕加载失败，点击重试").assertDoesNotExist()
        compose.runOnIdle {
            assertFalse(player.isReleased)
            assertFalse(player.playWhenReady)
            assertTrue(player.currentPosition in 3950..4050)
        }
    }

    @Test fun failedTokenRefreshNeedsANewExplicitRetryAndDoesNotRepeatOnMinuteChanges() {
        val previous = server.dispatcher
        val details = java.util.concurrent.atomic.AtomicInteger()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                if (url.encodedPath == "/aweme/v1/web/aweme/detail/") {
                    if (details.incrementAndGet() == 1) return MockResponse().setResponseCode(503)
                    return MockResponse().setBody("""{"status_code":0,"aweme_detail":{"aweme_id":"first","authentication_token":"fresh"}}""")
                }
                if (url.encodedPath == "/aweme/v1/web/danmaku/get_v2/" && url.queryParameter("authentication_token") != "fresh") {
                    requests += "first" to url.queryParameter("start_time")!!.toLong()
                    return MockResponse().setResponseCode(403)
                }
                return previous.dispatch(request)
            }
        }
        val player = showPlayer()
        seekPaused(player, 4000)
        fun awaitRetry() {
            compose.waitUntil(5000) {
                compose.mainClock.advanceTimeBy(32)
                compose.onAllNodesWithText("弹幕加载失败，点击重试").fetchSemanticsNodes().isNotEmpty()
            }
        }
        awaitRetry()
        compose.onNodeWithText("弹幕加载失败，点击重试").performClick()
        compose.waitUntil(5000) { compose.mainClock.advanceTimeBy(32); details.get() == 1 }
        awaitRetry()
        val beforeSeek = requests.size
        seekPaused(player, 64_000)
        compose.waitUntil(5000) { compose.mainClock.advanceTimeBy(32); requests.size > beforeSeek }
        awaitRetry()
        assertEquals("A failed explicit refresh must not repeat automatically at a minute boundary", 1, details.get())
        compose.onNodeWithText("弹幕加载失败，点击重试").performClick()
        awaitText()
        assertEquals(2, details.get())
        compose.runOnIdle { assertFalse(player.playWhenReady); assertTrue(player.currentPosition in 63950..64050) }
    }

    private fun showPlayer(): ExoPlayer {
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                if (visible) {
                    val session = remember(videoId) {
                        val id = videoId
                        val cookie = SessionCookie.parse("sessionid=synthetic")
                        DanmakuPlaybackSession(VideoItem(videoId = id, danmakuToken = DanmakuAccessToken("synthetic")),
                            { repository.fetchVideoDetail(cookie, id) }) { start, end, duration, token ->
                            repository.fetchDanmaku(cookie, id, start, end, duration, token)
                        }
                    }
                    MediaPlaybackScreen(videoId, mediaUrl, "真实解码弹幕", cache,
                        danmakuSession = session, danmakuSettings = settings, onClose = { visible = false })
                }
            }
        }
        compose.mainClock.advanceTimeBy(32)
        var result: ExoPlayer? = null
        compose.runOnIdle {
            val view = checkNotNull(findPlayerView(compose.activity.window.decorView))
            // Exclude stock white controls from the white-text pixel measurement.
            view.useController = false
            result = view.player as ExoPlayer
        }
        return result!!.also { player ->
            awaitPlayer(player) {
                player.playbackState == Player.STATE_READY && (player.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > 0
            }
        }
    }

    private fun seekPaused(player: ExoPlayer, position: Long) {
        compose.runOnIdle { player.pause(); player.seekTo(position) }
        awaitPlayer(player) { player.playbackState == Player.STATE_READY && player.currentPosition in position - 50..position + 50 }
    }

    private fun surface(): ImageBitmap {
        compose.mainClock.advanceTimeBy(32)
        return compose.onRoot().captureToImage()
    }

    private fun advanceFramesForWallTime(milliseconds: Long) {
        val deadline = System.nanoTime() + milliseconds * 1_000_000
        compose.waitUntil(milliseconds + 3000) {
            compose.mainClock.advanceTimeBy(32)
            System.nanoTime() >= deadline
        }
    }

    private fun awaitRequest(id: String, start: Long) {
        compose.waitUntil(5000) {
            compose.mainClock.advanceTimeBy(32)
            requests.contains(id to start)
        }
    }

    private fun awaitText(): ImageBitmap {
        var result: ImageBitmap? = null
        var previous: IntArray? = null
        compose.waitUntil(5000) {
            result = surface()
            val current = pixels(result!!)
            val stable = whitePixelBounds(result!!).third > 50 && previous?.contentEquals(current) == true
            previous = current
            stable
        }
        return result!!
    }

    private fun awaitNoText() { compose.waitUntil(5000) { whitePixelBounds(surface()).third == 0 } }

    private fun whitePixelBounds(image: ImageBitmap): Triple<Int, Int, Int> {
        val map = image.toPixelMap()
        var left = map.width
        var right = 0
        var count = 0
        // Comments occupy the first lane; ignore system UI and unrelated bottom controls.
        for (y in 0 until minOf(100, map.height)) for (x in 0 until map.width) {
            val color = map[x, y]
            if (color.red > 0.85f && color.green > 0.85f && color.blue > 0.85f) {
                left = minOf(left, x); right = maxOf(right, x); count++
            }
        }
        return Triple(left, right, count)
    }

    private fun pixels(image: ImageBitmap): IntArray {
        val bitmap = image.asAndroidBitmap()
        return IntArray(bitmap.width * minOf(100, bitmap.height)).also {
            bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, minOf(100, bitmap.height))
            for (index in it.indices) {
                val color = it[index]
                it[index] = if (android.graphics.Color.red(color) > 216 &&
                    android.graphics.Color.green(color) > 216 && android.graphics.Color.blue(color) > 216) 1 else 0
            }
        }
    }

    private fun awaitPlayer(player: ExoPlayer, predicate: () -> Boolean) {
        compose.waitUntil(15_000) {
            compose.mainClock.advanceTimeBy(32)
            var ready = false
            compose.runOnIdle {
                player.playerError?.let { throw AssertionError("Synthetic playback failed", it) }
                ready = predicate()
            }
            ready
        }
    }

    private fun findPlayerView(view: View): PlayerView? {
        if (view is PlayerView) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) findPlayerView(view.getChildAt(index))?.let { return it }
        return null
    }
}
