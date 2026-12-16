package com.github.mytv.dv.auth.pairing

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import java.net.Socket
import java.net.URI
import kotlin.test.*

class CookiePairingServerTest {
    private val client = OkHttpClient()
    private val servers = mutableListOf<CookiePairingServer>()
    @After fun close() = runBlocking<Unit> {
        servers.forEach { it.close() }
        client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown()
    }
    private suspend fun start(lifetime: Long = 300000): Pair<CookiePairingServer, PairingAddress> {
        val server = CookiePairingServer("127.0.0.1", lifetime).also(servers::add)
        return server to server.start()
    }
    private fun submit(
        address: PairingAddress,
        token: String = URI(address.url).fragment,
        cookie: String = "sessionid=synthetic",
        origin: String? = "http://${address.displayAddress}",
        hostHeader: String? = null,
    ): Response {
        val body = buildJsonObject { put("cookie", cookie); put("token", token) }.toString()
        val request = Request.Builder().url("http://${address.displayAddress}/api/submit")
            .post(body.toRequestBody("application/json".toMediaType()))
        origin?.let { request.header("Origin", it) }
        hostHeader?.let { request.header("Host", it) }
        return client.newCall(request.build()).execute()
    }

    @Test fun `paired submission delivers cookie and closes listener`() = runBlocking<Unit> {
        val (server, address) = start()
        submit(address).use { assertEquals(200, it.code) }
        assertEquals("synthetic", withTimeout(3000) { server.awaitCookie() }.getValue("sessionid"))
        withTimeout(3000) {
            while (runCatching { Socket("127.0.0.1", URI(address.url).port).use { } }.isSuccess) delay(20)
        }
        assertFalse(address.toString().contains(URI(address.url).fragment))
    }

    @Test fun `wrong token origin host and invalid cookie cannot consume session`() = runBlocking<Unit> {
        val (server, address) = start()
        submit(address, token = "wrong").use { assertEquals(403, it.code) }
        submit(address, origin = null).use { assertEquals(403, it.code) }
        submit(address, origin = "https://untrusted.example").use { assertEquals(403, it.code) }
        submit(address, hostHeader = "evil.example:80").use { assertEquals(403, it.code) }
        submit(address, cookie = "bad\r\nheader=1").use { assertEquals(400, it.code) }
        submit(address, cookie = "").use { assertEquals(400, it.code) }
        submit(address).use { assertEquals(200, it.code) }
        assertEquals("synthetic", server.awaitCookie().getValue("sessionid"))
    }

    @Test fun `browser document cookie with bare domain segment succeeds via submit`() = runBlocking<Unit> {
        val (server, address) = start()
        submit(
            address,
            cookie = "UIFID_TEMP=synthetic; douyin.com; sessionid=synthetic-session; ttwid=synthetic-ttwid",
        ).use { assertEquals(200, it.code) }
        val received = withTimeout(3000) { server.awaitCookie() }
        assertEquals("synthetic-session", received.getValue("sessionid"))
        assertEquals("synthetic-ttwid", received.getValue("ttwid"))
        assertFalse(received.toRequestHeader().contains("douyin.com"))
    }

    @Test fun `oversized submission is rejected before cookie parsing`() = runBlocking<Unit> {
        val (_, address) = start()
        submit(address, cookie = "x=" + "a".repeat(140000)).use { assertEquals(413, it.code) }
    }

    @Test fun `cookie byte limit rejects payloads beyond the advertised 65536 bytes`() = runBlocking<Unit> {
        val (_, address) = start()
        val cookie = "sessionid=" + "a".repeat(65_537 - "sessionid=".length)
        assertEquals(65_537, cookie.toByteArray().size)
        submit(address, cookie = cookie).use { assertEquals(413, it.code) }
    }

    @Test fun `pairing page carries one server deadline across reloads`() = runBlocking<Unit> {
        val (_, address) = start(lifetime = 10_000)
        fun page(): Pair<Long, Pair<Long, String>> {
            val response = client.newCall(Request.Builder().url("http://${address.displayAddress}/").build()).execute()
            response.use {
                assertEquals(200, it.code)
                val html = it.body!!.string()
                val serverNow = Regex("const SERVER_NOW_MS=(\\d+);").find(html)!!.groupValues[1].toLong()
                val expiresAt = Regex("const SERVER_EXPIRES_AT_MS=(\\d+);").find(html)!!.groupValues[1].toLong()
                return expiresAt to (serverNow to html)
            }
        }

        val (firstDeadline, firstData) = page()
        delay(50)
        val (secondDeadline, secondData) = page()

        assertEquals(firstDeadline, secondDeadline)
        assertTrue(secondData.first > firstData.first)
        assertTrue(firstDeadline - firstData.first in 1..10_000)
        assertTrue(secondData.second.contains("配对已过期"))
    }

