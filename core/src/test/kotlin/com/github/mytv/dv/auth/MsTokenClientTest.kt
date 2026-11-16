package com.github.mytv.dv.auth

import com.github.mytv.dv.network.HttpTransport
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import kotlin.test.*

class MsTokenClientTest {
    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient

    @Before fun setUp() {
        server = MockWebServer().apply { start() }
        client = OkHttpClient()
    }

    @After fun tearDown() {
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
        server.shutdown()
    }

    @Test fun `fetchLiveMsToken sends mssdk payload and accepts 120 or 128 char token while skipping short ones`() = runBlocking<Unit> {
        val valid120 = "A".repeat(120)
        server.enqueue(
            MockResponse()
                .addHeader("Set-Cookie", "msToken=short_ignored; Path=/")
                .addHeader("Set-Cookie", "msToken=$valid120; Path=/; Secure")
                .setBody("{}"),
        )

        val msTokenClient = MsTokenClient(
            transport = HttpTransport(client),
            reportUrl = server.url("/web/report"),
            nowSeconds = { 1700000123L },
            generateFallbackToken = { "fallback==" },
        )

        val token = msTokenClient.fetchLiveMsToken()
        assertEquals(valid120, token)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/web/report", request.requestUrl!!.encodedPath)
        assertTrue(request.getHeader("Content-Type").orEmpty().startsWith("application/json"))
        val json = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
        assertEquals(538969122, json["magic"]?.jsonPrimitive?.intOrNull)
        assertEquals(1, json["version"]?.jsonPrimitive?.intOrNull)
        assertEquals(8, json["dataType"]?.jsonPrimitive?.intOrNull)
        assertTrue(json["strData"]?.jsonPrimitive?.content.orEmpty().length > 100)
        assertEquals(1700000123L, json["tspFromClient"]?.jsonPrimitive?.content?.toLong())
    }

    @Test fun `fetchOrGenerate falls back to 128 char == token when report fails`() = runBlocking<Unit> {
        server.enqueue(MockResponse().setResponseCode(502))
        val msTokenClient = MsTokenClient(
            transport = HttpTransport(client),
            reportUrl = server.url("/web/report"),
        )

        assertNull(msTokenClient.fetchLiveMsToken())
        server.enqueue(MockResponse().setResponseCode(500))
        val fallback = msTokenClient.fetchOrGenerate()
        assertEquals(128, fallback.length)
        assertTrue(fallback.endsWith("=="))
        assertTrue(fallback.dropLast(2).all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' })
    }
}
