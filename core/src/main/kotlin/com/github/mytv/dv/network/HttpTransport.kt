package com.github.mytv.dv.network

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.*
import java.io.IOException
import kotlin.coroutines.resumeWithException

/** Owns response closure, bounded reads, cancellation and safe transport errors. */
class HttpTransport @JvmOverloads constructor(
    client: OkHttpClient,
    private val allowHttpsRedirects: Boolean = false,
) {
    // Redirect policy belongs to the caller so credentials cannot silently cross origins.
    private val client = client.newBuilder().followRedirects(false).followSslRedirects(false).build()

    internal suspend fun <T> execute(
        request: Request,
        allowHttpsRedirects: Boolean = this.allowHttpsRedirects,
        decode: (Response) -> T,
    ): T = withContext(Dispatchers.IO) {
        var currentRequest = request
        repeat(MAX_REDIRECTS + 1) { attempt ->
            currentCoroutineContext().ensureActive()
            val call = client.newCall(currentRequest)
            val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                if (cause is CancellationException) {
                    call.cancel()
                }
            }
            try {
                val response = awaitResponse(call)
                if (allowHttpsRedirects && currentRequest.url.scheme == "https" && response.code in REDIRECT_CODES) {
                    if (attempt == MAX_REDIRECTS) {
                        response.close()
                        throw ApiException.InvalidResponse()
                    }
                    val redirected = try {
                        buildSafeHttpsRedirect(currentRequest, response)
                    } catch (exception: CancellationException) {
                        response.close()
                        throw exception
                    } catch (exception: ApiException) {
                        response.close()
                        throw exception
                    } catch (_: Exception) {
                        response.close()
                        throw ApiException.InvalidResponse()
                    }
                    response.close()
                    currentRequest = redirected
                } else {
                    return@withContext response.use { activeResponse ->
                        try {
                            decode(activeResponse)
                        } catch (exception: CancellationException) {
                            throw exception
                        } catch (exception: Exception) {
                            currentCoroutineContext().ensureActive()
                            throw when (exception) {
                                is ApiException -> exception
                                is IOException -> ApiException.Network()
                                else -> ApiException.InvalidResponse()
                            }
                        }
                    }
                }
            } finally {
                cancelHandle?.dispose()
            }
        }
        throw ApiException.InvalidResponse()
    }

    private suspend fun awaitResponse(call: Call): Response = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, exception: IOException) {
                if (continuation.isActive) continuation.resumeWithException(ApiException.Network())
            }

            override fun onResponse(call: Call, response: Response) {
                if (!continuation.isActive) {
                    response.close()
                    return
                }
                continuation.resume(response) { _, value, _ ->
                    value.close()
                }
            }
        })
    }

    private fun buildSafeHttpsRedirect(request: Request, response: Response): Request {
        val target = response.header("Location")?.let(request.url::resolve) ?: throw ApiException.InvalidResponse()
        if (target.scheme != "https" || target.username.isNotEmpty() || target.password.isNotEmpty()) {
            throw ApiException.InvalidResponse()
        }
        val builder = request.newBuilder().url(target)
        if (!hasSameOrigin(request.url, target)) {
            builder.removeHeader("Authorization")
            builder.removeHeader("Cookie")
            builder.removeHeader("Proxy-Authorization")
        }
        val shouldSwitchToGet = response.code == 303 ||
            ((response.code == 301 || response.code == 302) && request.method != "GET" && request.method != "HEAD")
        if (shouldSwitchToGet) {
            builder.get()
            builder.removeHeader("Transfer-Encoding")
            builder.removeHeader("Content-Length")
            builder.removeHeader("Content-Type")
        }
        return builder.build()
    }

    private fun hasSameOrigin(first: HttpUrl, second: HttpUrl): Boolean =
        first.scheme == second.scheme && first.host == second.host && first.port == second.port

    internal companion object {
        const val DEFAULT_MAX_BODY_BYTES = 16L * 1024 * 1024
        private const val MAX_REDIRECTS = 5
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

        fun readBody(response: Response, maxBytes: Long = DEFAULT_MAX_BODY_BYTES): String {
            val source = response.body?.source() ?: throw ApiException.InvalidResponse()
            source.request(maxBytes + 1)
            if (source.buffer.size > maxBytes) throw ApiException.InvalidResponse()
            return source.readByteArray().decodeToString()
        }
    }
}
