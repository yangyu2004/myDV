package com.github.mytv.dv.playback

import android.net.Uri
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.HttpUtil
import androidx.media3.datasource.TransferListener
import com.github.mytv.dv.network.WebClientProfile
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.ProtocolException
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Controlled Media3 [HttpDataSource] backed by [OkHttpClient] with:
 * - Douyin anti-hotlink headers (`User-Agent`, `Referer`, `Origin`);
 * - Trusted-domain-only `Cookie` injection (stripped automatically on untrusted redirects);
 * - Same-protocol and `http -> https` upgrade redirects (rejecting `https -> http` downgrades);
 * - Immediate underlying socket interruption via [Call.cancel] on [close] or thread interruption.
 */
@UnstableApi
internal class OkHttpStreamingDataSource(
    private val client: OkHttpClient,
    private val cookieProvider: () -> String? = { null },
    defaultProperties: HttpDataSource.RequestProperties? = null,
    private val uriParser: (String) -> Uri = { it.toUri() },
) : BaseDataSource(/* isNetwork = */ true), HttpDataSource {

    class Factory(
        private val client: OkHttpClient,
        private val cookieProvider: () -> String? = { null },
    ) : HttpDataSource.Factory {
        private val defaultRequestProperties = HttpDataSource.RequestProperties()
        private var transferListener: TransferListener? = null

        override fun setDefaultRequestProperties(defaultRequestProperties: Map<String, String>): Factory {
            this.defaultRequestProperties.clearAndSet(defaultRequestProperties)
            return this
        }

        fun setTransferListener(listener: TransferListener?): Factory {
            transferListener = listener
            return this
        }

        override fun createDataSource(): OkHttpStreamingDataSource =
            OkHttpStreamingDataSource(client, cookieProvider, defaultRequestProperties).also { source ->
                transferListener?.let(source::addTransferListener)
            }
    }

    private val defaultRequestProperties = defaultProperties
    private val requestProperties = HttpDataSource.RequestProperties()

    private var dataSpec: DataSpec? = null
    @Volatile private var activeCall: Call? = null
    private var response: Response? = null
    private var responseByteStream: InputStream? = null
    private var resolvedUri: Uri? = null
    private var connectionEstablished = false
    private var bytesToRead = 0L
    private var bytesRead = 0L

    override fun getUri(): Uri? = resolvedUri ?: dataSpec?.uri

    override fun getResponseCode(): Int = response?.code ?: -1

    override fun getResponseHeaders(): Map<String, List<String>> =
        response?.headers?.toMultimap() ?: emptyMap()

    override fun setRequestProperty(name: String, value: String) {
        requestProperties.set(name, value)
    }

    override fun clearRequestProperty(name: String) {
        requestProperties.remove(name)
    }

    override fun clearAllRequestProperties() {
        requestProperties.clear()
    }

    fun cancel() {
        activeCall?.cancel()
    }

    override fun open(dataSpec: DataSpec): Long {
        closeConnectionQuietly()
        this.response = null
        this.connectionEstablished = false
        this.dataSpec = dataSpec
        this.bytesRead = 0L
        this.bytesToRead = 0L
        this.resolvedUri = null
        transferInitializing(dataSpec)

        val initialUrl = dataSpec.uri.toString().toHttpUrlOrNull()
            ?: throw HttpDataSource.HttpDataSourceException(
                "Malformed URL",
                dataSpec,
                PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN,
            )

        val finalResponse = try {
            executeFollowingRedirects(dataSpec, initialUrl)
        } catch (e: IOException) {
            closeConnectionQuietly()
            if (e is HttpDataSource.HttpDataSourceException) throw e
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                e,
                dataSpec,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN,
            )
        }

        this.response = finalResponse
        this.resolvedUri = uriParser(finalResponse.request.url.toString())
        val body = finalResponse.body
        this.responseByteStream = body?.byteStream()
        val responseCode = finalResponse.code

        if (!finalResponse.isSuccessful) {
            if (responseCode == 416) {
                val documentSize = parseContentRangeDocumentSize(finalResponse.headers["Content-Range"])
                if (dataSpec.position == documentSize) {
                    closeConnectionQuietly()
                    bytesToRead = 0L
                    connectionEstablished = true
                    transferStarted(dataSpec)
                    return 0L
                }
            }
            val errorBody = readErrorBodySnippet(responseByteStream)
            val headers = finalResponse.headers.toMultimap()
            val message = finalResponse.message
            closeConnectionQuietly()
            val cause = if (responseCode == 416) {
                DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            } else {
                null
            }
            throw HttpDataSource.InvalidResponseCodeException(
                responseCode,
                message,
                cause,
                headers,
                dataSpec,
                errorBody,
            )
        }

        val bytesToSkip = if (responseCode == 200 && dataSpec.position != 0L) dataSpec.position else 0L
        bytesToRead = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            dataSpec.length
        } else {
            val contentLength = body?.contentLength() ?: -1L
            if (contentLength != -1L) (contentLength - bytesToSkip).coerceAtLeast(0L) else C.LENGTH_UNSET.toLong()
        }

        connectionEstablished = true
        transferStarted(dataSpec)

        try {
            skipFully(bytesToSkip, dataSpec)
        } catch (e: HttpDataSource.HttpDataSourceException) {
            closeConnectionQuietly()
            throw e
        }

        return bytesToRead
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val currentSpec = dataSpec ?: throw HttpDataSource.HttpDataSourceException(
            IOException("DataSource is not open"),
            DataSpec(Uri.EMPTY),
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            HttpDataSource.HttpDataSourceException.TYPE_READ,
        )
        try {
            return readInternal(buffer, offset, length)
        } catch (e: IOException) {
            if (Thread.currentThread().isInterrupted) {
                activeCall?.cancel()
            }
            if (e is HttpDataSource.HttpDataSourceException) throw e
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                e,
                currentSpec,
                HttpDataSource.HttpDataSourceException.TYPE_READ,
            )
        }
    }

    override fun close() {
        try {
            if (connectionEstablished) {
                connectionEstablished = false
                transferEnded()
            }
        } finally {
            closeConnectionQuietly()
            response = null
            resolvedUri = null
            dataSpec = null
        }
    }

    private fun executeFollowingRedirects(dataSpec: DataSpec, initialUrl: HttpUrl): Response {
        var currentUrl = initialUrl
        var httpMethod = dataSpec.httpMethodString
        var httpBody: ByteArray? = dataSpec.httpBody
        var redirectCount = 0

        while (true) {
            if (Thread.currentThread().isInterrupted) {
                throw InterruptedIOException("Streaming request interrupted before hop")
            }
            val request = buildHopRequest(dataSpec, currentUrl, httpMethod, httpBody)
            val call = client.newCall(request)
            val ownerThread = Thread.currentThread()
            activeCall = call
            registerCallForThread(ownerThread, call)
            val hopResponse = try {
                executeInterruptibly(call)
            } catch (t: Throwable) {
                unregisterCallForThread(ownerThread, call)
                activeCall = null
                throw t
            }

            val code = hopResponse.code
            if (code !in REDIRECT_STATUS_CODES) {
                return hopResponse
            }

            val location = hopResponse.header("Location")
            unregisterCallForThread(ownerThread, call)
            activeCall = null
            hopResponse.close()

            if (location.isNullOrBlank()) {
                throw ProtocolException("Redirect response $code missing Location header")
            }
            if (++redirectCount > MAX_REDIRECTS) {
                throw ProtocolException("Too many redirects: $redirectCount")
            }
            val nextUrl = currentUrl.resolve(location)
                ?: throw ProtocolException("Unsupported redirect URL: $location")
            if (currentUrl.isHttps && !nextUrl.isHttps) {
                throw ProtocolException("Refusing insecure redirect downgrade from HTTPS to HTTP")
            }
            if (code == 303 || ((code == 301 || code == 302) && httpMethod == "POST")) {
                httpMethod = "GET"
                httpBody = null
            }
            currentUrl = nextUrl
        }
    }

    private fun buildHopRequest(
        dataSpec: DataSpec,
        targetUrl: HttpUrl,
        method: String,
        bodyBytes: ByteArray?,
    ): Request {
        val builder = Request.Builder().url(targetUrl)

        val mergedHeaders = LinkedHashMap<String, String>()
        mergedHeaders["User-Agent"] = WebClientProfile.USER_AGENT
        mergedHeaders["Referer"] = DOUYIN_REFERER
        mergedHeaders["Origin"] = DOUYIN_ORIGIN
        defaultRequestProperties?.snapshot?.let(mergedHeaders::putAll)
        mergedHeaders.putAll(requestProperties.snapshot)
        mergedHeaders.putAll(dataSpec.httpRequestHeaders)

        for ((name, value) in mergedHeaders) {
            if (name.equals("Cookie", ignoreCase = true)) continue
            builder.header(name, value)
        }

        if (targetUrl.isHttps && isTrustedDouyinHost(targetUrl.host)) {
            val cookie = cookieProvider()?.trim()?.takeIf { it.isNotEmpty() }
                ?: mergedHeaders.entries.firstOrNull { it.key.equals("Cookie", ignoreCase = true) }?.value
            if (!cookie.isNullOrBlank()) {
                builder.header("Cookie", cookie)
            }
        }

        HttpUtil.buildRangeRequestHeader(dataSpec.position, dataSpec.length)?.let { rangeHeader ->
            builder.header("Range", rangeHeader)
        }
        if (!dataSpec.isFlagSet(DataSpec.FLAG_ALLOW_GZIP)) {
            builder.header("Accept-Encoding", "identity")
        }

        val requestBody = when {
            bodyBytes != null -> bodyBytes.toRequestBody(null)
            method == "POST" || method == "PUT" -> Util.EMPTY_BYTE_ARRAY.toRequestBody(null)
            else -> null
        }
        builder.method(method, requestBody)
        return builder.build()
    }

    private fun executeInterruptibly(call: Call): Response {
        val latch = CountDownLatch(1)
        val abandoned = AtomicBoolean(false)
        val responseRef = AtomicReference<Response?>(null)
        val errorRef = AtomicReference<IOException?>(null)

        call.enqueue(object : Callback {
            override fun onResponse(call: Call, response: Response) {
                if (abandoned.get() || !responseRef.compareAndSet(null, response)) {
                    runCatching { response.close() }
                } else if (abandoned.get()) {
                    runCatching { responseRef.getAndSet(null)?.close() }
                }
                latch.countDown()
            }

            override fun onFailure(call: Call, e: IOException) {
                errorRef.set(e)
                latch.countDown()
            }
        })

        try {
            latch.await()
        } catch (_: InterruptedException) {
            abandoned.set(true)
            call.cancel()
            runCatching { responseRef.getAndSet(null)?.close() }
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Streaming open interrupted")
        }

        errorRef.get()?.let { failure ->
            abandoned.set(true)
            runCatching { responseRef.getAndSet(null)?.close() }
            if (Thread.currentThread().isInterrupted || call.isCanceled()) {
                throw InterruptedIOException(failure.message ?: "Streaming call cancelled")
            }
            throw failure
        }

        val result = responseRef.getAndSet(null)
        if (result == null) {
            abandoned.set(true)
            call.cancel()
            throw IOException("Empty streaming response state")
        }
        if (Thread.currentThread().isInterrupted) {
            abandoned.set(true)
            runCatching { result.close() }
            call.cancel()
            throw InterruptedIOException("Streaming open interrupted after response")
        }
        return result
    }

    private fun skipFully(bytesToSkip: Long, dataSpec: DataSpec) {
        if (bytesToSkip == 0L) return
        var remaining = bytesToSkip
        val skipBuffer = ByteArray(4096)
        val stream = responseByteStream ?: throw HttpDataSource.HttpDataSourceException(
            dataSpec,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            HttpDataSource.HttpDataSourceException.TYPE_OPEN,
        )
        while (remaining > 0L) {
            if (Thread.currentThread().isInterrupted) {
                activeCall?.cancel()
                throw HttpDataSource.HttpDataSourceException.createForIOException(
                    InterruptedIOException("Interrupted while skipping prefix bytes"),
                    dataSpec,
                    HttpDataSource.HttpDataSourceException.TYPE_OPEN,
                )
            }
            val readLength = minOf(remaining, skipBuffer.size.toLong()).toInt()
            val read = try {
                stream.read(skipBuffer, 0, readLength)
            } catch (e: IOException) {
                throw HttpDataSource.HttpDataSourceException.createForIOException(
                    e,
                    dataSpec,
                    HttpDataSource.HttpDataSourceException.TYPE_OPEN,
                )
            }
            if (Thread.currentThread().isInterrupted) {
                activeCall?.cancel()
                throw HttpDataSource.HttpDataSourceException.createForIOException(
                    InterruptedIOException("Interrupted while skipping prefix bytes"),
                    dataSpec,
                    HttpDataSource.HttpDataSourceException.TYPE_OPEN,
                )
            }
            if (read == -1) {
                throw HttpDataSource.HttpDataSourceException(
                    dataSpec,
                    PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
                    HttpDataSource.HttpDataSourceException.TYPE_OPEN,
                )
            }
            remaining -= read.toLong()
            bytesTransferred(read)
        }
    }

    private fun readInternal(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (Thread.currentThread().isInterrupted) {
            activeCall?.cancel()
            throw InterruptedIOException("Interrupted before streaming read")
        }
        var readLength = length
        if (bytesToRead != C.LENGTH_UNSET.toLong()) {
            val bytesRemaining = bytesToRead - bytesRead
            if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
            readLength = minOf(length.toLong(), bytesRemaining).toInt()
        }
        val stream = responseByteStream ?: return C.RESULT_END_OF_INPUT
        val read = stream.read(buffer, offset, readLength)
        if (Thread.currentThread().isInterrupted) {
            activeCall?.cancel()
            throw InterruptedIOException("Interrupted after streaming read")
        }
        if (read == -1) return C.RESULT_END_OF_INPUT
        bytesRead += read.toLong()
        bytesTransferred(read)
        return read
    }

    private fun readErrorBodySnippet(stream: InputStream?): ByteArray {
        if (stream == null) return Util.EMPTY_BYTE_ARRAY
        return try {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(1024)
            while (out.size() < MAX_ERROR_BODY_BYTES) {
                val count = stream.read(buffer, 0, minOf(buffer.size, MAX_ERROR_BODY_BYTES - out.size()))
                if (count == -1) break
                out.write(buffer, 0, count)
            }
            out.toByteArray()
        } catch (_: IOException) {
            Util.EMPTY_BYTE_ARRAY
        }
    }

    private fun closeConnectionQuietly() {
        val call = activeCall
        activeCall = null
        if (call != null) {
            unregisterCallFromAllThreads(call)
            runCatching { call.cancel() }
        }
        runCatching { responseByteStream?.close() }
        responseByteStream = null
        runCatching { response?.body?.close() }
        runCatching { response?.close() }
    }

    companion object {
        const val DOUYIN_REFERER = "https://www.douyin.com/"
        const val DOUYIN_ORIGIN = "https://www.douyin.com"
        private const val MAX_REDIRECTS = 20
        private const val MAX_ERROR_BODY_BYTES = 4096
        private val REDIRECT_STATUS_CODES = setOf(300, 301, 302, 303, 307, 308)
        private val TRUSTED_DOUYIN_DOMAINS = listOf(
            "douyin.com",
            "douyinvod.com",
            "douyincdn.com",
            "amemv.com",
            "byteimg.com",
        )

        private val CONTENT_RANGE_DOCUMENT_SIZE_REGEX = Regex("^bytes (?:\\d+-\\d+|\\*)/(\\d+)$")

        internal fun parseContentRangeDocumentSize(contentRange: String?): Long {
            val trimmed = contentRange?.trim() ?: return C.LENGTH_UNSET.toLong()
            val match = CONTENT_RANGE_DOCUMENT_SIZE_REGEX.matchEntire(trimmed) ?: return C.LENGTH_UNSET.toLong()
            return match.groupValues[1].toLongOrNull() ?: C.LENGTH_UNSET.toLong()
        }

        private val activeCallsLock = Any()
        private val activeCallsByThread = HashMap<Thread, MutableSet<Call>>()

        fun isTrustedDouyinHost(host: String?): Boolean {
            val normalized = host?.trim()?.trimEnd('.')?.lowercase(Locale.ROOT) ?: return false
            if (normalized.isEmpty()) return false
            return TRUSTED_DOUYIN_DOMAINS.any { domain ->
                normalized == domain || normalized.endsWith(".$domain")
            }
        }

        fun cancelCallsForThread(thread: Thread?) {
            if (thread == null) return
            val snapshot = synchronized(activeCallsLock) {
                activeCallsByThread[thread]?.toList().orEmpty()
            }
            snapshot.forEach { call ->
                runCatching { call.cancel() }
            }
        }

        private fun registerCallForThread(thread: Thread, call: Call) {
            synchronized(activeCallsLock) {
                val set = activeCallsByThread.getOrPut(thread) { LinkedHashSet() }
                set.add(call)
            }
        }

        private fun unregisterCallForThread(thread: Thread, call: Call) {
            synchronized(activeCallsLock) {
                val set = activeCallsByThread[thread] ?: return
                set.remove(call)
                if (set.isEmpty()) {
                    activeCallsByThread.remove(thread)
                }
            }
        }

        private fun unregisterCallFromAllThreads(call: Call) {
            synchronized(activeCallsLock) {
                val iterator = activeCallsByThread.entries.iterator()
                while (iterator.hasNext()) {
                    val entry = iterator.next()
                    if (entry.value.remove(call) && entry.value.isEmpty()) {
                        iterator.remove()
                    }
                }
            }
        }
    }
}
