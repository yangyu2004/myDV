package com.github.mytv.dv.playback

import android.net.TestUri
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.InterruptedIOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@UnstableApi
class OkHttpStreamingDataSourceTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun http416AtExactDocumentSizeClosesResponseAndReturnsZeroBytes() {
        server.enqueue(
            MockResponse()
                .setResponseCode(416)
                .addHeader("Content-Range", "bytes */100")
                .setBody("out-of-range"),
        )
        val source = OkHttpStreamingDataSource(
            client = OkHttpClient(),
            cookieProvider = { "sessionid=should-not-leak-over-http" },
            uriParser = ::jvmStubUri,
        )
        val spec = DataSpec.Builder()
            .setUri(jvmStubUri(server.url("/video.mp4").toString()))
            .setPosition(100L)
            .setLength(64L)
            .build()

        val bytesToRead = source.open(spec)
        assertEquals(0L, bytesToRead)
        val buffer = ByteArray(16)
        assertEquals(C.RESULT_END_OF_INPUT, source.read(buffer, 0, buffer.size))
        source.close()

        val recorded = server.takeRequest(2, TimeUnit.SECONDS)
        assertNull("Plaintext HTTP request must never carry account cookies", recorded?.getHeader("Cookie"))
    }

    @Test
    fun trustedDomainMatcherRejectsLookalikeHosts() {
        assertTrue(OkHttpStreamingDataSource.isTrustedDouyinHost("v26-web.douyinvod.com"))
        assertTrue(OkHttpStreamingDataSource.isTrustedDouyinHost("www.douyin.com"))
        assertFalse(OkHttpStreamingDataSource.isTrustedDouyinHost("evil-douyin.com"))
        assertFalse(OkHttpStreamingDataSource.isTrustedDouyinHost("douyin.com.evil.example"))
        assertFalse(OkHttpStreamingDataSource.isTrustedDouyinHost(null))
    }

    @Test
    fun repeatedOpenClosesPreviousConnectionCleanly() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("first-stream-body"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("second"))
        val source = OkHttpStreamingDataSource(
            client = OkHttpClient(),
            uriParser = ::jvmStubUri,
        )

        source.open(DataSpec(jvmStubUri(server.url("/one.mp4").toString())))
        val secondLength = source.open(DataSpec(jvmStubUri(server.url("/two.mp4").toString())))
        assertEquals(6L, secondLength)
        val buf = ByteArray(16)
        val read = source.read(buf, 0, buf.size)
        assertEquals("second", String(buf, 0, read))
        source.close()
    }

    @Test
    fun interruptedOpenThrowsInterruptedIoException() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeadersDelay(5, TimeUnit.SECONDS)
                .setBody("delayed"),
        )
        val source = OkHttpStreamingDataSource(
            client = OkHttpClient(),
            uriParser = ::jvmStubUri,
        )
        val failureRef = AtomicReference<Throwable?>(null)
        val finished = CountDownLatch(1)

        val worker = Thread {
            try {
                source.open(DataSpec(jvmStubUri(server.url("/slow.mp4").toString())))
                fail("Expected interruption exception")
            } catch (t: Throwable) {
                failureRef.set(t)
            } finally {
                source.close()
                finished.countDown()
            }
        }
        worker.start()
        Thread.sleep(100)
        worker.interrupt()
        OkHttpStreamingDataSource.cancelCallsForThread(worker)

        assertTrue("Worker thread must exit promptly on interrupt", finished.await(3, TimeUnit.SECONDS))
        val failure = failureRef.get()
        assertTrue(
            "Expected HttpDataSourceException caused by interruption, got $failure",
            failure is HttpDataSource.HttpDataSourceException &&
                (failure.cause is InterruptedIOException || failure.message?.contains("interrupt", ignoreCase = true) == true),
        )
    }

    private fun jvmStubUri(raw: String): Uri = TestUri(raw)
}
