package com.github.mytv.dv.auth.pairing

import com.github.mytv.dv.auth.SessionCookie
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.cio.*
import io.ktor.server.engine.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import java.net.InetAddress
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** One user-initiated, expiring LAN pairing session; contains no persistent credentials. */
class CookiePairingServer(
    private val host: String,
    private val lifetimeMillis: Long = 5 * 60 * 1000L,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lifecycleMutex = Mutex()
    private val requestPermits = Semaphore(MAX_CONCURRENT_REQUESTS)
    private val receivedCookie = CompletableDeferred<SessionCookie>()
    private val receiptConfirmed = CompletableDeferred<Unit>()
    private val serverStopped = CompletableDeferred<Unit>()
    private val hasAcceptedCookie = AtomicBoolean(false)
    private val isClosed = AtomicBoolean(false)
    private val failedTokenAttempts = AtomicInteger(0)
    private val token = ByteArray(32).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
    @Volatile private var server: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null
    @Volatile private var origin: String? = null
    @Volatile private var expectedHost: String? = null
    @Volatile private var expiresAtEpochMillis: Long = 0L

    suspend fun start(): PairingAddress = lifecycleMutex.withLock {
        val page: String
        try {
            check(server == null && !isClosed.get()) { "Pairing session already started" }
            require(lifetimeMillis in 1..(10 * 60 * 1000))
            require(isValidIpv4(host)) { "Pairing requires a local IPv4 address" }
            val address = InetAddress.getByName(host)
            require(address.isLoopbackAddress || address.isSiteLocalAddress) { "Pairing requires a local address" }
            page = CookiePairingServer::class.java.getResourceAsStream("/pairing/index.html")?.use { it.readBytes().decodeToString() }
                ?: error("Pairing page unavailable")
        } catch (throwable: Throwable) {
            if (server == null) {
                isClosed.set(true)
                serverStopped.complete(Unit)
                scope.cancel()
            }
            throw throwable
        }
        val engine = embeddedServer(
            CIO,
            rootConfig = serverConfig {
                parentCoroutineContext = scope.coroutineContext
                watchPaths = emptyList()
                module {
                    routing {
                post("/api/acknowledge") {
                    if (!requestPermits.tryAcquire()) {
                        call.respond(HttpStatusCode.TooManyRequests)
                        return@post
                    }
                    try {
                        if (failedTokenAttempts.get() >= MAX_FAILED_TOKEN_ATTEMPTS) {
                            call.respond(HttpStatusCode.TooManyRequests)
                            return@post
                        }
                        val candidateToken = call.request.headers["X-Pairing-Token"].orEmpty()
                        val validToken = MessageDigest.isEqual(token.toByteArray(), candidateToken.toByteArray())
                        if (!hasAcceptedCookie.get() || !call.hasExpectedHost() || !call.hasExpectedOrigin() || !validToken) {
                            if (!validToken) failedTokenAttempts.incrementAndGet()
                            call.respond(HttpStatusCode.Forbidden)
                            return@post
                        }
                        call.response.headers.append(HttpHeaders.CacheControl, "no-store")
                        call.respond(HttpStatusCode.NoContent)
                        receiptConfirmed.complete(Unit)
                    } finally {
                        requestPermits.release()
                    }
                }
                get("/") {
                    if (!requestPermits.tryAcquire()) {
                        call.respond(HttpStatusCode.TooManyRequests)
                        return@get
                    }
                    try {
                        if (!call.hasExpectedHost()) {
                            call.respond(HttpStatusCode.Forbidden)
                            return@get
                        }
                        call.response.headers.append(HttpHeaders.CacheControl, "no-store")
                        call.response.headers.append("Referrer-Policy", "no-referrer")
                        call.response.headers.append("X-Content-Type-Options", "nosniff")
                        call.response.headers.append("X-Frame-Options", "DENY")
                        call.response.headers.append("Content-Security-Policy", CONTENT_SECURITY_POLICY)
                        val responsePage = page
                            .replace("__SERVER_NOW_MS__", System.currentTimeMillis().toString())
                            .replace("__SERVER_EXPIRES_AT_MS__", expiresAtEpochMillis.toString())
                        call.respondText(responsePage, ContentType.Text.Html)
                    } finally {
                        requestPermits.release()
                    }
                }
                post("/api/submit") {
                    call.response.headers.append(HttpHeaders.CacheControl, "no-store")
                    if (!requestPermits.tryAcquire()) {
                        call.respondText("""{"success":false}""", ContentType.Application.Json, HttpStatusCode.TooManyRequests)
                        return@post
                    }
                    try {
                        if (failedTokenAttempts.get() >= MAX_FAILED_TOKEN_ATTEMPTS) {
                            call.respondText("""{"success":false}""", ContentType.Application.Json, HttpStatusCode.TooManyRequests)
                            return@post
                        }
                        if (!call.hasExpectedHost() || !call.hasExpectedOrigin()) {
                            call.respondText("""{"success":false}""", ContentType.Application.Json, HttpStatusCode.Forbidden)
                            return@post
                        }
                        val length = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                        if (length == null || length !in 1..MAX_BODY_BYTES || call.request.headers[HttpHeaders.TransferEncoding] != null) {
                            call.respondText("""{"success":false}""", ContentType.Application.Json, HttpStatusCode.PayloadTooLarge)
                            return@post
                        }
                        if (call.request.contentType().withoutParameters() != ContentType.Application.Json) {
                            call.respondText("""{"success":false}""", ContentType.Application.Json, HttpStatusCode.UnsupportedMediaType)
                            return@post
                        }
                        val payload = try {
                            val body = withTimeout(5_000) { call.receiveText() }
                            if (body.toByteArray().size > MAX_BODY_BYTES) throw IllegalArgumentException()
                            Json.parseToJsonElement(body) as? JsonObject ?: throw IllegalArgumentException()
                        } catch (_: TimeoutCancellationException) {
                            call.respondText("""{"success":false}""", ContentType.Application.Json, HttpStatusCode.RequestTimeout)
                            return@post
                        } catch (exception: CancellationException) { throw exception
                        } catch (_: Exception) {
                            call.respondText("""{"success":false}""", ContentType.Application.Json, HttpStatusCode.BadRequest)
                            return@post
                        }
                        val candidateToken = (payload["token"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                        if (!MessageDigest.isEqual(token.toByteArray(), candidateToken.toByteArray())) {
                            val status = if (failedTokenAttempts.incrementAndGet() >= MAX_FAILED_TOKEN_ATTEMPTS) {
                                HttpStatusCode.TooManyRequests
                            } else {
                                HttpStatusCode.Forbidden
                            }
                            call.respondText("""{"success":false}""", ContentType.Application.Json, status)
                            return@post
                        }
                        val cookie = try {
                            val value = (payload["cookie"] as? JsonPrimitive)?.contentOrNull ?: throw IllegalArgumentException()
                            if (value.toByteArray(Charsets.UTF_8).size > MAX_COOKIE_BYTES) {
                                call.respondText("""{"success":false}""", ContentType.Application.Json, HttpStatusCode.PayloadTooLarge)
                                return@post
                            }
                            SessionCookie.parse(value).also { require(!it.isEmpty) }
                        } catch (_: IllegalArgumentException) {
                            call.respondText("""{"success":false}""", ContentType.Application.Json, HttpStatusCode.BadRequest)
                            return@post
                        }
                        if (!hasAcceptedCookie.compareAndSet(false, true)) {
                            call.respondText("""{"success":false}""", ContentType.Application.Json, HttpStatusCode.Conflict)
                            return@post
                        }
                        call.respondText("""{"success":true}""", ContentType.Application.Json)
                        receivedCookie.complete(cookie)
                        scope.launch { stopServer() }
                    } finally {
                        requestPermits.release()
                    }
                }
            }
                }
            },
            configure = {
                connector {
                    this.host = this@CookiePairingServer.host
                    this.port = 0
                }
                connectionIdleTimeoutSeconds = CONNECTION_IDLE_TIMEOUT_SECONDS
            },
        )
        server = engine
        try {
            engine.startSuspend(wait = false)
            val port = engine.engine.resolvedConnectors().single().port
            expectedHost = "$host:$port"
            origin = "http://$host:$port"
            expiresAtEpochMillis = System.currentTimeMillis() + lifetimeMillis
            scope.launch {
                delay(lifetimeMillis)
                if (!receivedCookie.isCompleted) receivedCookie.completeExceptionally(PairingExpiredException())
                stopServer()
            }
            return@withLock PairingAddress("$origin/#$token", "$host:$port")
        } catch (exception: CancellationException) {
            withContext(NonCancellable) {
                if (!receivedCookie.isCompleted) receivedCookie.cancel()
                stopServerLocked()
            }
            throw exception
        } catch (_: Exception) {
            withContext(NonCancellable) {
                if (!receivedCookie.isCompleted) receivedCookie.cancel()
                stopServerLocked()
            }
            throw PairingUnavailableException()
        }
    }

    suspend fun awaitCookie(): SessionCookie = receivedCookie.await()

    suspend fun close() {
        if (!receivedCookie.isCompleted) receivedCookie.cancel()
        stopServer()
    }

    private suspend fun stopServer() = withContext(NonCancellable) {
        lifecycleMutex.withLock {
            stopServerLocked()
        }
    }

    private suspend fun stopServerLocked() {
        if (isClosed.compareAndSet(false, true)) {
            try {
                // CIO can cancel its socket writer before a queued response reaches the client.
                // The page acknowledges only after reading success. Bound cleanup for old or lost clients.
                if (hasAcceptedCookie.get()) withTimeoutOrNull(RECEIPT_TIMEOUT_MILLIS) { receiptConfirmed.await() }
                server?.stopSuspend(250, 1_000)
            } finally {
                serverStopped.complete(Unit)
                scope.cancel()
            }
        } else serverStopped.await()
    }

    private fun RoutingCall.hasExpectedHost(): Boolean {
        val activeHost = expectedHost ?: return false
        return request.headers[HttpHeaders.Host]?.equals(activeHost, ignoreCase = true) == true
    }

    private fun RoutingCall.hasExpectedOrigin(): Boolean {
        val activeOrigin = origin ?: return false
        return request.headers[HttpHeaders.Origin] == activeOrigin
    }

    override fun toString() = "CookiePairingServer([REDACTED])"
    private companion object {
        const val MAX_BODY_BYTES = 128L * 1024
        const val MAX_COOKIE_BYTES = 65_536
        const val RECEIPT_TIMEOUT_MILLIS = 2_000L
        const val MAX_CONCURRENT_REQUESTS = 4
        const val MAX_FAILED_TOKEN_ATTEMPTS = 10
        const val CONNECTION_IDLE_TIMEOUT_SECONDS = 10
        const val CONTENT_SECURITY_POLICY =
            "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; connect-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'"

        fun isValidIpv4(value: String): Boolean {
            val parts = value.split('.')
            if (parts.size != 4) return false
            return parts.all { part ->
                part.length in 1..3 &&
                    part.all { it in '0'..'9' } &&
                    (part.length == 1 || !part.startsWith('0')) &&
                    part.toInt() in 0..255
            }
        }
    }
}

class PairingAddress(val url: String, val displayAddress: String) {
    override fun toString() = "PairingAddress([REDACTED])"
}
class PairingExpiredException : Exception("Pairing session expired")
class PairingUnavailableException : Exception("Pairing service unavailable")
