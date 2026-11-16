package com.github.mytv.dv

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.mytv.dv.domain.model.PlayAddress
import com.github.mytv.dv.domain.model.VideoItem
import com.github.mytv.dv.domain.model.VideoMedia
import com.github.mytv.dv.feature.player.MediaPlaybackScreen
import com.github.mytv.dv.feature.player.PlaybackPlaylistPlanner
import com.github.mytv.dv.feature.player.VideoPlayerScreen
import com.github.mytv.dv.feature.settings.PlaybackSettings
import com.github.mytv.dv.playback.MediaCache
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.net.InetAddress

@UnstableApi
@RunWith(AndroidJUnit4::class)
class MediaPlaybackAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var server: MockWebServer
    private lateinit var cache: MediaCache
    private lateinit var directory: File
    private lateinit var fixtureUrl: String
    private var visible by mutableStateOf(true)

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        directory = File(context.cacheDir, "media-test-${System.nanoTime()}")
        cache = MediaCache(context, directory)
        val fixture = InstrumentationRegistry.getInstrumentation().context.assets.open("playback-fixture.mp4").use { it.readBytes() }
        server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val range = request.getHeader("Range")?.removePrefix("bytes=")?.split('-')
                    val start = range?.firstOrNull()?.toIntOrNull() ?: 0
                    if (start >= fixture.size) return MockResponse().setResponseCode(416).setHeader("Content-Range", "bytes */${fixture.size}")
                    val end = minOf(range?.getOrNull(1)?.toIntOrNull() ?: fixture.lastIndex, fixture.lastIndex)
                    return MockResponse().setResponseCode(if (range == null) 200 else 206)
                        .setHeader("Content-Type", "video/mp4").setHeader("Accept-Ranges", "bytes")
                        .apply { if (range != null) setHeader("Content-Range", "bytes $start-$end/${fixture.size}") }
                        .setBody(Buffer().write(fixture, start, end - start + 1))
                }
            }
            start(InetAddress.getByName("127.0.0.1"), 0)
        }
        fixtureUrl = server.url("/fixture.mp4").toString()
    }

    @After fun tearDown() {
        try {
            compose.runOnIdle { visible = false }
            compose.waitForIdle()
        } finally {
            server.shutdown()
            cache.close()
            directory.deleteRecursively()
        }
    }

    @Test fun realMediaRendersPausesSeeksAndResumesOnlyWhenPreviouslyPlaying() {
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                if (visible) MediaPlaybackScreen("fixture", fixtureUrl, "合成媒体", cache, onClose = { visible = false })
            }
        }
        val player = player()
        awaitPlayer { player.playbackState == Player.STATE_READY && (player.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > 0 }
        assertTrue(server.requestCount > 0)
        compose.runOnIdle { player.pause(); player.seekTo(4000) }
        awaitPlayer { player.playbackState == Player.STATE_READY && player.currentPosition in 3900..4100 }
        compose.runOnIdle { assertFalse(player.isPlaying); owner.registry.currentState = Lifecycle.State.CREATED }
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        compose.runOnIdle { assertFalse("User pause must survive backgrounding", player.playWhenReady) }
        compose.runOnIdle { player.play(); player.setPlaybackSpeed(1.5f) }
        awaitPlayer { player.isPlaying }
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.CREATED; assertFalse(player.playWhenReady) }
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        awaitPlayer { player.isPlaying && player.currentPosition > 4100 }
        compose.runOnIdle { assertEquals(1.5f, player.playbackParameters.speed); visible = false }
        compose.waitForIdle()
        compose.runOnIdle { assertTrue("Leaving the screen must release the decoder", player.isReleased) }
    }

    @Test fun replayUsesCachedMediaAfterServerStops() {
        var identity by mutableStateOf(0)
        compose.setContent {
            if (visible) key(identity) {
                MediaPlaybackScreen("fixture", fixtureUrl, "合成媒体", cache, onClose = { visible = false })
            }
        }
        val first = player()
        awaitPlayer { first.playbackState == Player.STATE_READY && first.totalBufferedDuration >= 10_000 }
        compose.runOnIdle { first.pause() }
        val originalRequests = server.requestCount
        server.shutdown()
        compose.runOnIdle { identity++ }
        val second = player()
        assertNotSame(first, second)
        awaitPlayer { second.playbackState == Player.STATE_READY && (second.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > 0 }
        assertEquals(originalRequests, server.requestCount)
        compose.runOnIdle { assertNull(second.playerError) }
    }

    @Test fun changingQualityKeepsThePausedPosition() {
        var sourceUrl by mutableStateOf(fixtureUrl)
        val alternateUrl = server.url("/quality.mp4").toString()
        compose.setContent {
            if (visible) MediaPlaybackScreen("fixture", sourceUrl, "合成媒体", cache, onClose = { visible = false })
        }
        val player = player()
        awaitPlayer { player.playbackState == Player.STATE_READY }
        compose.runOnIdle { player.pause(); player.seekTo(4000) }
        awaitPlayer { player.playbackState == Player.STATE_READY && player.currentPosition in 3900..4100 }
        compose.runOnIdle { sourceUrl = alternateUrl }
        awaitPlayer { player.currentMediaItem?.localConfiguration?.uri.toString() == alternateUrl && player.playbackState == Player.STATE_READY }
        compose.runOnIdle {
            assertFalse("Changing quality must preserve a user pause", player.playWhenReady)
            assertTrue(player.currentPosition in 3900..4100)
        }
    }

    @Test fun remoteMenuCapturesDirectionsAndReturnsControlToPlayer() {
        var advances = 0
        compose.setContent {
            if (visible) MediaPlaybackScreen("fixture", fixtureUrl, "合成媒体", cache,
                onClose = { visible = false }, onAdjacent = { advances += it })
        }
        val player = player()
        awaitPlayer { player.playbackState == Player.STATE_READY }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.runOnIdle { assertEquals("Direction input must work before opening the menu", 1, advances); advances = 0 }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_MENU)
        compose.onNodeWithText("播放菜单").assertIsDisplayed()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.runOnIdle { assertEquals(0, advances) }
        compose.onNodeWithText("继续播放").performClick()
        compose.onNodeWithText("播放菜单").assertDoesNotExist()
        compose.waitUntil(5000) {
            var hasPlayerFocus = false
            compose.runOnIdle {
                val view = findPlayerView(compose.activity.window.decorView)
                hasPlayerFocus = view?.hasWindowFocus() == true && view.hasFocus()
            }
            hasPlayerFocus
        }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.runOnIdle { assertEquals(1, advances) }
    }

    @Test fun touchModeAndExternalOverlayDismissalRestoreRemoteMenuFocus() {
        var externalOverlay by mutableStateOf(false)
        compose.setContent {
            if (visible) {
                MediaPlaybackScreen(
                    mediaId = "fixture",
                    url = fixtureUrl,
                    title = "焦点回归验证",
                    cache = cache,
                    onClose = { visible = false },
                    onDetails = { externalOverlay = true },
                    isExternalOverlayOpen = externalOverlay,
                )
            }
        }
        val player = player()
        awaitPlayer { player.playbackState == Player.STATE_READY }
        compose.waitUntil(5000) {
            var focused = false
            compose.runOnIdle {
                val view = findPlayerView(compose.activity.window.decorView)
                focused = view?.isFocusableInTouchMode == true && view.hasFocus()
            }
            focused
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_MENU)
        compose.onNodeWithText("播放菜单").assertIsDisplayed()
        compose.onNodeWithText("视频详情").performClick()
        compose.runOnIdle { assertTrue(externalOverlay) }
        compose.runOnIdle { externalOverlay = false }
        compose.waitUntil(5000) {
            var focused = false
            compose.runOnIdle {
                val view = findPlayerView(compose.activity.window.decorView)
                focused = view?.hasWindowFocus() == true && view.hasFocus()
            }
            focused
        }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_MENU)
        compose.onNodeWithText("播放菜单").assertIsDisplayed()
        closeMenuAndAwaitFocus()
    }

    @Test fun remoteCenterTogglesPlaybackAndDirectionsSeekInFiveSecondSteps() {
        compose.setContent {
            if (visible) MediaPlaybackScreen("fixture", fixtureUrl, "合成媒体", cache, onClose = { visible = false })
        }
        val player = player()
        awaitPlayer { player.playbackState == Player.STATE_READY && player.isPlaying }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertFalse(player.playWhenReady); player.seekTo(2000) }
        awaitPlayer { player.playbackState == Player.STATE_READY && player.currentPosition in 1950..2050 }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
        awaitPlayer { player.currentPosition in 6950..7050 }
        compose.runOnIdle { assertFalse(player.playWhenReady) }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
        awaitPlayer { player.currentPosition == 0L }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER)
        awaitPlayer { player.isPlaying }
    }

    @Test fun channelAndNumpadAliasesControlPlaybackWithoutActivatingUnboundLetters() {
        var adjacent = 0
        compose.setContent {
            if (visible) MediaPlaybackScreen("fixture", fixtureUrl, "合成媒体", cache,
                onClose = { visible = false }, onAdjacent = { adjacent += it })
        }
        val player = player()
        awaitPlayer { player.playbackState == Player.STATE_READY && player.isPlaying }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_NUMPAD_ENTER)
        compose.runOnIdle { assertFalse(player.playWhenReady) }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_CHANNEL_DOWN)
        compose.runOnIdle { assertEquals(1, adjacent) }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_CHANNEL_UP)
        compose.runOnIdle { assertEquals(0, adjacent) }
        for (key in listOf(KeyEvent.KEYCODE_W, KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_S, KeyEvent.KEYCODE_D)) {
            instrumentation.sendKeyDownUpSync(key)
        }
        compose.runOnIdle { assertEquals(0, adjacent); assertFalse(player.playWhenReady) }
    }

    @Test fun longConfirmAndMenuAliasesOpenOnceAndCancelledOrOrphanReleasesDoNothing() {
        compose.setContent {
            if (visible) MediaPlaybackScreen("fixture", fixtureUrl, "合成媒体", cache, onClose = { visible = false })
        }
        val player = player()
        awaitPlayer { player.playbackState == Player.STATE_READY }
        compose.runOnIdle { player.pause() }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val downTime = android.os.SystemClock.uptimeMillis()
        instrumentation.sendKeySync(KeyEvent(downTime, downTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 0))
        instrumentation.sendKeySync(KeyEvent(downTime, downTime + 500, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 1))
        instrumentation.sendKeySync(KeyEvent(downTime, downTime + 700, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 2))
        instrumentation.sendKeySync(KeyEvent(downTime, downTime + 750, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER, 0))
        compose.onNodeWithText("播放菜单").assertIsDisplayed()
        compose.runOnIdle { assertFalse("Long confirm must not also toggle pause", player.playWhenReady) }
        closeMenuAndAwaitFocus()
        for (key in listOf(KeyEvent.KEYCODE_SETTINGS, KeyEvent.KEYCODE_HELP, KeyEvent.KEYCODE_H, KeyEvent.KEYCODE_L)) {
            // Dispatch at the native app boundary: TV firmware may reserve SETTINGS/HELP before the app receives them.
            compose.runOnIdle {
                val view = findPlayerView(compose.activity.window.decorView)!!
                view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
                view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
            }
            compose.onNodeWithText("播放菜单").assertIsDisplayed()
            closeMenuAndAwaitFocus()
        }
        compose.runOnIdle {
            val view = findPlayerView(compose.activity.window.decorView)!!
            view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
            view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            view.dispatchKeyEvent(KeyEvent.changeFlags(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER), KeyEvent.FLAG_CANCELED))
            view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_H))
            view.onWindowFocusChanged(false)
            view.onWindowFocusChanged(true)
            view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_H))
            assertFalse(player.playWhenReady)
        }
        compose.onNodeWithText("播放菜单").assertDoesNotExist()
    }

    @Test fun directionShortPressCommitsOnlyOnReleaseAndRapidTapsStillAccumulate() {
        val adjacent = mutableListOf<Int>()
        compose.setContent {
            if (visible) MediaPlaybackScreen("fixture", fixtureUrl, "方向键短按", cache,
                onClose = { visible = false }, onAdjacent = { adjacent += it })
        }
        val player = player()
        awaitPlayer { player.playbackState == Player.STATE_READY }
        compose.runOnIdle { player.pause(); player.seekTo(1000) }
        awaitPlayer { player.playbackState == Player.STATE_READY && player.currentPosition in 950..1050 }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        for ((key, offset) in listOf(KeyEvent.KEYCODE_DPAD_UP to -1, KeyEvent.KEYCODE_DPAD_DOWN to 1,
            KeyEvent.KEYCODE_CHANNEL_UP to -1, KeyEvent.KEYCODE_CHANNEL_DOWN to 1)) {
            instrumentation.sendKeySync(KeyEvent(KeyEvent.ACTION_DOWN, key))
            compose.runOnIdle { assertTrue("A held direction must not switch before release", adjacent.isEmpty()) }
            instrumentation.sendKeySync(KeyEvent(KeyEvent.ACTION_UP, key))
            compose.runOnIdle { assertEquals(listOf(offset), adjacent); adjacent.clear() }
        }
        instrumentation.sendKeySync(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
        waitPastSeekDebounce()
        compose.runOnIdle { assertTrue(player.currentPosition in 950..1050) }
        instrumentation.sendKeySync(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT))
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
        awaitPlayer { player.currentPosition in 10950..11050 }
        compose.runOnIdle { assertFalse(player.playWhenReady) }
    }

    @Test fun longHorizontalHoldScrubsContinuouslyAndCommitsOnRelease() {
        compose.setContent {
            if (visible) MediaPlaybackScreen("fixture", fixtureUrl, "长按连续拖拽", cache, onClose = { visible = false })
        }
        val player = player()
        awaitPlayer { player.playbackState == Player.STATE_READY }
        compose.runOnIdle { player.pause(); player.seekTo(4000) }
        awaitPlayer { player.playbackState == Player.STATE_READY && player.currentPosition in 3950..4050 }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val downTime = android.os.SystemClock.uptimeMillis()
        instrumentation.sendKeySync(KeyEvent(downTime, downTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, 0))
        instrumentation.sendKeySync(KeyEvent(downTime, downTime + 450, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, 1))
        instrumentation.sendKeySync(KeyEvent(downTime, downTime + 950, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, 2))
        compose.runOnIdle { assertTrue("Scrub must wait until release to commit", player.currentPosition in 3950..4050) }
        instrumentation.sendKeySync(KeyEvent(downTime, downTime + 1150, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT, 0))
        awaitPlayer { player.currentPosition >= 5500 }

        val backStart = android.os.SystemClock.uptimeMillis()
        instrumentation.sendKeySync(KeyEvent(backStart, backStart, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, 0))
        instrumentation.sendKeySync(KeyEvent(backStart, backStart + 450, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, 1))
        instrumentation.sendKeySync(KeyEvent(backStart, backStart + 1650, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, 2))
        instrumentation.sendKeySync(KeyEvent(backStart, backStart + 2000, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_LEFT, 0))
        awaitPlayer { player.currentPosition < 4500 }
    }

    @Test fun longVerticalDirectionsAndCancelledReleasesDoNotSeekOrSwitchVideos() {
        val adjacent = mutableListOf<Int>()
        compose.setContent {
            if (visible) MediaPlaybackScreen("fixture", fixtureUrl, "长按方向键", cache,
                onClose = { visible = false }, onAdjacent = { adjacent += it })
        }
        val player = player()
        awaitPlayer { player.playbackState == Player.STATE_READY }
        compose.runOnIdle { player.pause(); player.seekTo(4000) }
        awaitPlayer { player.playbackState == Player.STATE_READY && player.currentPosition in 3950..4050 }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val verticalKeys = listOf(
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_CHANNEL_UP,
            KeyEvent.KEYCODE_CHANNEL_DOWN,
        )
        for (key in verticalKeys) {
            val time = android.os.SystemClock.uptimeMillis()
            instrumentation.sendKeySync(KeyEvent(time, time, KeyEvent.ACTION_DOWN, key, 0))
            instrumentation.sendKeySync(KeyEvent(time, time + 500, KeyEvent.ACTION_DOWN, key, 1))
            instrumentation.sendKeySync(KeyEvent(time, time + 700, KeyEvent.ACTION_DOWN, key, 2))
            instrumentation.sendKeySync(KeyEvent(time, time + 750, KeyEvent.ACTION_UP, key, 0))
            waitPastSeekDebounce()
            compose.runOnIdle { assertTrue(adjacent.isEmpty()); assertTrue(player.currentPosition in 3950..4050) }
        }
        val allKeys = listOf(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT) + verticalKeys
        compose.runOnIdle {
            val view = findPlayerView(compose.activity.window.decorView)!!
            for (key in allKeys) {
                val time = android.os.SystemClock.uptimeMillis()
                view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
                view.dispatchKeyEvent(KeyEvent(time, time, KeyEvent.ACTION_DOWN, key, 0))
                view.dispatchKeyEvent(KeyEvent(time, time + 450, KeyEvent.ACTION_DOWN, key, 1))
                view.dispatchKeyEvent(KeyEvent.changeFlags(KeyEvent(time, time + 600, KeyEvent.ACTION_UP, key, 0), KeyEvent.FLAG_CANCELED))
                view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
                view.onWindowFocusChanged(false)
                view.onWindowFocusChanged(true)
                view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
            }
        }
        waitPastSeekDebounce()
        compose.runOnIdle { assertTrue(adjacent.isEmpty()); assertTrue(player.currentPosition in 3950..4050) }
    }

    @Test fun sourceReplacementDiscardsAHeldDirectionAndPendingSeek() {
        var sourceUrl by mutableStateOf(fixtureUrl)
        val alternateUrl = server.url("/replacement.mp4").toString()
        compose.setContent {
            if (visible) MediaPlaybackScreen("fixture", sourceUrl, "切源后的按键状态", cache, onClose = { visible = false })
        }
        val player = player()
        awaitPlayer { player.playbackState == Player.STATE_READY }
        compose.runOnIdle { player.pause(); player.seekTo(2000) }
        awaitPlayer { player.playbackState == Player.STATE_READY && player.currentPosition in 1950..2050 }
        compose.runOnIdle {
            val view = findPlayerView(compose.activity.window.decorView)!!
            view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
            view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT))
            view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT))
            sourceUrl = alternateUrl
        }
        awaitPlayer { player.currentMediaItem?.localConfiguration?.uri.toString() == alternateUrl && player.playbackState == Player.STATE_READY }
        compose.runOnIdle {
            findPlayerView(compose.activity.window.decorView)!!.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_LEFT))
        }
        waitPastSeekDebounce()
        compose.runOnIdle { assertTrue(player.currentPosition in 1950..2050); assertFalse(player.playWhenReady) }
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
        awaitPlayer { player.currentPosition in 6950..7050 }
    }

    @Test fun openingAMenuCancelsADelayedSeekBeforeItCanChangePlaybackUnderTheDialog() {
        compose.setContent {
            if (visible) MediaPlaybackScreen("fixture", fixtureUrl, "菜单与进度隔离", cache, onClose = { visible = false })
        }
        val player = player()
        awaitPlayer { player.playbackState == Player.STATE_READY }
        compose.runOnIdle { player.pause(); player.seekTo(2000) }
        awaitPlayer { player.playbackState == Player.STATE_READY && player.currentPosition in 1950..2050 }
        compose.runOnIdle {
            val view = findPlayerView(compose.activity.window.decorView)!!
            for (key in listOf(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MENU)) {
                view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
                view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
            }
        }
        compose.onNodeWithText("播放菜单").assertIsDisplayed()
        waitPastSeekDebounce()
        compose.runOnIdle { assertTrue("No delayed seek behind a menu", player.currentPosition in 1950..2050) }
        closeMenuAndAwaitFocus()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
        awaitPlayer { player.currentPosition in 6950..7050 }
    }

    @Test fun savedPlaybackCapturesPausedPositionBeforeCompositionDisposal() {
        val restoration = StateRestorationTester(compose)
        var disposals = 0
        restoration.setContent {
            if (visible) MediaPlaybackScreen("fixture", fixtureUrl, "保存暂停进度", cache,
                onClose = { visible = false }, onCheckpoint = { disposals++ })
        }
        val original = player()
        awaitPlayer { original.playbackState == Player.STATE_READY }
        compose.runOnIdle { original.pause(); original.seekTo(4000) }
        awaitPlayer { original.playbackState == Player.STATE_READY && original.currentPosition in 3950..4050 }
        compose.runOnIdle { assertEquals(0, disposals) }
        restoration.emulateSavedInstanceStateRestore()
        val restored = player()
        awaitPlayer { restored.playbackState == Player.STATE_READY }
        compose.runOnIdle {
            assertNotSame(original, restored)
            assertTrue(original.isReleased)
            assertEquals(1, disposals)
            assertFalse("Saving must preserve an explicit pause", restored.playWhenReady)
            assertTrue("Saving precedes disposal; position must already be captured", restored.currentPosition in 3950..4050)
        }
    }

    @Test fun savedBackgroundPlaybackResumesOnlyAfterTheLifecycleStarts() {
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                if (visible) MediaPlaybackScreen("fixture", fixtureUrl, "后台恢复", cache, onClose = { visible = false })
            }
        }
        val original = player()
        awaitPlayer { original.playbackState == Player.STATE_READY }
        compose.runOnIdle { original.seekTo(4000); original.play() }
        awaitPlayer { original.isPlaying && original.currentPosition >= 4000 }
        var savedPosition = 0L
        compose.runOnIdle {
            owner.registry.currentState = Lifecycle.State.CREATED
            savedPosition = original.currentPosition
            assertFalse(original.playWhenReady)
        }
        restoration.emulateSavedInstanceStateRestore()
        val restored = player()
        awaitPlayer { restored.playbackState == Player.STATE_READY }
        compose.runOnIdle {
            assertTrue(original.isReleased)
            assertFalse("A restored background screen cannot autoplay", restored.playWhenReady)
            assertTrue(kotlin.math.abs(restored.currentPosition - savedPosition) <= 50)
            owner.registry.currentState = Lifecycle.State.RESUMED
        }
        awaitPlayer { restored.isPlaying && restored.currentPosition > savedPosition }
    }

    @Test fun changingVideoResetsSavedPauseAndPositionBeforeTheNextRestoration() {
        var mediaId by mutableStateOf("first")
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            if (visible) MediaPlaybackScreen(mediaId, fixtureUrl, "切换后恢复", cache, onClose = { visible = false })
        }
        val first = player()
        awaitPlayer { first.playbackState == Player.STATE_READY }
        compose.runOnIdle { first.pause(); first.seekTo(8000) }
        awaitPlayer { first.playbackState == Player.STATE_READY && first.currentPosition in 7950..8050 }
        restoration.emulateSavedInstanceStateRestore()
        val restoredFirst = player()
        awaitPlayer { restoredFirst.playbackState == Player.STATE_READY }
        compose.runOnIdle {
            assertFalse(restoredFirst.playWhenReady)
            assertTrue(restoredFirst.currentPosition in 7950..8050)
            mediaId = "second"
        }
        awaitPlayer { restoredFirst.currentMediaItem?.mediaId == "second" && restoredFirst.playbackState == Player.STATE_READY }
        compose.runOnIdle {
            assertTrue("New video must not inherit the old pause", restoredFirst.playWhenReady)
            assertTrue(restoredFirst.currentPosition < 3000)
            restoredFirst.pause(); restoredFirst.seekTo(2000)
        }
        awaitPlayer { restoredFirst.playbackState == Player.STATE_READY && restoredFirst.currentPosition in 1950..2050 }
        restoration.emulateSavedInstanceStateRestore()
        val restoredSecond = player()
        awaitPlayer { restoredSecond.playbackState == Player.STATE_READY }
        compose.runOnIdle {
            assertEquals("second", restoredSecond.currentMediaItem?.mediaId)
            assertFalse(restoredSecond.playWhenReady)
            assertTrue(restoredSecond.currentPosition in 1950..2050)
        }
    }

    @Test fun videoPlayerScreenAutomaticallyFallsBackToBackupCdnUrlOnPrimaryFailure() {
        val baseDispatcher = server.dispatcher
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.requestUrl!!.encodedPath == "/broken-cdn.mp4") {
                    return MockResponse().setResponseCode(503)
                }
                return baseDispatcher.dispatch(request)
            }
        }
        val brokenCdnUrl = server.url("/broken-cdn.mp4").toString()
        val item = VideoItem(
            videoId = "multi-cdn",
            description = "多 CDN 容错视频",
            video = VideoMedia(
                playAddress = PlayAddress(urlList = listOf(brokenCdnUrl, fixtureUrl)),
            ),
        )
        compose.setContent {
            if (visible) {
                VideoPlayerScreen(
                    items = listOf(item),
                    selectedVideoId = "multi-cdn",
                    settings = PlaybackSettings(preloadCount = 1),
                    cache = cache,
                    onClose = { visible = false },
                    onAdjacent = {},
                    onSettings = {},
                    onDetails = {},
                )
            }
        }
        val activePlayer = player()
        awaitPlayer {
            activePlayer.currentMediaItem?.localConfiguration?.uri.toString() == fixtureUrl &&
                activePlayer.playbackState == Player.STATE_READY
        }
        compose.onNodeWithText("播放提示").assertDoesNotExist()
    }

    @Test
    fun playbackPlaylistPlanner_identifiesSpeculativeNeighborHttpSourceErrors() {
        val activeUrl = "https://cdn.example/active.mp4"
        val neighborUrl = "https://cdn.example/next1.mp4"
        val queuedUrls = setOf(activeUrl, neighborUrl)

        val neighborHttpFailure = ExoPlaybackException.createForSource(
            HttpDataSource.InvalidResponseCodeException(
                503,
                "Service Unavailable",
                null,
                emptyMap(),
                DataSpec.Builder().setUri(neighborUrl.toUri()).build(),
                ByteArray(0),
            ),
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
        )
        assertTrue(
            PlaybackPlaylistPlanner.isForeignQueuedSourceError(
                neighborHttpFailure,
                activeUrl,
                queuedUrls,
            ),
        )

        val activeHttpFailure = ExoPlaybackException.createForSource(
            HttpDataSource.InvalidResponseCodeException(
                503,
                "Service Unavailable",
                null,
                emptyMap(),
                DataSpec.Builder().setUri(activeUrl.toUri()).build(),
                ByteArray(0),
            ),
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
        )
        assertFalse(
            PlaybackPlaylistPlanner.isForeignQueuedSourceError(
                activeHttpFailure,
                activeUrl,
                queuedUrls,
            ),
        )

        val nonHttpSourceError = ExoPlaybackException.createForSource(
            IOException("generic io"),
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        )
        assertFalse(
            PlaybackPlaylistPlanner.isForeignQueuedSourceError(
                nonHttpSourceError,
                activeUrl,
                queuedUrls,
            ),
        )

        val unexpectedError = ExoPlaybackException.createForUnexpected(
            RuntimeException("boom"),
            PlaybackException.ERROR_CODE_UNSPECIFIED,
        )
        assertFalse(
            PlaybackPlaylistPlanner.isForeignQueuedSourceError(
                unexpectedError,
                activeUrl,
                queuedUrls,
            ),
        )
    }

    private fun waitPastSeekDebounce() {
        val deadline = System.nanoTime() + 700_000_000L
        compose.waitUntil(2000) { System.nanoTime() >= deadline }
    }

    private fun closeMenuAndAwaitFocus() {
        compose.onNodeWithText("继续播放").performClick()
        compose.waitUntil(5000) {
            var focused = false
            compose.runOnIdle {
                val view = findPlayerView(compose.activity.window.decorView)
                focused = view?.hasWindowFocus() == true && view.hasFocus()
            }
            focused
        }
    }

    private fun player(): ExoPlayer {
        var result: ExoPlayer? = null
        compose.runOnIdle { result = findPlayerView(compose.activity.window.decorView)?.player as? ExoPlayer }
        return checkNotNull(result) { "The production player view must be attached" }
    }

    private fun findPlayerView(view: View): PlayerView? {
        if (view is PlayerView) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) findPlayerView(view.getChildAt(index))?.let { return it }
        return null
    }

    private fun awaitPlayer(predicate: () -> Boolean) {
        compose.waitUntil(15_000) {
            var done = false
            compose.runOnIdle { done = predicate() }
            done
        }
    }
}
