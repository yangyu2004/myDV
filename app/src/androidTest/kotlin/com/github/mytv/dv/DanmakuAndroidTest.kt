package com.github.mytv.dv

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.mytv.dv.domain.danmaku.*
import com.github.mytv.dv.feature.player.DanmakuOverlay
import com.github.mytv.dv.feature.player.PlayerDanmakuOverlay
import com.github.mytv.dv.domain.model.VideoItem
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.Player
import androidx.media3.common.MediaItem
import com.github.mytv.dv.feature.settings.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

@RunWith(AndroidJUnit4::class)
class DanmakuAndroidTest {
    @get:Rule val compose = createComposeRule()

    @Test fun playerClockLoadsWindowsAndLifecycleStopsSampling() {
        compose.mainClock.autoAdvance = false
        val position = AtomicLong(4000)
        val requests = CopyOnWriteArrayList<Long>()
        val item = MediaItem.Builder().setMediaId("video").build()
        val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { proxy, method, args ->
            when (method.name) {
                "getCurrentPosition" -> position.get()
                "getDuration" -> 180_000L
                "getCurrentMediaItem" -> item
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.firstOrNull()
                "toString" -> "SyntheticPlayer"
                else -> error("Unexpected player call: ${method.name}")
            }
        } as Player
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        val session = DanmakuPlaybackSession(VideoItem(danmakuToken = DanmakuAccessToken("synthetic")), { error("No detail needed") }) { start, _, _, _ ->
            requests += start
            listOf(DanmakuComment("$start", "生命周期弹幕", start))
        }
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                Box(Modifier.fillMaxWidth().height(200.dp).background(Color.Black).testTag("danmakuSurface")) {
                    PlayerDanmakuOverlay(player, "video", session, DanmakuSettings())
                }
            }
        }
        compose.mainClock.advanceTimeBy(128)
        compose.waitUntil(5000) { requests.contains(0L) }
        compose.mainClock.advanceTimeBy(64)
        assertTrue(brightPixelCount(compose.onNodeWithTag("danmakuSurface").captureToImage()) > 50)
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.CREATED }
        position.set(64_000)
        compose.mainClock.advanceTimeBy(256)
        assertEquals(listOf(0L), requests.toList())
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        compose.mainClock.advanceTimeBy(128)
        compose.waitUntil(5000) { requests.contains(60_000L) }
        assertEquals(listOf(0L, 60_000L), requests.toList())
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.DESTROYED }
    }

    @Test fun renderedCommentsFollowMediaTimeAndHideWhenDisabled() {
        var position by mutableLongStateOf(4000L)
        var settings by mutableStateOf(DanmakuSettings())
        compose.setContent {
            Box(Modifier.fillMaxWidth().height(200.dp).background(Color.Black).testTag("danmakuSurface")) {
                DanmakuOverlay(listOf(DanmakuComment("one", "Kotlin 弹幕时间同步", 0)), { position }, settings, Modifier.fillMaxSize())
            }
        }
        val surface = compose.onNodeWithTag("danmakuSurface")
        val visible = surface.captureToImage()
        assertTrue("The canvas must contain visible text", brightPixelCount(visible) > 50)
        assertEquals(brightPixelCount(visible), brightPixelCount(surface.captureToImage()))
        val context = ApplicationProvider.getApplicationContext<Context>()
        File(context.cacheDir, "danmaku-preview.png").outputStream().use { visible.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
        compose.runOnIdle { position = 9000 }
        assertEquals(0, brightPixelCount(surface.captureToImage()))
        compose.runOnIdle { position = 4000 }
        assertEquals(brightPixelCount(visible), brightPixelCount(surface.captureToImage()))
        compose.runOnIdle { settings = settings.copy(isEnabled = false) }
        assertEquals(0, brightPixelCount(surface.captureToImage()))
    }

    @Test fun allDanmakuSettingsApplyOnlyAfterSaveAndRestoreInNewStore() {
        var saved: PlaybackSettings? = null
        compose.setContent { MaterialTheme {
            PlaybackSettingsDialog(PlaybackSettings(), { saved = it }, {})
        } }
        compose.onNodeWithText("极大").performScrollTo().performClick()
        compose.onNodeWithText("快").performScrollTo().performClick()
        compose.onNodeWithText("区域 25%").performScrollTo().performClick()
        compose.onNodeWithText("不透明度 50%").performScrollTo().performClick()
        compose.onNodeWithContentDescription("显示弹幕").performScrollTo().performClick()
        assertNull(saved)
        compose.onNodeWithText("保存").performClick()
        val expected = DanmakuSettings(false, 0.5f, 0.25f, DanmakuFontSize.EXTRA_LARGE, DanmakuSpeed.FAST)
        assertEquals(expected, saved!!.danmaku)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = PlaybackSettingsStore(context)
        val previous = store.read()
        try {
            store.save(saved!!)
            assertEquals(expected, PlaybackSettingsStore(context).read().danmaku)
        } finally { store.save(previous) }
    }

    @Test fun transparentDanmakuDoesNotDraw() {
        compose.setContent {
            Box(Modifier.fillMaxWidth().height(200.dp).background(Color.Black).testTag("danmakuSurface")) {
                DanmakuOverlay(listOf(DanmakuComment("one", "不可见文字", 0)), { 4000 },
                    DanmakuSettings(opacity = 0f), Modifier.fillMaxSize())
            }
        }
        assertEquals(0, brightPixelCount(compose.onNodeWithTag("danmakuSurface").captureToImage()))
    }

    @Test fun denseWindowDrawsDeterministicallyAcrossPauseBackwardSeekAndSettingsChanges() {
        val comments = (0 until 4000).map { index -> DanmakuComment("dense-$index", "弹幕密集测试 $index", index * 30L) }
        var position by mutableLongStateOf(64000)
        var settings by mutableStateOf(DanmakuSettings())
        compose.setContent {
            Box(Modifier.fillMaxWidth().height(300.dp).background(Color.Black).testTag("denseDanmaku")) {
                DanmakuOverlay(comments, { position }, settings, Modifier.fillMaxSize())
            }
        }
        val surface = compose.onNodeWithTag("denseDanmaku")
        val initial = surface.captureToImage().asAndroidBitmap()
        assertTrue(brightPixelCount(surface.captureToImage()) > 100)
        assertTrue("An unchanged media clock draws the same pixels", initial.sameAs(surface.captureToImage().asAndroidBitmap()))
        compose.runOnIdle { position = 110000 }
        assertTrue(brightPixelCount(surface.captureToImage()) > 100)
        compose.runOnIdle { position = 64000 }
        assertTrue("Backward seek restores the original dense scene", initial.sameAs(surface.captureToImage().asAndroidBitmap()))
        compose.runOnIdle { settings = settings.copy(areaFraction = 0.25f, speed = DanmakuSpeed.FAST) }
        assertTrue(brightPixelCount(surface.captureToImage()) > 50)
        compose.runOnIdle { settings = settings.copy(isEnabled = false) }
        assertEquals(0, brightPixelCount(surface.captureToImage()))
    }

    @Test fun denseTimelineOnAndroidRecordsLookupCostWithoutRemeasuringTextPerFrame() {
        val comments = (0 until 4000).map { index -> DanmakuComment("$index", "密集弹幕 $index", index * 30L) }
        val paint = android.graphics.Paint().apply { textSize = 24f }
        var measurements = 0
        val buildStarted = System.nanoTime()
        val timeline = DanmakuTimeline.create(comments, 1920f, 540f, 30f, 4000) {
            measurements++; paint.measureText(it)
        }
        val buildNanos = System.nanoTime() - buildStarted
        val initialMeasurements = measurements
        val timings = LongArray(10000)
        var visibleCount = 0
        repeat(1000) { timeline.forEachVisibleAt(it * 137L % 120000) { _, _, _ -> } }
        for (frame in timings.indices) {
            val started = System.nanoTime()
            timeline.forEachVisibleAt(frame * 137L % 120000) { _, _, _ -> visibleCount++ }
            timings[frame] = System.nanoTime() - started
        }
        timings.sort()
        assertEquals("Media clock updates must not invoke Paint.measureText again", initialMeasurements, measurements)
        assertTrue(visibleCount > 0)
        val report = "input=4000 frames=10000 lanes=18 buildNs=$buildNanos measured=$measurements p50Ns=${timings[5000]} p95Ns=${timings[9500]} maxNs=${timings.last()} visible=$visibleCount"
        File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "danmaku-dense-metrics.txt").writeText(report)
    }

    private fun brightPixelCount(image: ImageBitmap): Int {
        val pixels = image.toPixelMap()
        var count = 0
        for (y in 0 until pixels.height) for (x in 0 until pixels.width) {
            val color = pixels[x, y]
            if (color.red > 0.3f && color.green > 0.3f && color.blue > 0.3f) count++
        }
        return count
    }
}
