package com.github.mytv.dv.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSpec
import java.io.ByteArrayOutputStream
import java.io.InterruptedIOException
import java.util.Locale

/** Bounded response inspection for URLs whose path does not identify a container. */
@UnstableApi
internal class MediaTypeResolver(private val cache: MediaCache) {
    data class Resolution(val isHls: Boolean, val probeBytes: Long = 0) {
        val mimeType: String? get() = if (isHls) MimeTypes.APPLICATION_M3U8 else null
    }

    fun resolve(
        uri: Uri,
        allowCached: Boolean = true,
        allowStaticInference: Boolean = true,
        isCancelled: () -> Boolean = { false },
    ): Resolution {
        fun checkCancellation() {
            if (isCancelled() || Thread.currentThread().isInterrupted) {
                throw InterruptedIOException("Media type probe cancelled")
            }
        }
        checkCancellation()
        if (allowStaticInference) {
            inferFromUri(uri)?.let { return it }
            if (allowCached) cache.readMediaType(uri.toString())?.let { return Resolution(it == HLS_TYPE) }
        }
        val source = if (allowCached && allowStaticInference && cache.getCachedByteCount(uri.toString()) > 0) {
            cache.createDataSourceFactory().createDataSource()
        } else {
            cache.createStreamingDataSourceFactory().createDataSource()
        }
        val output = ByteArrayOutputStream()
        val isHls: Boolean
        try {
            source.open(DataSpec.Builder().setUri(uri).setLength(MAX_PROBE_BYTES.toLong()).build())
            checkCancellation()
            val contentType = source.responseHeaders.entries.firstOrNull { it.key.equals("Content-Type", true) }
                ?.value?.firstOrNull()?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
            if (contentType in HLS_CONTENT_TYPES || source.uri?.path?.endsWith(".m3u8", ignoreCase = true) == true) {
                isHls = true
            } else {
                val buffer = ByteArray(MAX_PROBE_BYTES)
                while (output.size() < MAX_PROBE_BYTES) {
                    checkCancellation()
                    val count = source.read(buffer, 0, MAX_PROBE_BYTES - output.size())
                    if (count == C.RESULT_END_OF_INPUT) break
                    output.write(buffer, 0, count)
                }
                val prefix = output.toByteArray().toString(Charsets.UTF_8).removePrefix("\uFEFF").trimStart()
                isHls = prefix.startsWith("#EXTM3U") && prefix.getOrNull(7)?.isWhitespace() == true
            }
        } finally {
            runCatching { source.close() }
        }
        checkCancellation()
        // Persist hints only alongside cached media bytes, not for arbitrary failed probes/live URLs.
        if (allowCached) cache.rememberMediaType(uri.toString(), if (isHls) HLS_TYPE else PROGRESSIVE_TYPE)
        return Resolution(isHls, output.size().toLong())
    }

    companion object {
        fun inferFromUri(uri: Uri): Resolution? {
            if (Util.inferContentType(uri) == C.CONTENT_TYPE_HLS) return Resolution(true)
            val segment = uri.lastPathSegment
            if (segment != null) {
                val dotIndex = segment.lastIndexOf('.')
                if (dotIndex >= 0 && dotIndex < segment.lastIndex) {
                    val extension = segment.substring(dotIndex + 1).lowercase(Locale.ROOT)
                    when (extension) {
                        in HLS_EXTENSIONS -> return Resolution(true)
                        in PROGRESSIVE_EXTENSIONS -> return Resolution(false)
                    }
                }
            }
            val mimeTypeParam = runCatching { uri.getQueryParameter("mime_type") }.getOrNull()
            return inferFromHostAndQuery(
                host = uri.host,
                path = uri.path,
                mimeTypeParam = mimeTypeParam,
            )
        }

        internal fun inferFromHostAndQuery(
            host: String?,
            path: String?,
            mimeTypeParam: String?,
        ): Resolution? {
            val normalizedPath = path?.lowercase(Locale.ROOT).orEmpty()
            if (HLS_EXTENSIONS.any { ext -> normalizedPath.endsWith(".$ext") }) {
                return Resolution(true)
            }
            val normalizedMime = mimeTypeParam?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (normalizedMime.contains("mpegurl") || normalizedMime.contains("m3u8")) {
                return Resolution(isHls = true)
            }
            if (normalizedMime.startsWith("video_")) {
                return Resolution(isHls = false)
            }
            val normalizedHost = host?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (normalizedHost.isNotEmpty() && isDouyinVodProgressiveHost(normalizedHost)) {
                return Resolution(isHls = false)
            }
            if (normalizedHost.isNotEmpty() && isDouyinPlayGateway(normalizedHost, normalizedPath)) {
                return Resolution(isHls = false)
            }
            return null
        }

        internal fun isDouyinVodProgressiveHost(host: String): Boolean {
            val normalized = host.trim().lowercase(Locale.ROOT)
            return DOUYIN_PROGRESSIVE_VOD_HOST_SUFFIXES.any { suffix ->
                normalized == suffix || normalized.endsWith(".$suffix")
            }
        }

        internal fun isDouyinPlayGateway(host: String, path: String): Boolean {
            val normalizedHost = host.trim().lowercase(Locale.ROOT)
            val isGatewayHost = DOUYIN_PLAY_GATEWAY_HOST_SUFFIXES.any { suffix ->
                normalizedHost == suffix || normalizedHost.endsWith(".$suffix")
            }
            if (!isGatewayHost) return false
            val normalizedPath = path.trim().lowercase(Locale.ROOT)
            return normalizedPath == "/aweme/v1/play" || normalizedPath.startsWith("/aweme/v1/play/")
        }

        const val HLS_TYPE = "hls"
        const val PROGRESSIVE_TYPE = "progressive"
        private const val MAX_PROBE_BYTES = 1024
        private val HLS_EXTENSIONS = setOf("m3u8", "m3u")
        private val DOUYIN_PROGRESSIVE_VOD_HOST_SUFFIXES = listOf(
            "douyinvod.com",
            "bytevcloudcdn.com",
            "zjcdn.com",
            "volcvideo.com",
        )
        private val DOUYIN_PLAY_GATEWAY_HOST_SUFFIXES = listOf(
            "douyin.com",
            "iesdouyin.com",
            "amemv.com",
        )
        private val HLS_CONTENT_TYPES = setOf(
            "application/vnd.apple.mpegurl",
            "application/x-mpegurl",
            "audio/mpegurl",
            "audio/x-mpegurl",
        )
        private val PROGRESSIVE_EXTENSIONS = setOf(
            "mp4", "m4v", "m4a", "mov", "webm", "mkv", "flv", "mp3", "aac", "wav", "ogg", "opus", "ts",
        )
    }
}
