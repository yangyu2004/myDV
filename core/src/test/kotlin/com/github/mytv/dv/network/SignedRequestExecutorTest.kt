package com.github.mytv.dv.network

import kotlinx.coroutines.*
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Before
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.*

class SignedRequestExecutorTest {
    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient
    private lateinit var executor: SignedRequestExecutor
    private val canceled = CountDownLatch(1)

    @Before fun startServer() {
        server = MockWebServer().apply { start() }
        client = OkHttpClient.Builder().eventListener(object : EventListener() {
            override fun canceled(call: Call) { canceled.countDown() }
        }).build()
        executor = SignedRequestExecutor(client)
    }

    @After fun stopServer() {
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
        server.shutdown()
    }

    private fun request() = Request.Builder().url(server.url("/test")).build()

    @Test fun `short json response completes without waiting for size limit`() = runBlocking<Unit> {
        server.enqueue(MockResponse().setBody("""{"status_code":0,"aweme_list":[]}"""))
        val result = withTimeout(3000) { executor.execute(request()) }
        assertTrue(result.containsKey("aweme_list"))
    }

    @Test fun `http login required and business failures retain only safe status`() = runBlocking<Unit> {
        server.enqueue(MockResponse().setResponseCode(403).setBody("synthetic-secret"))
        val http = assertFailsWith<ApiException.Http> { executor.execute(request()) }
        assertEquals(403, http.statusCode)
        assertFalse(http.toString().contains("synthetic-secret"))
        server.enqueue(MockResponse().setBody("""{"status_code":8,"message":"synthetic-secret"}"""))
        val loginRequired = assertFailsWith<ApiException.LoginRequired> { executor.execute(request()) }
        assertFalse(loginRequired.toString().contains("synthetic-secret"))
        server.enqueue(MockResponse().setBody("""{"status_code":2154,"message":"synthetic-secret"}"""))
        assertEquals(2154, assertFailsWith<ApiException.Business> { executor.execute(request()) }.statusCode)
    }

    @Test fun `response set cookie rotates request factory session tokens`() = runBlocking<Unit> {
        val factory = DouyinRequestFactory(RequestSigner { _, _ -> "sig" }, server.url("/"))
        val rotatingExecutor = SignedRequestExecutor(client, onResponseCookies = factory::absorbResponseCookies)
        val baseCookie = com.github.mytv.dv.auth.SessionCookie.parse("sessionid=synthetic; msToken=initial")

        server.enqueue(
            MockResponse()
                .addHeader("Set-Cookie", "msToken=rotated-token; Path=/")
                .addHeader("Set-Cookie", "odin_tt=rotated-odin; Path=/")
                .setBody("""{"status_code":0}"""),
        )
        rotatingExecutor.execute(factory.createGetRequest("/aweme/v1/web/tab/feed/", emptyMap(), baseCookie))
        val firstReq = server.takeRequest()
        assertEquals("initial", firstReq.requestUrl!!.queryParameter("msToken"))

        server.enqueue(MockResponse().setBody("""{"status_code":0}"""))
        rotatingExecutor.execute(factory.createGetRequest("/aweme/v1/web/tab/feed/", emptyMap(), baseCookie))
        val secondReq = server.takeRequest()
        assertEquals("rotated-token", secondReq.requestUrl!!.queryParameter("msToken"))
        assertTrue(secondReq.getHeader("Cookie")!!.contains("msToken=rotated-token"))
        assertTrue(secondReq.getHeader("Cookie")!!.contains("odin_tt=rotated-odin"))
    }

    @Test fun `malformed and missing status responses are rejected`() = runBlocking<Unit> {
        listOf("not json", "[]", "{}", "{\"status_code\":null}", "{\"status_code\":{}}", "{\"status_code\":0.5}").forEach {
            server.enqueue(MockResponse().setBody(it))
            assertFailsWith<ApiException.InvalidResponse> { executor.execute(request()) }
        }
    }

    @Test fun `large live feed succeeds while oversized body above 16MB is rejected`() = runBlocking<Unit> {
        val fiveMegabytesJson = """{"status_code":0,"pad":"${"a".repeat(5 * 1024 * 1024)}"}"""
        server.enqueue(MockResponse().setBody(fiveMegabytesJson))
        val largeResult = executor.execute(request())
        assertTrue(largeResult.containsKey("pad"))

        server.enqueue(MockResponse().setBody("x".repeat(HttpTransport.DEFAULT_MAX_BODY_BYTES.toInt() + 1)))
        assertFailsWith<ApiException.InvalidResponse> { executor.execute(request()) }
    }

    @Test fun `empty 200 body retries with freshly built request up to bounded limit`() = runBlocking<Unit> {
        val fastExecutor = SignedRequestExecutor(client, emptyBodyRetryDelayMillis = 0L)
        var builtCount = 0
        server.enqueue(MockResponse().setResponseCode(200).setBody(""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("   "))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status_code":0,"recovered":true}"""))

