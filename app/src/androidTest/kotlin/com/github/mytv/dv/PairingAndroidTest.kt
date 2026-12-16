package com.github.mytv.dv

import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.mytv.dv.auth.pairing.*
import com.github.mytv.dv.feature.auth.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.Socket
import java.net.URI

@RunWith(AndroidJUnit4::class)
class PairingAndroidTest {
    @get:Rule val compose = createComposeRule()

    @Test fun qrDialogRendersAndClosesWithoutExposingCredentialText() {
        var closed = false
        val token = "ab".repeat(32)
        compose.setContent { MaterialTheme {
            CookiePairingDialog(CookiePairingUiState(isVisible = true,
                address = PairingAddress("http://192.168.1.2:9978/#$token", "192.168.1.2:9978")), {}, { closed = true })
        } }
        compose.onNodeWithContentDescription("登录配对二维码").assertIsDisplayed()
        compose.onNodeWithText(token, substring = true).assertDoesNotExist()
        compose.onNodeWithText("关闭").performClick()
        assertTrue(closed)
    }

    @Test fun shortPairingDialogKeepsQrAndCloseActionVisible() {
        val token = "cd".repeat(32)
        compose.setContent { MaterialTheme {
            CookiePairingDialog(
                state = CookiePairingUiState(
                    isVisible = true,
                    address = PairingAddress("http://192.168.1.2:9978/#$token", "192.168.1.2:9978"),
                ),
                onRetry = {},
                onDismiss = {},
                modifier = Modifier.heightIn(max = 300.dp),
            )
        } }
        compose.onNodeWithContentDescription("登录配对二维码").assertIsDisplayed()
        compose.onNodeWithText("关闭").assertIsDisplayed()
    }

    @Test fun ktorPairingEngineReceivesSyntheticCookieOnAndroid() = runBlocking<Unit> {
        val server = CookiePairingServer("127.0.0.1")
        try {
            val address = server.start()
            val uri = URI(address.url)
            val body = "{\"token\":\"${uri.fragment}\",\"cookie\":\"sessionid=synthetic-android\"}"
            val response = withContext(Dispatchers.IO) {
                Socket("127.0.0.1", uri.port).use { socket ->
                    socket.soTimeout = 5000
                    val bytes = body.toByteArray()
                    socket.getOutputStream().apply {
                        write(("POST /api/submit HTTP/1.1\r\nHost: 127.0.0.1:${uri.port}\r\nOrigin: http://127.0.0.1:${uri.port}\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray())
                        write(bytes); flush()
                    }
                    socket.getInputStream().bufferedReader().readText()
                }
            }
            assertTrue(response.startsWith("HTTP/1.1 200"))
            assertEquals("synthetic-android", withTimeout(3000) { server.awaitCookie() }.getValue("sessionid"))
        } finally { server.close() }
    }
    @Test fun immediateConsumerCleanupStillDeliversCompleteHttpAcknowledgement() = runBlocking<Unit> {
        repeat(30) {
            val server = CookiePairingServer("127.0.0.1")
            try {
                val uri = URI(server.start().url)
                val consumer = async(Dispatchers.Default) {
                    try { server.awaitCookie() } finally { server.close() }
                }
                val response = withContext(Dispatchers.IO) {
                    Socket("127.0.0.1", uri.port).use { socket ->
                        socket.soTimeout = 5000
                        val body = "{\"token\":\"${uri.fragment}\",\"cookie\":\"sessionid=synthetic-ack\"}".toByteArray()
                        socket.getOutputStream().apply {
                            write(("POST /api/submit HTTP/1.1\r\nHost: 127.0.0.1:${uri.port}\r\nOrigin: http://127.0.0.1:${uri.port}\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray())
                            write(body); flush()
                        }
                        socket.getInputStream().bufferedReader().readText()
                    }
                }
                val status = Regex("^HTTP/[0-9.]+ ([0-9]{3})").find(response)?.groupValues?.get(1) ?: "missing"
                assertTrue("Acknowledgement status=$status bytes=${response.length}", response.startsWith("HTTP/1.1 200"))
                assertTrue(response.contains("\"success\":true"))
                withContext(Dispatchers.IO) {
                    Socket("127.0.0.1", uri.port).use { socket ->
                        socket.soTimeout = 5000
                        socket.getOutputStream().apply {
                            write(("POST /api/acknowledge HTTP/1.1\r\nHost: 127.0.0.1:${uri.port}\r\nOrigin: http://127.0.0.1:${uri.port}\r\nX-Pairing-Token: ${uri.fragment}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").toByteArray())
                            flush()
                        }
                        try { socket.getInputStream().readBytes() } catch (_: java.io.IOException) { }
                    }
                }
                assertEquals("synthetic-ack", withTimeout(3000) { consumer.await() }.getValue("sessionid"))
            } finally { server.close() }
        }
    }

}
