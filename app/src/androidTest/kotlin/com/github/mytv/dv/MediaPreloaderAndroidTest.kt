package com.github.mytv.dv

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.mytv.dv.playback.MediaCache
import com.github.mytv.dv.playback.VideoPreloader
import okhttp3.mockwebserver.*
import okio.Buffer
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.util.concurrent.TimeUnit

@UnstableApi
@RunWith(AndroidJUnit4::class)
class MediaPreloaderAndroidTest {
    private lateinit var server: MockWebServer
    private lateinit var cache: MediaCache
    private lateinit var preloader: VideoPreloader
    private lateinit var directory: File

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        directory = File(context.cacheDir, "preload-test-${System.nanoTime()}")
        cache = MediaCache(context, directory)
        preloader = VideoPreloader(cache)
        server = MockWebServer().apply { start(InetAddress.getByName("127.0.0.1"), 0) }
    }

    @After fun tearDown() {
        preloader.close()
        server.shutdown()
        awaitCondition { preloader.activeTaskCount == 0 }
        cache.close()
        directory.deleteRecursively()
    }

    @Test fun preloadCanPopulateSharedCacheWithoutAPlaybackRequest() {
        val bytes = ByteArray(32_768) { (it % 251).toByte() }
        server.enqueue(MockResponse().setBody(Buffer().write(bytes)))
        val url = server.url("/short.mp4").toString()
        preloader.preload(listOf(url, url))
        assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        awaitCondition { preloader.activeTaskCount == 0 && cache.getCachedByteCount(url) > 0 }
        assertEquals(0, preloader.failureCount)
        assertEquals(bytes.size.toLong(), cache.getCachedByteCount(url))
        assertEquals(1, server.requestCount)
        server.shutdown()
        val source = cache.createDataSourceFactory().createDataSource()
        val output = ByteArrayOutputStream()
        try {
            source.open(DataSpec.Builder().setUri(url).build())
            val buffer = ByteArray(4096)
            while (true) {
                val count = source.read(buffer, 0, buffer.size)
                if (count == C.RESULT_END_OF_INPUT) break
                output.write(buffer, 0, count)
            }
        } finally { source.close() }
        assertArrayEquals(bytes, output.toByteArray())
        assertEquals(1, server.requestCount)
    }

    @Test fun progressivePreloadIsBoundedToConfiguredBudgetAndSkipsNonHttpUrls() {
        val budget = preloader.config.maxPreloadBytes
        val bytes = ByteArray((budget + 512L * 1024L).toInt()) { 42 }
        server.enqueue(MockResponse().setBody(Buffer().write(bytes)))
        val url = server.url("/long.mp4").toString()
        preloader.preload(listOf("file:///invalid", url))
        val request = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("/long.mp4", request.path)
        assertEquals("bytes=0-${budget - 1}", request.getHeader("Range"))
        awaitCondition { preloader.activeTaskCount == 0 && cache.getCachedByteCount(url) > 0 }
        assertEquals(budget, cache.getCachedByteCount(url))
        assertEquals(1, server.requestCount)
    }

    @Test fun cancellationStopsWorkersWithoutReportingANetworkFailure() {
        server.enqueue(MockResponse().setBody(Buffer().write(ByteArray(3 * 1024 * 1024)))
            .throttleBody(1024, 50, TimeUnit.MILLISECONDS))
        val url = server.url("/slow.mp4").toString()
        preloader.preload(listOf(url))
        assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        awaitCondition { preloader.activeTaskCount == 1 }
        preloader.cancel()
        awaitCondition { preloader.activeTaskCount == 0 }
        assertEquals("Intentional cancellation is not a download failure", 0, preloader.failureCount)
    }

    @Test fun actualHttpFailureIsCountedAndClosedPreloaderRejectsNewWork() {
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setResponseCode(503))
        val url = server.url("/unavailable.mp4").toString()
        preloader.preload(listOf(url))
        awaitCondition { preloader.failureCount == 1 && preloader.activeTaskCount == 0 }
        preloader.close()
        val requests = server.requestCount
        preloader.preload(listOf(url))
        assertEquals(0, preloader.activeTaskCount)
        assertEquals(requests, server.requestCount)
    }

    @Test fun replacingAPreloadWaitsForTheCancelledWriterToReleaseItsCacheSpan() {
        val bytes = ByteArray(65_536) { (it % 251).toByte() }
        val count = java.util.concurrent.atomic.AtomicInteger()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val start = request.getHeader("Range")?.removePrefix("bytes=")?.substringBefore('-')?.toIntOrNull() ?: 0
                if (start >= bytes.size) return MockResponse().setResponseCode(416)
                    .setHeader("Content-Range", "bytes */${bytes.size}")
                return MockResponse().setResponseCode(206)
                    .setHeader("Content-Range", "bytes $start-${bytes.lastIndex}/${bytes.size}")
                    .setBody(Buffer().write(bytes, start, bytes.size - start))
                    .apply { if (count.incrementAndGet() == 1) throttleBody(1024, 300, TimeUnit.MILLISECONDS) }
            }
        }
        val url = server.url("/replaced.mp4").toString()
        preloader.preload(listOf(url))
        assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        preloader.preload(listOf(url))
        awaitCondition { preloader.activeTaskCount == 0 && count.get() >= 2 }
        assertEquals("The replacement must write the whole file, not bypass the old writer's cache lock",
            bytes.size.toLong(), cache.getCachedByteCount(url))
        assertEquals(0, preloader.failureCount)
    }

    @Test fun aPreloaderWaitingForACacheWriterCanBeCancelledAndRestarted() {
        val bytes = ByteArray(32_768) { 7 }
        server.enqueue(MockResponse().setBody(Buffer().write(bytes)))
        val url = server.url("/locked.mp4").toString()
        val occupyingSource = cache.createDataSourceFactory().createDataSource()
        try {
            occupyingSource.open(DataSpec.Builder().setUri(url).build())
            preloader.preload(listOf(url))
            awaitCondition { preloader.activeTaskCount == 1 }
            preloader.cancel()
            awaitCondition { preloader.activeTaskCount == 0 }
            assertEquals("Waiting for a span must not start a bypass download", 1, server.requestCount)
            assertEquals(0, preloader.failureCount)
        } finally { occupyingSource.close() }
        server.enqueue(MockResponse().setBody(Buffer().write(bytes)))
        preloader.preload(listOf(url))
        awaitCondition { preloader.activeTaskCount == 0 && cache.getCachedByteCount(url) == bytes.size.toLong() }
        assertEquals(0, preloader.failureCount)
    }

    @Test fun hlsPreloadFetchesVodInitializationAndSegmentsBeforeAnyPlayback() {
        val assets = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().context.assets
        val bodies = assets.list("streams")!!.associate { name -> "/$name" to assets.open("streams/$name").use { it.readBytes() } }
        val paths = java.util.concurrent.CopyOnWriteArrayList<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl!!.encodedPath
                paths += path
                val body = bodies[path] ?: return MockResponse().setResponseCode(404)
                return MockResponse().setBody(Buffer().write(body))
            }
        }
        val url = server.url("/video.m3u8").toString()
        preloader.preload(listOf(url))
        awaitCondition { paths.contains("/segment-5.m4s") && preloader.activeTaskCount == 0 }
        assertTrue(paths.containsAll(listOf("/video.m3u8", "/init.mp4", "/segment-0.m4s")))
        assertEquals(0, preloader.failureCount)
        assertEquals(bodies.getValue("/init.mp4").size.toLong(), cache.getCachedByteCount(server.url("/init.mp4").toString()))
        assertTrue(cache.getCachedByteCount(url) > 0)
    }

    @Test fun liveHlsPreloadDoesNotCacheAChangingManifestOrRequestItsSegments() {
        val playlist = "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\nsegment.ts\n"
        server.enqueue(MockResponse().setBody(playlist))
        val url = server.url("/live.m3u8").toString()
        preloader.preload(listOf(url))
        assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        awaitCondition { preloader.activeTaskCount == 0 }
        assertEquals(1, server.requestCount)
        assertEquals(0L, cache.sizeBytes)
        assertEquals(0, preloader.failureCount)
    }

    @Test fun redirectedMasterPreloadsOneVariantAndDefaultAudioWithResolvedCacheUris() {
        val master = """#EXTM3U
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio",NAME="Default",DEFAULT=YES,URI="audio.m3u8"
#EXT-X-STREAM-INF:BANDWIDTH=100000,AUDIO="audio"
low.m3u8
#EXT-X-STREAM-INF:BANDWIDTH=900000,AUDIO="audio"
high.m3u8
"""
        val resources = mapOf("/folder/master.m3u8" to master.toByteArray(),
            "/folder/low.m3u8" to vod("video.ts").toByteArray(), "/folder/audio.m3u8" to vod("audio.aac").toByteArray(),
            "/folder/video.ts" to ByteArray(4096) { 11 }, "/folder/audio.aac" to ByteArray(512) { 22 })
        val requests = installHlsResources(resources, mapOf("/entry.m3u8" to "/folder/master.m3u8"))
        val url = server.url("/entry.m3u8").toString()
        preloader.preload(listOf(url))
        awaitCondition { cache.getCachedByteCount(server.url("/folder/audio.aac").toString()) == 512L && preloader.activeTaskCount == 0 }
        assertEquals(0, preloader.failureCount)
        assertFalse(requests.any { it.requestUrl!!.encodedPath == "/folder/high.m3u8" })
        assertEquals(4096L, cache.getCachedByteCount(server.url("/folder/video.ts").toString()))
        server.shutdown()
        val source = cache.createDataSourceFactory().createDataSource()
        try {
            source.open(DataSpec.Builder().setUri(url).build())
            assertEquals(server.url("/folder/master.m3u8").toString(), source.uri.toString())
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(1024)
            while (true) { val count = source.read(buffer, 0, buffer.size); if (count == C.RESULT_END_OF_INPUT) break; output.write(buffer, 0, count) }
            assertEquals(master, output.toString("UTF-8"))
        } finally { source.close() }
    }

    @Test fun hlsByteRangesAndSharedInitializationAreCachedAtTheirOriginalOffsets() {
        val playlist = """#EXTM3U
#EXT-X-VERSION:7
#EXT-X-TARGETDURATION:4
#EXT-X-MAP:URI="packed.bin",BYTERANGE="4@0"
#EXTINF:4,
#EXT-X-BYTERANGE:5@4
packed.bin
#EXTINF:4,
#EXT-X-BYTERANGE:6
packed.bin
#EXT-X-ENDLIST
"""
        val bytes = ByteArray(100) { it.toByte() }
        val requests = installHlsResources(mapOf("/range.m3u8" to playlist.toByteArray(), "/packed.bin" to bytes))
        val resourceUrl = server.url("/packed.bin").toString()
        preloader.preload(listOf(server.url("/range.m3u8").toString()))
        awaitCondition { preloader.activeTaskCount == 0 && cache.getCachedByteCount(resourceUrl) == 15L }
        assertEquals(listOf("bytes=0-3", "bytes=4-8", "bytes=9-14"),
            requests.filter { it.requestUrl!!.encodedPath == "/packed.bin" }.map { it.getHeader("Range") })
        assertEquals(0, preloader.failureCount)
        server.shutdown()
        val source = cache.createDataSourceFactory().createDataSource()
        try {
            source.open(DataSpec.Builder().setUri(resourceUrl).setPosition(4).setLength(11).build())
            val buffer = ByteArray(11)
            var offset = 0
            while (offset < buffer.size) { val count = source.read(buffer, offset, buffer.size - offset); assertTrue(count > 0); offset += count }
            assertArrayEquals(bytes.copyOfRange(4, 15), buffer)
        } finally { source.close() }
    }

    @Test fun hlsManifestAndAllSegmentsShareTheConfiguredPreloadBudget() {
        val budget = preloader.config.maxPreloadBytes
        val playlist = vod("large.ts")
        val requests = installHlsResources(mapOf("/large.m3u8" to playlist.toByteArray(), "/large.ts" to ByteArray((budget + 512L * 1024L).toInt()) { 7 }))
        preloader.preload(listOf(server.url("/large.m3u8").toString()))
        awaitCondition { cache.sizeBytes == budget && preloader.activeTaskCount == 0 }
        val expectedSegmentSize = budget - playlist.toByteArray().size
        assertEquals(expectedSegmentSize, cache.getCachedByteCount(server.url("/large.ts").toString()))
        assertEquals("bytes=0-${expectedSegmentSize - 1}", requests.last().getHeader("Range"))
        assertEquals(0, preloader.failureCount)
    }

    @Test fun cancelledHlsSegmentReadReleasesItsSpanAndCanBePreloadedAgain() {
        val bytes = ByteArray(65_536) { 17 }
        val requests = installHlsResources(mapOf("/cancel.m3u8" to vod("slow.ts").toByteArray(), "/slow.ts" to bytes), slowPath = "/slow.ts")
        val url = server.url("/cancel.m3u8").toString()
        preloader.preload(listOf(url))
        awaitCondition { requests.any { it.requestUrl!!.encodedPath == "/slow.ts" } }
        preloader.cancel()
        awaitCondition { preloader.activeTaskCount == 0 }
        assertEquals(0, preloader.failureCount)
        installHlsResources(mapOf("/cancel.m3u8" to vod("slow.ts").toByteArray(), "/slow.ts" to bytes))
        preloader.preload(listOf(url))
        awaitCondition { preloader.activeTaskCount == 0 && cache.getCachedByteCount(server.url("/slow.ts").toString()) == bytes.size.toLong() }
        assertEquals(0, preloader.failureCount)
    }

    @Test fun oversizedOrMalformedHlsManifestCannotStartUnboundedResourceLoading() {
        val oversized = "#EXTM3U\n" + "#".repeat(256 * 1024)
        val requests = installHlsResources(mapOf("/oversized.m3u8" to oversized.toByteArray(), "/invalid.m3u8" to "not a playlist".toByteArray()))
        preloader.preload(listOf(server.url("/oversized.m3u8").toString(), server.url("/invalid.m3u8").toString()))
        awaitCondition { preloader.failureCount == 2 && preloader.activeTaskCount == 0 }
        assertEquals(2, requests.size)
        assertEquals(0L, cache.sizeBytes)
    }

    @Test fun invalidEncryptionKeyOrNonHttpSegmentStopsBeforeFetchingMedia() {
        val encrypted = vod("never.ts").replace("#EXTINF:", "#EXT-X-KEY:METHOD=AES-128,URI=\"bad.key\",IV=0x1\n#EXTINF:")
        val requests = installHlsResources(mapOf("/encrypted.m3u8" to encrypted.toByteArray(),
            "/bad.key" to ByteArray(32), "/unsafe.m3u8" to vod("file:///private/invalid.ts").toByteArray()))
        preloader.preload(listOf(server.url("/encrypted.m3u8").toString(), server.url("/unsafe.m3u8").toString()))
        awaitCondition { preloader.failureCount == 2 && preloader.activeTaskCount == 0 }
        assertFalse(requests.any { it.requestUrl!!.encodedPath.endsWith(".ts") })
        assertEquals(0L, cache.getCachedByteCount(server.url("/bad.key").toString()))
    }

    @Test fun drmMediaPlaylistDoesNotPrefetchLicenseOrEncryptedSegments() {
        val playlist = vod("never.ts").replace("#EXTINF:",
            "#EXT-X-KEY:METHOD=SAMPLE-AES-CENC,URI=\"data:text/plain;base64,AAAA\",KEYFORMAT=\"urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed\"\n#EXTINF:")
        val requests = installHlsResources(mapOf("/drm.m3u8" to playlist.toByteArray()))
        preloader.preload(listOf(server.url("/drm.m3u8").toString()))
        awaitCondition { requests.isNotEmpty() && preloader.activeTaskCount == 0 }
        assertEquals(1, requests.size)
        assertEquals(0L, cache.sizeBytes)
        assertEquals(0, preloader.failureCount)
    }

    @Test fun extensionlessHlsPreloadRecognizesContentTypeAndWarmsSegments() {
        assertExtensionlessHlsPreloads("application/vnd.apple.mpegurl; charset=UTF-8")
    }

    @Test fun extensionlessHlsPreloadRecognizesPlaylistBodyWithoutHelpfulContentType() {
        assertExtensionlessHlsPreloads("application/octet-stream")
    }

    @Test fun extensionlessProgressiveProbeAndPayloadShareTheConfiguredBudget() {
        val budget = preloader.config.maxPreloadBytes
        val bytes = ByteArray((budget + 512L * 1024L).toInt()) { 17 }
        val requests = installHlsResources(mapOf("/opaque" to bytes))
        val url = server.url("/opaque").toString()
        preloader.preload(listOf(url))
        awaitCondition { requests.size >= 2 && preloader.activeTaskCount == 0 }
        assertEquals(listOf("bytes=0-1023", "bytes=0-${budget - 1025}"), requests.map { it.getHeader("Range") })
        assertEquals(budget - 1024, cache.getCachedByteCount(url))
        assertEquals(0, preloader.failureCount)
    }

    @Test fun extensionlessRedirectKeepsRelativeSegmentsAndResolvedCacheUri() {
        val playlist = vod("segment")
        val requests = installHlsResources(mapOf("/folder/watch" to playlist.toByteArray(), "/folder/segment" to ByteArray(512) { 23 }),
            mapOf("/entry" to "/folder/watch"))
        val url = server.url("/entry").toString()
        preloader.preload(listOf(url))
        awaitCondition { requests.any { it.requestUrl!!.encodedPath == "/folder/segment" } && preloader.activeTaskCount == 0 }
        assertEquals(512L, cache.getCachedByteCount(server.url("/folder/segment").toString()))
        assertEquals(0, preloader.failureCount)
        server.shutdown()
        val source = cache.createDataSourceFactory().createDataSource()
        try {
            source.open(DataSpec.Builder().setUri(url).build())
            assertEquals(server.url("/folder/watch").toString(), source.uri.toString())
        } finally { source.close() }
    }

    @Test fun extensionlessLiveAndDrmPlaylistsDoNotPopulateThePayloadCache() {
        val live = vod("never.ts").replace("#EXT-X-ENDLIST\n", "")
        val drm = vod("never.ts").replace("#EXTINF:",
            "#EXT-X-KEY:METHOD=SAMPLE-AES-CENC,URI=\"data:text/plain;base64,AAAA\",KEYFORMAT=\"urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed\"\n#EXTINF:")
        val requests = installHlsResources(mapOf("/live" to live.toByteArray(), "/drm" to drm.toByteArray()))
        preloader.preload(listOf(server.url("/live").toString(), server.url("/drm").toString()))
        awaitCondition { requests.size >= 4 && preloader.activeTaskCount == 0 }
        assertFalse(requests.any { it.requestUrl!!.encodedPath == "/never.ts" })
        assertEquals(0L, cache.sizeBytes)
        assertEquals(0, preloader.failureCount)
    }

    @Test fun cancellingAnExtensionlessTypeProbeDoesNotRecordAFalseFailure() {
        val requests = java.util.concurrent.atomic.AtomicInteger()
        val bytes = ByteArray(4096) { 19 }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = MockResponse().setBody(Buffer().write(bytes)).apply {
                if (requests.incrementAndGet() == 1) throttleBody(64, 100, TimeUnit.MILLISECONDS)
            }
        }
        val url = server.url("/slow").toString()
        preloader.preload(listOf(url))
        awaitCondition { requests.get() == 1 && preloader.activeTaskCount == 1 }
        preloader.cancel()
        awaitCondition { preloader.activeTaskCount == 0 }
        assertEquals(0, preloader.failureCount)
        assertEquals(0L, cache.getCachedByteCount(url))
        preloader.preload(listOf(url))
        awaitCondition { cache.getCachedByteCount(url) == bytes.size.toLong() && preloader.activeTaskCount == 0 }
        assertEquals(0, preloader.failureCount)
    }

    private fun assertExtensionlessHlsPreloads(contentType: String) {
        val playlist = vod("chunk")
        val segmentUrl = server.url("/chunk").toString()
        val paths = java.util.concurrent.CopyOnWriteArrayList<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                paths += request.requestUrl!!.encodedPath
                return when (request.requestUrl!!.encodedPath) {
                    "/watch" -> MockResponse().setHeader("Content-Type", contentType).setBody(playlist)
                    "/chunk" -> MockResponse().setBody(Buffer().write(ByteArray(4096) { 21 }))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        preloader.preload(listOf(server.url("/watch?token=synthetic").toString()))
        awaitCondition { paths.isNotEmpty() && preloader.activeTaskCount == 0 }
        assertEquals("Extensionless playlists must warm their media, not only the manifest", 4096L, cache.getCachedByteCount(segmentUrl))
        assertEquals(0, preloader.failureCount)
    }

    private fun vod(segment: String) = "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\n$segment\n#EXT-X-ENDLIST\n"

    private fun installHlsResources(resources: Map<String, ByteArray>, redirects: Map<String, String> = emptyMap(), slowPath: String? = null): java.util.concurrent.CopyOnWriteArrayList<RecordedRequest> {
        val requests = java.util.concurrent.CopyOnWriteArrayList<RecordedRequest>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                val path = request.requestUrl!!.encodedPath
                redirects[path]?.let { return MockResponse().setResponseCode(302).setHeader("Location", it) }
                val bytes = resources[path] ?: return MockResponse().setResponseCode(404)
                val range = request.getHeader("Range")?.removePrefix("bytes=")?.split('-')
                val start = range?.firstOrNull()?.toIntOrNull() ?: 0
                if (start >= bytes.size) return MockResponse().setResponseCode(416).setHeader("Content-Range", "bytes */${bytes.size}")
                val end = minOf(range?.getOrNull(1)?.toIntOrNull() ?: bytes.lastIndex, bytes.lastIndex)
                return MockResponse().setResponseCode(if (range == null) 200 else 206)
                    .apply { if (range != null) setHeader("Content-Range", "bytes $start-$end/${bytes.size}") }
                    .setBody(Buffer().write(bytes, start, end - start + 1))
                    .apply { if (path == slowPath) throttleBody(1024, 50, TimeUnit.MILLISECONDS) }
            }
        }
        return requests
    }

    private fun awaitCondition(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
        while (!condition() && System.nanoTime() < deadline) Thread.sleep(20)
        assertTrue("Media worker did not reach the expected state", condition())
    }
}
