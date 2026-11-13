package com.github.mytv.dv

import android.content.Context
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.mytv.dv.feature.player.MediaPlaybackScreen
import com.github.mytv.dv.playback.MediaCache
import com.github.mytv.dv.playback.VideoPreloader
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** Exercises production playback with synthetic containers, never a real account/CDN. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class StreamPlaybackAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var server: MockWebServer
    private lateinit var cache: MediaCache
    private lateinit var directory: File
    private lateinit var baseUrl: String
    private var visible by mutableStateOf(true)
    private val requests = CopyOnWriteArrayList<String>()

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        directory = File(context.cacheDir, "stream-test-${System.nanoTime()}")
        cache = MediaCache(context, directory)
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val fixtures = assets.list("streams")!!.associateWith { name ->
            assets.open("streams/$name").use { it.readBytes() }
        }
        server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val name = request.requestUrl!!.encodedPath.removePrefix("/")
                    requests += name
                    val body = if (name == "moving.m3u8") {
                        val firstSegment = (requests.count { it == name } - 1).coerceAtMost(3)
                        val source = fixtures.getValue("video.m3u8").decodeToString()
                        val header = source.substringBefore("#EXTINF:")
                            .replace("#EXT-X-PLAYLIST-TYPE:VOD\n", "")
                            .replace("#EXT-X-MEDIA-SEQUENCE:0", "#EXT-X-MEDIA-SEQUENCE:$firstSegment")
                        val segments = source.substringAfter("#EXT-X-MAP:URI=\"init.mp4\"\n")
                            .substringBefore("#EXT-X-ENDLIST").lines().filter { it.isNotBlank() }.chunked(2)
                        (header + segments.drop(firstSegment).take(3).flatten().joinToString("\n", postfix = "\n")).toByteArray()
                    } else if (name == "live.m3u8") {
                        fixtures.getValue("video.m3u8").decodeToString()
                            .replace("#EXT-X-PLAYLIST-TYPE:VOD\n", "")
                            .replace("#EXT-X-ENDLIST\n", "").toByteArray()
                    } else fixtures[name] ?: return MockResponse().setResponseCode(404)
                    val contentType = when {
                        name.endsWith("m3u8") -> "application/vnd.apple.mpegurl"
                        name.endsWith("flv") -> "video/x-flv"
                        name.endsWith("ts") -> "video/mp2t"
                        name.endsWith("wav") -> "audio/wav"
                        else -> "video/mp4"
                    }
                    val range = request.getHeader("Range")?.removePrefix("bytes=")?.split('-')
                    val start = range?.firstOrNull()?.toIntOrNull() ?: 0
                    if (start >= body.size) return MockResponse().setResponseCode(416)
                        .setHeader("Content-Range", "bytes */${body.size}")
                    val end = minOf(range?.getOrNull(1)?.toIntOrNull() ?: body.lastIndex, body.lastIndex)
                    return MockResponse().setResponseCode(if (range == null) 200 else 206)
                        .setHeader("Content-Type", contentType).setHeader("Accept-Ranges", "bytes")
                        .apply { if (range != null) setHeader("Content-Range", "bytes $start-$end/${body.size}") }
                        .setBody(Buffer().write(body, start, end - start + 1))
                }
            }
            start(InetAddress.getByName("127.0.0.1"), 0)
        }
        // Resolve MockWebServer's URL on the test thread, never inside composition.
        baseUrl = server.url("/").toString()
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

    @Test fun extensionlessHlsWithGenericContentTypePlaysWithoutPreloading() {
        installExtensionlessPlaylist("application/octet-stream")
        compose.setContent {
            if (visible) MediaPlaybackScreen("extensionless", "${baseUrl}watch", "无后缀 HLS", cache, onClose = { visible = false })
        }
        val player = player()
        awaitPlayer(player) { player.playbackState == Player.STATE_READY && (player.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > 0 }
        compose.runOnIdle { player.pause(); player.seekTo(8_000) }
        awaitPlayer(player) { player.playbackState == Player.STATE_READY && player.currentPosition in 7950..8050 }
        assertTrue(requests.any { it == "segment-4.m4s" })
    }

    @Test fun extensionlessHlsPreloadPersistsItsTypeForFirstOfflinePlaybackAfterCacheReopen() {
        installExtensionlessPlaylist("Application/X-MpegURL; charset=utf-8")
        val preloader = VideoPreloader(cache)
        try {
            preloader.preload(listOf("${baseUrl}watch"))
            compose.waitUntil(10_000) { preloader.activeTaskCount == 0 && cache.getCachedByteCount("${baseUrl}segment-5.m4s") > 0 }
            assertEquals(0, preloader.failureCount)
        } finally { preloader.close() }
        server.shutdown()
        val previousRequests = requests.size
        cache.close()
        cache = MediaCache(ApplicationProvider.getApplicationContext(), directory)
        compose.setContent {
            if (visible) MediaPlaybackScreen("offline-no-suffix", "${baseUrl}watch", "无后缀离线播放", cache, onClose = { visible = false })
        }
        val player = player()
        awaitPlayer(player) { player.playbackState == Player.STATE_READY && (player.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > 0 }
        compose.runOnIdle { player.pause(); player.seekTo(8_000) }
        awaitPlayer(player) { player.playbackState == Player.STATE_READY && player.currentPosition in 7950..8050 }
        assertEquals(previousRequests, requests.size)
    }

    @Test fun failedExtensionlessProbeCanRetryAndPlayAfterTheServerRecovers() {
        installExtensionlessPlaylist("application/vnd.apple.mpegurl")
        val healthy = server.dispatcher
        val shouldFail = java.util.concurrent.atomic.AtomicBoolean(true)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.requestUrl!!.encodedPath == "/watch" && shouldFail.get()) MockResponse().setResponseCode(503)
                else healthy.dispatch(request)
        }
        compose.setContent {
            if (visible) MediaPlaybackScreen("retry-no-suffix", "${baseUrl}watch", "探测失败重试", cache, onClose = { visible = false })
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("无法读取播放地址，请重试").fetchSemanticsNodes().isNotEmpty() }
        shouldFail.set(false)
        compose.onNodeWithText("重试").performClick()
        val player = player()
        awaitPlayer(player) { player.playbackState == Player.STATE_READY && (player.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > 0 }
        compose.runOnIdle { assertTrue(player.playWhenReady) }
    }

    @Test fun extensionlessLiveHlsUsesFreshNetworkAndDoesNotCacheItsManifest() {
        installExtensionlessPlaylist("application/octet-stream", live = true)
        compose.setContent {
            if (visible) MediaPlaybackScreen("live-no-suffix", "${baseUrl}watch", "无后缀直播", cache, isLive = true, onClose = { visible = false })
        }
        val player = player()
        awaitPlayer(player) { player.playbackState == Player.STATE_READY && player.isCurrentMediaItemLive && (player.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > 0 }
        assertEquals(0L, cache.sizeBytes)
        assertTrue(requests.count { it == "watch" } >= 2)
    }

    @Test fun changingMediaDuringAnExtensionlessProbeCannotInstallTheStaleSource() {
        val previous = server.dispatcher
        val started = java.util.concurrent.atomic.AtomicBoolean(false)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.requestUrl!!.encodedPath == "/slow-probe") {
                    started.set(true)
                    return MockResponse().setBody("#EXTM3U\n" + " ".repeat(2048))
                        .throttleBody(32, 100, java.util.concurrent.TimeUnit.MILLISECONDS)
                }
                return previous.dispatch(request)
            }
        }
        var changed by mutableStateOf(false)
        compose.setContent {
            if (visible) MediaPlaybackScreen(if (changed) "new-media" else "old-media",
                baseUrl + if (changed) "video.m3u8" else "slow-probe", "切源", cache, onClose = { visible = false })
        }
        compose.waitUntil(5_000) { started.get() }
        compose.runOnIdle { changed = true }
        val player = player()
        try {
            awaitPlayer(player) { player.currentMediaItem?.mediaId == "new-media" && player.playbackState == Player.STATE_READY && (player.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > 0 }
        } catch (failure: ComposeTimeoutException) {
            compose.runOnIdle { throw AssertionError("Probe switch: media=${player.currentMediaItem?.mediaId}, state=${player.playbackState}, frames=${player.videoDecoderCounters?.renderedOutputBufferCount}, play=${player.playWhenReady}, released=${player.isReleased}, requests=$requests", failure) }
        }
        val observationStart = android.os.SystemClock.elapsedRealtime()
        compose.waitUntil(2_000) {
            compose.runOnIdle { assertEquals("new-media", player.currentMediaItem?.mediaId); assertNull(player.playerError) }
            android.os.SystemClock.elapsedRealtime() - observationStart >= 500
        }
    }

    private fun installExtensionlessPlaylist(contentType: String, live: Boolean = false) {
        val previous = server.dispatcher
        val original = InstrumentationRegistry.getInstrumentation().context.assets.open("streams/video.m3u8").use { it.readBytes() }
        val playlist = if (live) original.decodeToString().replace("#EXT-X-PLAYLIST-TYPE:VOD\n", "").replace("#EXT-X-ENDLIST\n", "").toByteArray() else original
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.requestUrl!!.encodedPath == "/watch") {
                    requests += "watch"
                    return MockResponse().setHeader("Content-Type", contentType).setBody(Buffer().write(playlist))
                }
                return previous.dispatch(request)
            }
        }
    }

    @Test fun hlsLoadsInitAndSegmentsSeeksAcrossSegmentsAndReplaysOffline() {
        var generation by mutableStateOf(0)
        compose.setContent {
            if (visible) key(generation) {
                MediaPlaybackScreen("hls", "${baseUrl}video.m3u8", "合成 HLS", cache, onClose = { visible = false })
            }
        }
        val original = player()
        awaitPlayer(original) {
            original.playbackState == Player.STATE_READY && original.bufferedPosition >= 11_500 &&
                (original.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > 0
        }
        compose.runOnIdle { original.pause(); original.seekTo(8000) }
        awaitPlayer(original) { original.playbackState == Player.STATE_READY && original.currentPosition in 7950..8050 }
        assertTrue(requests.containsAll(listOf("video.m3u8", "init.mp4", "segment-0.m4s", "segment-5.m4s")))
        for (name in listOf("init.mp4", "segment-0.m4s", "segment-5.m4s")) {
            assertTrue("Expected cached HLS resource $name", cache.getCachedByteCount(baseUrl + name) > 0)
        }
        server.shutdown()
        val networkRequests = requests.size
        compose.runOnIdle { generation++ }
        val restored = player()
        assertNotSame(original, restored)
        awaitPlayer(restored) {
            restored.playbackState == Player.STATE_READY && (restored.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > 0
        }
        assertEquals(networkRequests, requests.size)
    }

    @Test fun hlsPreloadAloneEnablesFirstPlaybackAndCrossSegmentSeekWithServerOffline() {
        assertHlsPreloadPlaysOffline()
    }

    @Test fun aes128HlsPreloadCachesTheSharedKeyAndDecodesEncryptedInitAndSegmentsOffline() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val keyBytes = ByteArray(16) { (it + 1).toByte() }
        val iv = ByteArray(16).apply { this[15] = 1 }
        val resources = assets.list("streams")!!.filter { it == "video.m3u8" || it == "init.mp4" || it.endsWith(".m4s") }.associateWith { name ->
            val bytes = assets.open("streams/$name").use { it.readBytes() }
            if (name == "video.m3u8") bytes.decodeToString().replace("#EXT-X-MAP:",
                "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\",IV=0x00000000000000000000000000000001\n#EXT-X-MAP:").toByteArray()
            else javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding").run {
                init(javax.crypto.Cipher.ENCRYPT_MODE, javax.crypto.spec.SecretKeySpec(keyBytes, "AES"), javax.crypto.spec.IvParameterSpec(iv))
                doFinal(bytes)
            }
        } + ("key.bin" to keyBytes)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val name = request.requestUrl!!.encodedPath.removePrefix("/")
                requests += name
                val bytes = resources[name] ?: return MockResponse().setResponseCode(404)
                val range = request.getHeader("Range")?.removePrefix("bytes=")?.split('-')
                val start = range?.firstOrNull()?.toIntOrNull() ?: 0
                if (start >= bytes.size) return MockResponse().setResponseCode(416).setHeader("Content-Range", "bytes */${bytes.size}")
                val end = minOf(range?.getOrNull(1)?.toIntOrNull() ?: bytes.lastIndex, bytes.lastIndex)
                return MockResponse().setResponseCode(if (range == null) 200 else 206)
                    .apply { if (range != null) setHeader("Content-Range", "bytes $start-$end/${bytes.size}") }
                    .setBody(Buffer().write(bytes, start, end - start + 1))
            }
        }
        assertHlsPreloadPlaysOffline()
        assertEquals("One shared AES key is enough for the init and all segments", 1, requests.count { it == "key.bin" })
    }

    private fun assertHlsPreloadPlaysOffline() {
        val preloader = VideoPreloader(cache)
        try {
            preloader.preload(listOf("${baseUrl}video.m3u8"))
            compose.waitUntil(12000) {
                preloader.activeTaskCount == 0 && cache.getCachedByteCount("${baseUrl}segment-5.m4s") > 0
            }
            assertEquals(0, preloader.failureCount)
        } finally { preloader.close() }
        val networkRequests = requests.size
        assertTrue(requests.containsAll(listOf("video.m3u8", "init.mp4", "segment-0.m4s", "segment-5.m4s")))
        server.shutdown()
        compose.setContent {
            if (visible) MediaPlaybackScreen("preloaded-hls", "${baseUrl}video.m3u8", "离线首次播放", cache,
                onClose = { visible = false })
        }
        val player = player()
        awaitPlayer(player) {
            player.playbackState == Player.STATE_READY && (player.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > 0
        }
        compose.runOnIdle { player.pause(); player.seekTo(8000) }
        awaitPlayer(player) { player.playbackState == Player.STATE_READY && player.currentPosition in 7950..8050 }
        compose.runOnIdle { assertFalse(player.playWhenReady); assertNull(player.playerError) }
        assertEquals("Playback must use only resources fetched by preloading", networkRequests, requests.size)
    }

    @Test fun hlsLivePlaylistUsesLiveTimelineAndDoesNotSeekOnRemoteDirections() {
        compose.setContent {
            if (visible) MediaPlaybackScreen("live", "${baseUrl}live.m3u8", "合成直播", cache,
                isLive = true, onClose = { visible = false })
        }
        val player = player()
        awaitPlayer(player) {
            player.playbackState == Player.STATE_READY && player.isCurrentMediaItemLive &&
                (player.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > 0
        }
        var seekCount = 0
        compose.runOnIdle {
            player.pause()
            player.addListener(object : Player.Listener {
                override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo, reason: Int) {
                    if (reason == Player.DISCONTINUITY_REASON_SEEK) seekCount++
                }
            })
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
        // The production seek debounce is 500 ms; check beyond it on real wall time.
        val end = System.nanoTime() + 800_000_000
        compose.waitUntil(3000) { System.nanoTime() >= end }
        compose.runOnIdle { assertEquals(0, seekCount); assertFalse(player.playWhenReady) }
    }

    @Test fun flvH264IsDecodedByTheProductionPlayer() {
        compose.setContent {
            if (visible) MediaPlaybackScreen("flv", "${baseUrl}video.flv", "合成 FLV", cache,
                isLive = true, onClose = { visible = false })
        }
        val player = player()
        awaitPlayer(player) {
            player.playbackState == Player.STATE_READY && player.currentPosition >= 1000 &&
                (player.videoDecoderCounters?.renderedOutputBufferCount ?: 0) >= 12
        }
        compose.runOnIdle { assertEquals("video/avc", player.videoFormat?.sampleMimeType) }
        assertTrue(requests.contains("video.flv"))
    }

    @Test fun liveHlsReloadsTheSameManifestUrlAndLoadsNewSegments() {
        compose.setContent {
            if (visible) MediaPlaybackScreen("moving", "${baseUrl}moving.m3u8", "滑动直播窗口", cache,
                isLive = true, onClose = { visible = false })
        }
        val player = player()
        awaitPlayer(player) {
            requests.count { it == "moving.m3u8" } >= 2 && requests.contains("segment-3.m4s") &&
                player.playbackState == Player.STATE_READY && (player.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > 24
        }
        assertEquals("Mutable live manifests must not be stored as immutable media", 0,
            cache.getCachedByteCount("${baseUrl}moving.m3u8"))
    }

    @Test fun aacAndH264ShareThePlaybackClockAcrossPauseSeekAndDoubleSpeed() {
        verifyAudioVideoPlayback("av-sync.mp4")
    }

    @Test fun hlsAacAndVideoRemainSynchronizedAfterPreloadAndOfflinePlayback() {
        val preloader = VideoPreloader(cache)
        try {
            preloader.preload(listOf("${baseUrl}av-sync.m3u8"))
            compose.waitUntil(12000) {
                preloader.activeTaskCount == 0 && cache.getCachedByteCount("${baseUrl}av-segment-5.m4s") > 0
            }
            assertEquals(0, preloader.failureCount)
        } finally { preloader.close() }
        val networkRequests = requests.size
        server.shutdown()
        verifyAudioVideoPlayback("av-sync.m3u8")
        assertEquals(networkRequests, requests.size)
    }

    @Test fun mpegTsHlsDecodesAudioVideoAfterPreloadAndCacheReopenOffline() {
        val preloader = VideoPreloader(cache)
        try {
            preloader.preload(listOf("${baseUrl}ts-sync.m3u8"))
            compose.waitUntil(12_000) {
                preloader.activeTaskCount == 0 && cache.getCachedByteCount("${baseUrl}ts-segment-5.ts") > 0
            }
            assertEquals(0, preloader.failureCount)
        } finally { preloader.close() }
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val resources = listOf("ts-sync.m3u8") + (0..5).map { "ts-segment-$it.ts" }
        resources.forEach { name ->
            val bytes = assets.open("streams/$name").use { it.readBytes() }
            assertEquals("Preload must cache the whole small fixture: $name", bytes.size.toLong(), cache.getCachedByteCount(baseUrl + name))
        }
        assertTrue("All manifest and segment bytes remain within the production budget", cache.sizeBytes <= 2L * 1024 * 1024)
        val networkRequests = requests.size
        server.shutdown()
        cache.close()
        cache = MediaCache(ApplicationProvider.getApplicationContext(), directory)
        verifyAudioVideoPlayback("ts-sync.m3u8")
        assertEquals(networkRequests, requests.size)
    }

    private fun verifyAudioVideoPlayback(resource: String) {
        var speed by mutableStateOf(1f)
        var completedVideos = 0
        compose.setContent {
            if (visible) MediaPlaybackScreen("av-sync", baseUrl + resource, "同步标记素材", cache,
                playbackSpeed = speed, onClose = { visible = false }, onAdjacent = { if (it == 1) completedVideos++ })
        }
        val player = player()
        awaitPlayer(player) {
            player.isPlaying && (player.audioDecoderCounters?.renderedOutputBufferCount ?: 0) > 0 &&
                (player.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > 0
        }
        compose.runOnIdle {
            assertEquals("audio/mp4a-latm", player.audioFormat?.sampleMimeType)
            assertEquals(48000, player.audioFormat?.sampleRate)
            assertEquals(2, player.audioFormat?.channelCount)
            assertEquals("video/avc", player.videoFormat?.sampleMimeType)
            assertTrue(player.duration in 11900..12100)
        }
        val phase = AtomicInteger(0)
        val mainHandler = android.os.Handler(player.applicationLooper)
        val observations = mutableListOf<Pair<Long, Double>>()
        val summaries = mutableListOf<String>()
        val listener = androidx.media3.exoplayer.video.VideoFrameMetadataListener { timestampUs, releaseTimeNs, _, _ ->
            val callbackPhase = phase.get()
            mainHandler.post {
                val now = System.nanoTime()
                if (callbackPhase > 0 && phase.get() == callbackPhase && player.isPlaying &&
                    kotlin.math.abs(now - releaseTimeNs) <= 100_000_000L) {
                    val positionAtRelease = player.currentPosition + (releaseTimeNs - now) / 1_000_000.0 * player.playbackParameters.speed
                    observations += player.currentPosition to kotlin.math.abs(timestampUs / 1000.0 - positionAtRelease)
                }
            }
        }
        compose.runOnIdle { player.setVideoFrameMetadataListener(listener) }
        fun measure(label: String, phaseId: Int) {
            compose.runOnIdle { observations.clear(); phase.set(phaseId) }
            compose.waitUntil(8000) {
                var enough = false
                compose.runOnIdle {
                    enough = observations.size >= 24 && observations.last().first - observations.first().first >= 900
                }
                enough
            }
            compose.runOnIdle {
                phase.set(0)
                val sorted = observations.map { it.second }.sorted()
                val percentile95 = sorted[((sorted.size - 1) * 0.95).toInt()]
                val maximum = sorted.last()
                val summary = "$resource $label frames=${sorted.size} p95Ms=$percentile95 maxMs=$maximum"
                summaries += summary
                assertTrue("Video timestamps must follow the active playback clock: $summary", percentile95 <= 120)
                assertTrue("No sustained quarter-second drift: $summary", maximum <= 250)
            }
        }
        try {
            awaitPlayer(player) { player.currentPosition >= 700 }
            measure("normal", 1)
            compose.runOnIdle { player.pause(); player.seekTo(4000) }
            awaitPlayer(player) { player.playbackState == Player.STATE_READY && player.currentPosition in 3950..4050 }
            val until = System.nanoTime() + 400_000_000L
            compose.waitUntil(2000) { System.nanoTime() >= until }
            compose.runOnIdle { assertFalse(player.isPlaying); assertTrue(player.currentPosition in 3950..4050) }
            compose.runOnIdle { player.play() }
            awaitPlayer(player) { player.isPlaying && player.currentPosition >= 4500 }
            measure("resumed", 2)
            compose.runOnIdle { player.pause(); player.seekTo(7000); speed = 2f }
            awaitPlayer(player) { player.playbackState == Player.STATE_READY && player.currentPosition in 6950..7050 && player.playbackParameters.speed == 2f }
            compose.runOnIdle { assertFalse(player.playWhenReady); player.play() }
            awaitPlayer(player) { player.isPlaying && player.currentPosition >= 7500 }
            measure("double-speed", 3)
            awaitPlayer(player) { player.playbackState == Player.STATE_ENDED }
            compose.runOnIdle {
                assertEquals("Both tracks finish and advance once", 1, completedVideos)
                assertTrue((player.audioDecoderCounters?.renderedOutputBufferCount ?: 0) > 30)
                assertTrue((player.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > 30)
                assertNull(player.playerError)
            }
        } finally {
            compose.runOnIdle { phase.set(0); player.clearVideoFrameMetadataListener(listener) }
            val context = ApplicationProvider.getApplicationContext<Context>()
            File(context.cacheDir, "av-sync-$resource.txt").writeText(summaries.joinToString("\n"))
        }
    }

    @Test fun pcmAudioReachesTheAudioRendererAndResumesAfterPause() {
        compose.setContent {
            if (visible) MediaPlaybackScreen("audio", "${baseUrl}tone.wav", "合成音频", cache,
                onClose = { visible = false })
        }
        val player = player()
        awaitPlayer(player) {
            player.isPlaying && player.currentPosition >= 500 &&
                (player.audioDecoderCounters?.renderedOutputBufferCount ?: 0) > 0
        }
        compose.runOnIdle {
            assertTrue(player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO))
            assertEquals(16000, player.audioFormat?.sampleRate)
            player.pause()
            player.seekTo(1000)
        }
        awaitPlayer(player) { player.playbackState == Player.STATE_READY && player.currentPosition in 950..1050 }
        compose.runOnIdle { assertFalse(player.playWhenReady); player.play() }
        awaitPlayer(player) { player.isPlaying && player.currentPosition >= 1500 }
    }

    @Test fun aLiveWindowJumpRecoversAtTheCurrentWindowWithoutRecreatingThePlayer() {
        val fixture = installLiveWindowGap()
        compose.setContent {
            if (visible) MediaPlaybackScreen("jumping", "${baseUrl}jumping.m3u8", "直播窗口恢复", cache,
                isLive = true, onClose = { visible = false })
        }
        val original = player()
        var windowErrors = 0
        var framesAtError = 0
        compose.runOnIdle {
            original.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    assertEquals(PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW, error.errorCode)
                    windowErrors++
                    framesAtError = original.videoDecoderCounters?.renderedOutputBufferCount ?: 0
                }
            })
        }
        fixture.listenerReady.countDown()
        try {
            compose.waitUntil(15_000) { var failed = false; compose.runOnIdle { failed = windowErrors > 0 }; failed }
        } catch (failure: ComposeTimeoutException) {
            compose.runOnIdle {
                throw AssertionError("Window fixture did not fail: manifests=${fixture.manifestRequests.get()}, requests=$requests, " +
                    "state=${original.playbackState}, position=${original.currentPosition}, buffered=${original.bufferedPosition}, " +
                    "error=${original.playerError}, frames=${original.videoDecoderCounters?.renderedOutputBufferCount}", failure)
            }
        }
        compose.waitUntil(10_000) {
            var recovered = false
            compose.runOnIdle {
                recovered = original.playerError == null && original.isPlaying &&
                    (original.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > framesAtError + 12
            }
            recovered
        }
        assertSame(original, player())
        assertTrue(requests.contains("segment-4.m4s"))
        compose.onNodeWithText("播放提示").assertDoesNotExist()
    }

    @Test fun repeatedLiveWindowFailuresStopAutomaticRecoveryAndAllowExplicitRetry() {
        val fixture = installLiveWindowGap()
        compose.setContent {
            if (visible) MediaPlaybackScreen("repeat-gap", "${baseUrl}jumping.m3u8", "连续窗口失效", cache,
                isLive = true, onClose = { visible = false })
        }
        val original = player()
        var windowErrors = 0
        compose.runOnIdle {
            original.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    assertEquals(PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW, error.errorCode)
                    windowErrors++
                }
            })
        }
        fixture.listenerReady.countDown()
        compose.waitUntil(10_000) {
            var recovered = false
            compose.runOnIdle {
                recovered = windowErrors == 1 && original.playerError == null &&
                    original.playbackState == Player.STATE_READY && original.bufferedPosition > 0
            }
            recovered
        }
        // Do not infer recovery from manifest request count: refreshes can race preparation.
        fixture.nextSequence.set(8)
        try {
            compose.waitUntil(10_000) { var failed = false; compose.runOnIdle { failed = windowErrors == 2 }; failed }
        } catch (failure: ComposeTimeoutException) {
            compose.runOnIdle {
                throw AssertionError("Second gap: errors=$windowErrors, manifests=${fixture.manifestRequests.get()}, " +
                    "state=${original.playbackState}, position=${original.currentPosition}, " +
                    "buffered=${original.bufferedPosition}, error=${original.playerError}, requests=$requests", failure)
            }
        }
        compose.onNodeWithText("播放提示").assertIsDisplayed()
        compose.runOnIdle { assertNotNull(original.playerError); assertEquals(Player.STATE_IDLE, original.playbackState) }
        val requestsBeforeRetry = fixture.manifestRequests.get()
        val deadline = System.nanoTime() + 700_000_000L
        compose.waitUntil(2000) { System.nanoTime() >= deadline }
        assertEquals("A second window failure must not start an automatic retry loop", requestsBeforeRetry, fixture.manifestRequests.get())
        compose.onNodeWithText("重试").performClick()
        awaitPlayer(original) {
            original.isPlaying && (original.videoDecoderCounters?.renderedOutputBufferCount ?: 0) >= 12
        }
        compose.runOnIdle { assertEquals(2, windowErrors) }
        assertSame(original, player())
        compose.onNodeWithText("播放提示").assertDoesNotExist()
    }

    @Test fun automaticLiveWindowRecoveryPreservesAnExplicitPause() {
        val fixture = installLiveWindowGap()
        compose.setContent {
            if (visible) MediaPlaybackScreen("paused-gap", "${baseUrl}jumping.m3u8", "暂停中的窗口恢复", cache,
                isLive = true, onClose = { visible = false })
        }
        val original = player()
        var windowErrors = 0
        compose.runOnIdle {
            original.pause()
            original.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    assertEquals(PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW, error.errorCode)
                    windowErrors++
                }
            })
        }
        fixture.listenerReady.countDown()
        try {
            compose.waitUntil(10_000) {
                var recovered = false
                compose.runOnIdle {
                    recovered = windowErrors == 1 && original.playerError == null && original.playbackState == Player.STATE_READY &&
                        (original.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > 0
                }
                recovered
            }
        } catch (failure: ComposeTimeoutException) {
            compose.runOnIdle {
                throw AssertionError("Paused gap: errors=$windowErrors, manifests=${fixture.manifestRequests.get()}, " +
                    "state=${original.playbackState}, position=${original.currentPosition}, " +
                    "buffered=${original.bufferedPosition}, frames=${original.videoDecoderCounters?.renderedOutputBufferCount}, " +
                    "playWhenReady=${original.playWhenReady}, error=${original.playerError}, requests=$requests", failure)
            }
        }
        compose.runOnIdle { assertFalse(original.playWhenReady); assertFalse(original.isPlaying) }
        compose.onNodeWithText("播放提示").assertDoesNotExist()
    }

    @Test fun ordinaryHttpFailureRequiresExplicitRetryThenDecodesOnTheSamePlayer() {
        val previous = server.dispatcher
        val shouldFail = java.util.concurrent.atomic.AtomicBoolean(true)
        val mediaRequests = AtomicInteger()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                mediaRequests.incrementAndGet()
                return if (shouldFail.get()) MockResponse().setResponseCode(403) else previous.dispatch(request)
            }
        }
        compose.setContent {
            if (visible) MediaPlaybackScreen("forbidden", "${baseUrl}video.flv", "网络失败重试", cache,
                onClose = { visible = false })
        }
        val original = player()
        compose.waitUntil(10_000) { var failed = false; compose.runOnIdle { failed = original.playerError != null }; failed }
        compose.onNodeWithText("重试").assertIsDisplayed()
        val requestCount = mediaRequests.get()
        val deadline = System.nanoTime() + 700_000_000L
        compose.waitUntil(2000) { System.nanoTime() >= deadline }
        assertEquals(requestCount, mediaRequests.get())
        shouldFail.set(false)
        compose.onNodeWithText("重试").performClick()
        awaitPlayer(original) {
            original.isPlaying && (original.videoDecoderCounters?.renderedOutputBufferCount ?: 0) >= 12
        }
        assertSame(original, player())
        compose.onNodeWithText("播放提示").assertDoesNotExist()
    }

    @Test fun changingStreamModeRebindsTheNativeViewAndReleasesTheOldPlayer() {
        var isLive by mutableStateOf(false)
        compose.setContent {
            if (visible) MediaPlaybackScreen("mode", "${baseUrl}video.flv", "播放模式", cache,
                isLive = isLive, playbackSpeed = 1.5f,
                preloadUrls = listOf("${baseUrl}tone.wav?generation=${if (isLive) 2 else 1}"),
                onClose = { visible = false })
        }
        val original = player()
        awaitPlayer(original) {
            original.playbackState == Player.STATE_READY && cache.getCachedByteCount("${baseUrl}tone.wav?generation=1") > 0
        }
        compose.runOnIdle { isLive = true }
        val replacement = player()
        assertNotSame(original, replacement)
        try {
            awaitPlayer(replacement) {
                replacement.playbackState == Player.STATE_READY && (replacement.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > 0 &&
                    cache.getCachedByteCount("${baseUrl}tone.wav?generation=2") > 0
            }
        } catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
            compose.runOnIdle {
                throw AssertionError("Mode transition: state=${replacement.playbackState}, " +
                    "frames=${replacement.videoDecoderCounters?.renderedOutputBufferCount}, " +
                    "position=${replacement.currentPosition}, playing=${replacement.playWhenReady}, " +
                    "released=${replacement.isReleased}, viewBound=${findPlayerView(compose.activity.window.decorView)?.player === replacement}, " +
                    "preloaded=${cache.getCachedByteCount("${baseUrl}tone.wav?generation=2")}, requests=$requests", failure)
            }
        }
        compose.runOnIdle {
            assertTrue(original.isReleased)
            assertEquals(1.5f, replacement.playbackParameters.speed)
        }
    }

    private data class LiveWindowGap(
        val listenerReady: java.util.concurrent.CountDownLatch,
        val manifestRequests: AtomicInteger,
        val nextSequence: AtomicInteger,
    )

    private fun installLiveWindowGap(): LiveWindowGap {
        val previous = server.dispatcher
        val manifestRequests = AtomicInteger()
        val nextSequence = AtomicInteger(4)
        val listenerReady = java.util.concurrent.CountDownLatch(1)
        val source = InstrumentationRegistry.getInstrumentation().context.assets
            .open("streams/video.m3u8").bufferedReader().use { it.readText() }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.requestUrl!!.encodedPath != "/jumping.m3u8") return previous.dispatch(request)
                check(listenerReady.await(5, java.util.concurrent.TimeUnit.SECONDS)) { "Playback listener was not installed" }
                // Skip beyond the next expected segment (3), as after an actual outage.
                val requestNumber = manifestRequests.incrementAndGet()
                val firstSegment = if (requestNumber == 1) 0 else 4
                val sequence = if (requestNumber == 1) 0 else nextSequence.get()
                val header = source.substringBefore("#EXTINF:")
                    .replace("#EXT-X-PLAYLIST-TYPE:VOD\n", "")
                    .replace("#EXT-X-MEDIA-SEQUENCE:0", "#EXT-X-MEDIA-SEQUENCE:$sequence")
                val segments = source.substringAfter("#EXT-X-MAP:URI=\"init.mp4\"\n")
                    .substringBefore("#EXT-X-ENDLIST").lines().filter { it.isNotBlank() }.chunked(2)
                return MockResponse().setHeader("Content-Type", "application/vnd.apple.mpegurl")
                    .setBody(header + segments.drop(firstSegment).take(3).flatten().joinToString("\n", postfix = "\n"))
            }
        }
        return LiveWindowGap(listenerReady, manifestRequests, nextSequence)
    }

    private fun player(): ExoPlayer {
        var result: ExoPlayer? = null
        compose.runOnIdle { result = findPlayerView(compose.activity.window.decorView)?.player as? ExoPlayer }
        return checkNotNull(result)
    }

    private fun findPlayerView(view: View): PlayerView? {
        if (view is PlayerView) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) {
            findPlayerView(view.getChildAt(index))?.let { return it }
        }
        return null
    }

    private fun awaitPlayer(player: ExoPlayer, predicate: () -> Boolean) {
        compose.waitUntil(15_000) {
            var done = false
            compose.runOnIdle {
                player.playerError?.let { throw AssertionError("Synthetic stream playback failed", it) }
                done = predicate()
            }
            done
        }
    }
}
