package com.github.mytv.dv

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheWriter
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.mytv.dv.playback.MediaCache
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress

@UnstableApi
@RunWith(AndroidJUnit4::class)
class MediaCacheAndroidTest {
    private companion object {
        const val TEST_CACHE_CAPACITY_BYTES = 200L * 1024 * 1024
    }

    @Test fun realCapacityEvictsColdSpansKeepsRecentlyReadMediaAndRefetchesEvictedBytes() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directory = File(context.cacheDir, "eviction-${System.nanoTime()}")
        val cache = MediaCache(context, directory, maxCacheBytes = TEST_CACHE_CAPACITY_BYTES)
        val bytes = ByteArray(2 * 1024 * 1024) { (it % 251).toByte() }
        val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) =
                    MockResponse().setBody(Buffer().write(bytes))
            }
            start(InetAddress.getByName("127.0.0.1"), 0)
        }
        fun url(index: Int) = server.url("/media-$index.mp4").toString()
        fun cacheMedia(index: Int) {
            CacheWriter(cache.createDataSourceFactory().createDataSource(),
                DataSpec.Builder().setUri(url(index)).build(), null, null).cache()
            assertTrue(cache.sizeBytes <= TEST_CACHE_CAPACITY_BYTES)
        }
        fun readAndCheck(index: Int) {
            val source = cache.createDataSourceFactory().createDataSource()
            try {
                source.open(DataSpec.Builder().setUri(url(index)).build())
                val buffer = ByteArray(8192)
                var offset = 0
                while (true) {
                    val count = source.read(buffer, 0, buffer.size)
                    if (count == C.RESULT_END_OF_INPUT) break
                    for (position in 0 until count) {
                        if (buffer[position] != bytes[offset + position]) fail("Corrupt cached byte at ${offset + position}")
                    }
                    offset += count
                }
                assertEquals(bytes.size, offset)
            } finally { source.close() }
        }
        try {
            // Use a fixed capacity so eviction coverage does not depend on device memory tiering.
            repeat(100, ::cacheMedia)
            assertEquals(TEST_CACHE_CAPACITY_BYTES, cache.sizeBytes)
            val beforeTouch = server.requestCount
            readAndCheck(0)
            assertEquals("Touching a complete cached resource must not use the network", beforeTouch, server.requestCount)
            for (index in 100..104) cacheMedia(index)
            assertEquals(bytes.size.toLong(), cache.getCachedByteCount(url(0)))
            assertEquals(0L, cache.getCachedByteCount(url(1)))
            assertEquals(bytes.size.toLong(), cache.getCachedByteCount(url(104)))
            assertEquals(TEST_CACHE_CAPACITY_BYTES, cache.sizeBytes)
            val beforeReload = server.requestCount
            readAndCheck(1)
            assertEquals(beforeReload + 1, server.requestCount)
            assertEquals(bytes.size.toLong(), cache.getCachedByteCount(url(1)))
            assertTrue(cache.sizeBytes <= TEST_CACHE_CAPACITY_BYTES)
        } finally {
            server.shutdown()
            cache.close()
            directory.deleteRecursively()
        }
    }
}