        val recovered = fastExecutor.execute(maxEmptyBodyRetries = 3) {
            builtCount++
            Request.Builder().url(server.url("/test?attempt=$builtCount")).build()
        }
        assertEquals(3, builtCount)
        assertTrue(recovered.containsKey("recovered"))
        assertEquals("1", server.takeRequest().requestUrl!!.queryParameter("attempt"))
        assertEquals("2", server.takeRequest().requestUrl!!.queryParameter("attempt"))
        assertEquals("3", server.takeRequest().requestUrl!!.queryParameter("attempt"))

        repeat(3) { server.enqueue(MockResponse().setResponseCode(200).setBody("")) }
        assertFailsWith<ApiException.InvalidResponse> {
            fastExecutor.execute(maxEmptyBodyRetries = 2) { request() }
        }
    }

    @Test fun `coroutine cancellation cancels the underlying call`() = runBlocking<Unit> {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val job = launch(Dispatchers.IO) { executor.execute(request()) }
        assertNotNull(withContext(Dispatchers.IO) { server.takeRequest(3, TimeUnit.SECONDS) })
        job.cancelAndJoin()
        assertTrue(canceled.await(3, TimeUnit.SECONDS))
    }

    @Test fun `streaming execution decodes 5MB unknown payload accepts exact 16MB and rejects above 16MB`() = runBlocking<Unit> {
        val fiveMegabytesJson = """{"status_code":0,"pad":"${"a".repeat(5 * 1024 * 1024)}","aweme_list":[{"aweme_id":"v1"}]}"""
        server.enqueue(MockResponse().setBody(fiveMegabytesJson))
        val parsed = executor.executeStreaming(
            com.github.mytv.dv.network.dto.StreamingFeedJsonParser::parseRecommendations,
            { it.statusCode },
        ) { request() }
        assertEquals("v1", parsed.videos?.singleOrNull()?.videoId)

        val prefix = """{"status_code":0,"pad":""""
        val suffix = """","aweme_list":[]}"""
        val exactLen = HttpTransport.DEFAULT_MAX_BODY_BYTES.toInt()
        val exact16Mb = prefix + "b".repeat(exactLen - prefix.length - suffix.length) + suffix
        assertEquals(exactLen, exact16Mb.toByteArray(Charsets.UTF_8).size)
        server.enqueue(MockResponse().setBody(exact16Mb))
        val exactParsed = executor.executeStreaming(
            com.github.mytv.dv.network.dto.StreamingFeedJsonParser::parseRecommendations,
            { it.statusCode },
            maxEmptyBodyRetries = 0,
        ) { request() }
        assertEquals(0, exactParsed.statusCode)

        server.enqueue(MockResponse().setBody("x".repeat(exactLen + 1)))
        assertFailsWith<ApiException.InvalidResponse> {
            executor.executeStreaming(
                com.github.mytv.dv.network.dto.StreamingFeedJsonParser::parseRecommendations,
                { it.statusCode },
                maxEmptyBodyRetries = 0,
            ) { request() }
        }
    }

    @Test fun `streaming execution retries blank or BOM whitespace 200 body and validates status code`() = runBlocking<Unit> {
        val fastExecutor = SignedRequestExecutor(client, emptyBodyRetryDelayMillis = 0L)
        var builtCount = 0
        server.enqueue(MockResponse().setResponseCode(200).setBody(""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("\uFEFF  \r\n\t "))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status_code":0,"aweme_list":[{"aweme_id":"ok"}]}"""))

        val recovered = fastExecutor.executeStreaming(
            com.github.mytv.dv.network.dto.StreamingFeedJsonParser::parseRecommendations,
            { it.statusCode },
            maxEmptyBodyRetries = 3,
        ) {
            builtCount++
            Request.Builder().url(server.url("/stream?attempt=$builtCount")).build()
        }
        assertEquals(3, builtCount)
        assertEquals("ok", recovered.videos?.singleOrNull()?.videoId)

        // Non-blank JSON starting with UTF-8 BOM remains rejected (matching Json.parseToJsonElement).
        server.enqueue(MockResponse().setBody("""\uFEFF{"status_code":0,"aweme_list":[]}""".replace("\\uFEFF", "\uFEFF")))
        assertFailsWith<ApiException.InvalidResponse> {
            fastExecutor.executeStreaming(
                com.github.mytv.dv.network.dto.StreamingFeedJsonParser::parseRecommendations,
                { it.statusCode },
                maxEmptyBodyRetries = 0,
            ) { request() }
        }

        // Duplicate status_code uses last-write-wins (matching JsonObject).
        server.enqueue(MockResponse().setBody("""{"status_code":8,"status_code":0,"aweme_list":[]}"""))
        assertEquals(
            0,
            fastExecutor.executeStreaming(
                com.github.mytv.dv.network.dto.StreamingFeedJsonParser::parseRecommendations,
                { it.statusCode },
                maxEmptyBodyRetries = 0,
            ) { request() }.statusCode,
        )
        server.enqueue(MockResponse().setBody("""{"status_code":0,"status_code":8,"aweme_list":[]}"""))
        assertFailsWith<ApiException.LoginRequired> {
            fastExecutor.executeStreaming(
                com.github.mytv.dv.network.dto.StreamingFeedJsonParser::parseRecommendations,
                { it.statusCode },
                maxEmptyBodyRetries = 0,
            ) { request() }
        }

        // String "0" matches original jsonPrimitive.intOrNull == 0.
        server.enqueue(MockResponse().setBody("""{"status_code":"0","aweme_list":[]}"""))
        assertEquals(
            0,
            fastExecutor.executeStreaming(
                com.github.mytv.dv.network.dto.StreamingFeedJsonParser::parseRecommendations,
                { it.statusCode },
                maxEmptyBodyRetries = 0,
            ) { request() }.statusCode,
        )

        listOf(
            "not json",
            "[]",
            "{}",
            """{"status_code":null}""",
            """{"status_code":{}}""",
            """{"status_code":[]}""",
            """{"status_code":0.5}""",
            """{"status_code":true}""",
            """{"status_code":false}""",
            """{"status_code":"bad"}""",
        ).forEach { body ->
            server.enqueue(MockResponse().setBody(body))
            assertFailsWith<ApiException.InvalidResponse> {
                fastExecutor.executeStreaming(
                    com.github.mytv.dv.network.dto.StreamingFeedJsonParser::parseRecommendations,
                    { it.statusCode },
                    maxEmptyBodyRetries = 0,
                ) { request() }
            }
        }

        // Non-zero status_code takes priority over malformed business payload fields (P1-2).
        server.enqueue(MockResponse().setBody("""{"status_code":8,"aweme_list":{}}"""))
        assertFailsWith<ApiException.LoginRequired> {
            fastExecutor.executeStreaming(
                com.github.mytv.dv.network.dto.StreamingFeedJsonParser::parseVideoPage,
                { it.statusCode },
                maxEmptyBodyRetries = 0,
            ) { request() }
        }
        server.enqueue(MockResponse().setBody("""{"status_code":2154,"data":"need login"}"""))
        assertEquals(
            2154,
            assertFailsWith<ApiException.Business> {
                fastExecutor.executeStreaming(
                    com.github.mytv.dv.network.dto.StreamingFeedJsonParser::parseSearchResults,
                    { it.statusCode },
                    maxEmptyBodyRetries = 0,
                ) { request() }
            }.statusCode,
        )
        server.enqueue(MockResponse().setBody("""{"status_code":8,"aweme_detail":[]}"""))
        assertFailsWith<ApiException.LoginRequired> {
            fastExecutor.executeStreaming(
                com.github.mytv.dv.network.dto.StreamingFeedJsonParser::parseVideoDetail,
                { it.statusCode },
                maxEmptyBodyRetries = 0,
            ) { request() }
        }
    }

    @Test fun `streaming execution rejects oversized blank body rotates cookies and maps disconnect to Network`() = runBlocking<Unit> {
        val factory = DouyinRequestFactory(RequestSigner { _, _ -> "sig" }, server.url("/"))
        val rotatingExecutor = SignedRequestExecutor(
            client,
            onResponseCookies = factory::absorbResponseCookies,
            emptyBodyRetryDelayMillis = 0L,
        )
        val baseCookie = com.github.mytv.dv.auth.SessionCookie.parse("sessionid=synthetic; msToken=init")

        server.enqueue(MockResponse().setBody(" ".repeat(HttpTransport.DEFAULT_MAX_BODY_BYTES.toInt() + 1)))
        assertFailsWith<ApiException.InvalidResponse> {
            rotatingExecutor.executeStreaming(
                com.github.mytv.dv.network.dto.StreamingFeedJsonParser::parseRecommendations,
                { it.statusCode },
                maxEmptyBodyRetries = 1,
            ) { request() }
        }

        server.enqueue(
            MockResponse()
                .addHeader("Set-Cookie", "msToken=stream-rotated; Path=/")
                .setBody("""{"status_code":0,"aweme_list":[]}"""),
        )
        rotatingExecutor.executeStreaming(
            com.github.mytv.dv.network.dto.StreamingFeedJsonParser::parseRecommendations,
            { it.statusCode },
        ) { factory.createGetRequest("/aweme/v1/web/tab/feed/", emptyMap(), baseCookie) }
        server.takeRequest()
        server.takeRequest()

        server.enqueue(MockResponse().setBody("""{"status_code":0,"aweme_list":[]}"""))
        rotatingExecutor.executeStreaming(
            com.github.mytv.dv.network.dto.StreamingFeedJsonParser::parseRecommendations,
            { it.statusCode },
        ) { factory.createGetRequest("/aweme/v1/web/tab/feed/", emptyMap(), baseCookie) }
        val rotatedReq = server.takeRequest()
        assertEquals("stream-rotated", rotatedReq.requestUrl!!.queryParameter("msToken"))

        server.enqueue(
            MockResponse()
                .setBody("""{"status_code":0,"aweme_list":[{"aweme_id":"partial""")
                .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY),
        )
        assertFailsWith<ApiException.Network> {
            rotatingExecutor.executeStreaming(
                com.github.mytv.dv.network.dto.StreamingFeedJsonParser::parseRecommendations,
                { it.statusCode },
                maxEmptyBodyRetries = 0,
            ) { request() }
        }
    }
}
