package com.github.mytv.dv.domain.update

import com.github.mytv.dv.data.ReleaseRepository
import com.github.mytv.dv.network.ApiException
import com.github.mytv.dv.network.HttpTransport
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.*
import kotlin.test.*
import org.junit.After
import org.junit.Before

class ReleaseRepositoryTest {
    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient
    private lateinit var repository: ReleaseRepository
    @Before fun setUp() {
        server = MockWebServer().apply { start() }
        client = OkHttpClient()
        repository = ReleaseRepository(HttpTransport(client), server.url("/"))
    }
    @After fun close() {
        client.dispatcher.cancelAll(); client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown()
        server.shutdown()
    }
    private fun release(url: String = "https://github.com/yangyu2004/myDV/releases/tag/v1.0.5-mod2", extra: String = "") =
        """{"tag_name":"v1.0.5-mod2","html_url":"$url","name":"旧版发布","body":"更新说明"$extra}"""

    @Test fun `release lookup is anonymous and does not treat old release as installable update`() = runBlocking {
        server.enqueue(MockResponse().setBody(release()))
        val result = repository.fetchLatestRelease()!!
        assertEquals("v1.0.5-mod2", result.tagName)
        assertEquals("更新说明", result.notes)
        val request = server.takeRequest()
        assertEquals("/repos/yangyu2004/myDV/releases/latest", request.path)
        assertNull(request.getHeader("Cookie")); assertNull(request.getHeader("Authorization"))
        assertEquals("2022-11-28", request.getHeader("X-GitHub-Api-Version"))
    }
    @Test fun `no release and service errors remain distinct`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        assertNull(repository.fetchLatestRelease())
        server.enqueue(MockResponse().setResponseCode(403).setBody("private server diagnostics"))
        assertEquals(403, assertFailsWith<ApiException.Http> { repository.fetchLatestRelease() }.statusCode)
    }
    @Test fun `external credentials and mismatched tag links are rejected`() = runBlocking {
        for (url in listOf("https://example.test/releases/tag/v1.0.5-mod2",
            "https://github.com/another/project/releases/tag/v1.0.5-mod2",
            "https://name:secret@github.com/yangyu2004/myDV/releases/tag/v1.0.5-mod2",
            "https://github.com/yangyu2004/myDV/releases/tag/wrong")) {
            server.enqueue(MockResponse().setBody(release(url)))
            assertFailsWith<ApiException.InvalidResponse> { repository.fetchLatestRelease() }
        }
    }
    @Test fun `draft malformed and oversized responses are rejected`() = runBlocking {
        for (body in listOf(release(extra = ",\"draft\":true"), release(extra = ",\"prerelease\":true"), "{}", "x".repeat(1024 * 1024 + 1))) {
            server.enqueue(MockResponse().setBody(body))
            assertFailsWith<ApiException.InvalidResponse> { repository.fetchLatestRelease() }
        }
    }
    @Test fun `redirect is not followed and cancellation ends request`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", server.url("/redirect")))
        assertEquals(302, assertFailsWith<ApiException.Http> { repository.fetchLatestRelease() }.statusCode)
        server.takeRequest()
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val job = launch(Dispatchers.IO) { repository.fetchLatestRelease() }
        assertNotNull(server.takeRequest(3, java.util.concurrent.TimeUnit.SECONDS))
        withTimeout(3000) { job.cancelAndJoin() }
        assertTrue(job.isCancelled)
        assertEquals(2, server.requestCount)
    }

    @Test fun `https redirect is safely followed while https to http downgrade is rejected`(): Unit = runBlocking {
        val visited = mutableListOf<String>()
        val httpsClient = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            visited += req.url.toString()
            when (req.url.encodedPath) {
                "/repos/yangyu2004/myDV/releases/latest" -> Response.Builder()
                    .request(req).protocol(Protocol.HTTP_1_1).code(307).message("Temporary Redirect")
                    .header("Location", "https://api.github.com/repositories/1/releases/latest")
                    .body("".toResponseBody(null)).build()
                "/repositories/1/releases/latest" -> Response.Builder()
                    .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(release().toResponseBody(null)).build()
                else -> error("Unexpected path: ${req.url}")
            }
        }.build()
        try {
            val httpsRepo = ReleaseRepository(HttpTransport(httpsClient, allowHttpsRedirects = true))
            assertEquals("v1.0.5-mod2", httpsRepo.fetchLatestRelease()!!.tagName)
            assertEquals(2, visited.size)
        } finally {
            httpsClient.dispatcher.executorService.shutdown()
        }

        val downgradeClient = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder()
                .request(chain.request()).protocol(Protocol.HTTP_1_1).code(302).message("Found")
                .header("Location", "http://api.github.com/repositories/1/releases/latest")
                .body("".toResponseBody(null)).build()
        }.build()
        try {
            val downgradeRepo = ReleaseRepository(HttpTransport(downgradeClient, allowHttpsRedirects = true))
            assertFailsWith<ApiException.InvalidResponse> { downgradeRepo.fetchLatestRelease() }
            Unit
        } finally {
            downgradeClient.dispatcher.executorService.shutdown()
        }
    }
}