    @Test fun `page excludes token enforces security headers and rejects host mismatch`() = runBlocking<Unit> {
        val (_, address) = start()
        client.newCall(Request.Builder().url("http://${address.displayAddress}/").header("Host", "rebind.example").build()).execute().use {
            assertEquals(403, it.code)
        }
        client.newCall(Request.Builder().url("http://${address.displayAddress}/").build()).execute().use {
            assertEquals(200, it.code)
            assertEquals("no-store", it.header("Cache-Control"))
            assertEquals("DENY", it.header("X-Frame-Options"))
            assertTrue(it.header("Content-Security-Policy")!!.contains("frame-ancestors 'none'"))
            assertNull(it.header("Access-Control-Allow-Origin"))
            val html = it.body!!.string()
            assertFalse(html.contains(URI(address.url).fragment))
            assertTrue(html.contains("<dialog"))
            assertTrue(html.contains("sessionStorage"))
        }
    }

    @Test fun `invalid ipv4 hosts fail precheck cleanly`() = runBlocking<Unit> {
        for (invalidHost in listOf("...", "999.1.1.1", "127.0.1", "01.0.0.1", "8.8.8.8")) {
            val server = CookiePairingServer(invalidHost)
            assertFailsWith<IllegalArgumentException> { server.start() }
            server.close()
        }
    }

    @Test fun `expiry stops listener and ends pending pairing`() = runBlocking<Unit> {
        val (server, address) = start(100)
        assertFailsWith<PairingExpiredException> { withTimeout(3000) { server.awaitCookie() } }
        withTimeout(3000) {
            while (runCatching { Socket("127.0.0.1", URI(address.url).port).use { } }.isSuccess) delay(20)
        }
    }

    @Test fun `explicit close releases port and cancels waiter`() = runBlocking<Unit> {
        val (server, address) = start()
        server.close()
        assertFailsWith<CancellationException> { server.awaitCookie() }
        assertTrue(runCatching { Socket("127.0.0.1", URI(address.url).port).use { } }.isFailure)
    }
    @Test fun `consumer closing immediately after delivery does not truncate acknowledgement`() = runBlocking<Unit> {
        repeat(30) {
            val (server, address) = start()
            val consumer = async(Dispatchers.Default) {
                try { server.awaitCookie() } finally { server.close() }
            }
            withContext(Dispatchers.IO) {
                submit(address).use { response ->
                    assertEquals(200, response.code)
                    assertTrue(response.body!!.string().contains("\"success\":true"))
                }
            }
            acknowledge(address)
            assertEquals("synthetic", withTimeout(3000) { consumer.await() }.getValue("sessionid"))
        }
    }

    private fun acknowledge(address: PairingAddress) {
        val request = Request.Builder().url("http://${address.displayAddress}/api/acknowledge")
            .header("X-Pairing-Token", URI(address.url).fragment)
            .header("Origin", "http://${address.displayAddress}")
            .post(ByteArray(0).toRequestBody()).build()
        // Only the first submission's response is required by the client protocol.
        try { client.newCall(request).execute().close() } catch (_: java.io.IOException) { }
    }

    @Test fun `receipt needs prior submission matching token and same origin`() = runBlocking<Unit> {
        val (server, address) = start()
        fun receipt(token: String = URI(address.url).fragment, origin: String? = "http://${address.displayAddress}"): Response {
            val builder = Request.Builder().url("http://${address.displayAddress}/api/acknowledge")
                .header("X-Pairing-Token", token)
                .post(ByteArray(0).toRequestBody())
            origin?.let { builder.header("Origin", it) }
            return client.newCall(builder.build()).execute()
        }
        receipt().use { assertEquals(403, it.code) }
        submit(address).use { assertEquals(200, it.code); assertTrue(it.body!!.string().contains("\"success\":true")) }
        receipt(token = "wrong").use { assertEquals(403, it.code) }
        receipt(origin = null).use { assertEquals(403, it.code) }
        receipt(origin = "https://untrusted.example").use { assertEquals(403, it.code) }
        acknowledge(address)
        withTimeout(1_500) {
            while (true) {
                try { Socket("127.0.0.1", URI(address.url).port).close() }
                catch (_: java.net.ConnectException) { break }
                delay(10)
            }
        }
        assertEquals("synthetic", server.awaitCookie().getValue("sessionid"))
    }

}
