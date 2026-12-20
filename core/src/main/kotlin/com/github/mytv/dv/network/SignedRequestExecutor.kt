package com.github.mytv.dv.network

import kotlinx.coroutines.delay
import kotlinx.serialization.json.*
import okhttp3.Cookie
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.InputStreamReader
import java.io.Reader

class SignedRequestExecutor @JvmOverloads constructor(
    client: OkHttpClient,
    private val onResponseCookies: (Request, List<Cookie>) -> Unit = { _, _ -> },
    private val emptyBodyRetryDelayMillis: Long = DEFAULT_EMPTY_BODY_RETRY_DELAY_MILLIS,
) {
    private val transport = HttpTransport(client)

    suspend fun execute(request: Request): JsonObject =
        execute(maxEmptyBodyRetries = 0) { request }

    suspend fun execute(
        maxEmptyBodyRetries: Int = DEFAULT_EMPTY_BODY_RETRIES,
        buildRequest: () -> Request,
    ): JsonObject {
        require(maxEmptyBodyRetries >= 0) { "Invalid retry count" }
        for (attempt in 0..maxEmptyBodyRetries) {
            val request = buildRequest()
            val decoded = transport.execute(request) { response ->
                if (!response.isSuccessful) throw ApiException.Http(response.code)
                val receivedCookies = runCatching {
                    Cookie.parseAll(response.request.url, response.headers)
                        .filter { it.matches(response.request.url) }
                }.getOrDefault(emptyList())
                if (receivedCookies.isNotEmpty()) {
                    runCatching { onResponseCookies(response.request, receivedCookies) }
                }
                val body = HttpTransport.readBody(response)
                if (body.isBlank() && attempt < maxEmptyBodyRetries) {
                    null
                } else {
                    val data = Json.parseToJsonElement(body) as? JsonObject
                        ?: throw ApiException.InvalidResponse()
                    val status = data["status_code"]?.jsonPrimitive?.intOrNull ?: throw ApiException.InvalidResponse()
                    if (status in LOGIN_REQUIRED_CODES) throw ApiException.LoginRequired()
                    if (status != 0) throw ApiException.Business(status)
                    data
                }
            }
            if (decoded != null) return decoded
            if (emptyBodyRetryDelayMillis > 0L) {
                delay(emptyBodyRetryDelayMillis)
            }
        }
        throw ApiException.InvalidResponse()
    }

    internal suspend fun <T : Any> executeStreaming(
        parse: (Reader) -> T,
        statusCodeOf: (T) -> Int?,
        maxEmptyBodyRetries: Int = DEFAULT_EMPTY_BODY_RETRIES,
        buildRequest: () -> Request,
    ): T {
        require(maxEmptyBodyRetries >= 0) { "Invalid retry count" }
        for (attempt in 0..maxEmptyBodyRetries) {
            val request = buildRequest()
            val decoded: T? = transport.execute(request) { response ->
                if (!response.isSuccessful) throw ApiException.Http(response.code)
                val receivedCookies = runCatching {
                    Cookie.parseAll(response.request.url, response.headers)
                        .filter { it.matches(response.request.url) }
                }.getOrDefault(emptyList())
                if (receivedCookies.isNotEmpty()) {
                    runCatching { onResponseCookies(response.request, receivedCookies) }
                }
                val source = response.body?.source() ?: throw ApiException.InvalidResponse()
                if (HttpTransport.isBlankResponseBody(source)) {
                    if (attempt < maxEmptyBodyRetries) {
                        return@execute null
                    }
                    throw ApiException.InvalidResponse()
                }
                val parsed = InputStreamReader(HttpTransport.openBoundedStream(response), Charsets.UTF_8).use(parse)
                val status = statusCodeOf(parsed) ?: throw ApiException.InvalidResponse()
                if (status in LOGIN_REQUIRED_CODES) throw ApiException.LoginRequired()
                if (status != 0) throw ApiException.Business(status)
                parsed
            }
            if (decoded != null) return decoded
            if (emptyBodyRetryDelayMillis > 0L) {
                delay(emptyBodyRetryDelayMillis)
            }
        }
        throw ApiException.InvalidResponse()
    }

    private companion object {
        const val DEFAULT_EMPTY_BODY_RETRIES = 9
        const val DEFAULT_EMPTY_BODY_RETRY_DELAY_MILLIS = 40L
        val LOGIN_REQUIRED_CODES = setOf(8, 2096, 10008)
    }
}
