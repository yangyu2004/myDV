package com.github.mytv.dv.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.UriUtil
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import com.github.mytv.dv.domain.playback.VideoQuality
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/** Segment-aware, bounded VOD warming using the same parser and cache keys as Media3 playback. */
@UnstableApi
internal class HlsPreloadTask(
    private val cache: MediaCache,
    private val uri: Uri,
    byteBudget: Long = MAX_PRELOAD_BYTES,
    private val quality: VideoQuality = VideoQuality.AUTO,
) {
    private val isCancelled = AtomicBoolean(false)
    private var remainingBytes = byteBudget.coerceIn(0, MAX_PRELOAD_BYTES)
    private val copiedResources = mutableSetOf<Triple<Uri, Long, Long>>()

    private data class LoadedPlaylist(
        val requestUri: Uri,
        val resolvedUri: Uri,
        val bytes: ByteArray,
        val playlist: HlsPlaylist,
        val fromCache: Boolean,
    )

    fun cancel() {
        isCancelled.set(true)
    }

    fun preload() {
        val root = loadPlaylist(uri)
        val master = root.playlist as? HlsMultivariantPlaylist
        val playlists = if (master == null) {
            listOf(root)
        } else {
            if (master.sessionKeyDrmInitData.isNotEmpty()) return
            val variant = selectPreferredVariant(master.variants, quality) ?: return
            val video = loadPlaylist(variant.url, master)
            val audios = master.audios.filter { it.groupId == variant.audioGroupId && it.url != null }
            val audio = audios.firstOrNull { it.format.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0 }
                ?: audios.firstOrNull()
            listOfNotNull(video, audio?.url?.takeIf { it != variant.url }?.let { loadPlaylist(it, master) })
        }
        val mediaPlaylists = playlists.map { it.playlist as? HlsMediaPlaylist ?: return }
        // Never freeze a mutable live playlist or initiate DRM/license work from speculative loading.
        if (mediaPlaylists.any {
                !it.hasEndTag || it.protectionSchemes != null || it.segments.any { segment -> segment.drmInitData != null }
            }
        ) {
            return
        }
        (listOf(root) + playlists).distinctBy { it.requestUri }.forEach { loaded ->
            if (!loaded.fromCache) {
                cachePlaylist(loaded)
            } else {
                cache.rememberMediaType(loaded.requestUri.toString(), MediaTypeResolver.HLS_TYPE)
            }
        }

        // Interleave separate video/audio tracks so a large video cannot consume the entire budget first.
        val iterators = mediaPlaylists.map { it to it.segments.iterator() }
        var segmentCount = 0
        while (remainingBytes > 0 && iterators.any { it.second.hasNext() } && segmentCount < MAX_SEGMENTS) {
            for ((playlist, segments) in iterators) {
                if (remainingBytes <= 0 || !segments.hasNext() || segmentCount >= MAX_SEGMENTS) continue
                checkCancellation()
                val segment = segments.next()
                segmentCount++
                if (segment.hasGapTag) continue
                segment.initializationSegment?.let { preloadSegment(playlist.baseUri, it) }
                preloadSegment(playlist.baseUri, segment)
            }
        }
    }

    private fun preloadSegment(baseUri: String, segment: HlsMediaPlaylist.Segment) {
        segment.fullSegmentEncryptionKeyUri?.let { key ->
            preloadEncryptionKey(UriUtil.resolveToUri(baseUri, key))
        }
        copyResource(UriUtil.resolveToUri(baseUri, segment.url), segment.byteRangeOffset, segment.byteRangeLength)
    }

    private fun preloadEncryptionKey(keyUri: Uri) {
        val identity = Triple(keyUri, 0L, 16L)
        if (identity in copiedResources) return
        if (remainingBytes < 17) {
            remainingBytes = 0
            return
        }
        requireHttpUri(keyUri)
        val useCached = cache.isResourceFullyCached(keyUri.toString())
        val source = if (useCached) {
            readOnlyCacheDataSource()
        } else {
            cache.createStreamingDataSourceFactory().createDataSource()
        }
        val output = ByteArrayOutputStream()
        val resolvedUri: Uri
        try {
            checkCancellation()
            source.open(DataSpec.Builder().setUri(keyUri).build())
            resolvedUri = source.uri ?: keyUri
            val buffer = ByteArray(17)
            while (output.size() < buffer.size) {
                checkCancellation()
                val count = source.read(buffer, 0, buffer.size - output.size())
                if (count == C.RESULT_END_OF_INPUT) break
                output.write(buffer, 0, count)
                remainingBytes -= count
            }
        } finally {
            runCatching { source.close() }
        }
        if (output.size() != 16) throw IOException("Invalid AES-128 key length")
        copiedResources.add(identity)
        if (!useCached) {
            // Reading only a bounded 16-byte span leaves the resource length unknown to
            // offline playback. Cache the validated complete key with its EOF metadata.
            cacheCompleteResource(keyUri, resolvedUri, output.toByteArray())
        }
    }

    private fun loadPlaylist(
        requestUri: Uri,
        master: HlsMultivariantPlaylist = HlsMultivariantPlaylist.EMPTY,
    ): LoadedPlaylist {
        requireHttpUri(requestUri)
        checkCancellation()
        val useCached = cache.isResourceFullyCached(requestUri.toString())
        val source = if (useCached) {
            readOnlyCacheDataSource()
        } else {
            cache.createStreamingDataSourceFactory().createDataSource()
        }
        val output = ByteArrayOutputStream()
        val resolvedUri: Uri
        try {
            source.open(DataSpec.Builder().setUri(requestUri).build())
            resolvedUri = source.uri ?: requestUri
            requireHttpUri(resolvedUri)
            val buffer = ByteArray(8192)
            while (true) {
                checkCancellation()
                val allowance = minOf((MAX_PLAYLIST_BYTES + 1 - output.size()).toLong(), remainingBytes).toInt()
                if (allowance <= 0) throw IOException("HLS playlist exceeds preload budget")
                val count = source.read(buffer, 0, minOf(buffer.size, allowance))
                if (count == C.RESULT_END_OF_INPUT) break
                output.write(buffer, 0, count)
                remainingBytes -= count
                if (output.size() > MAX_PLAYLIST_BYTES) throw IOException("HLS playlist exceeds size limit")
            }
        } finally {
            runCatching { source.close() }
        }
        val bytes = output.toByteArray()
        val playlist = HlsPlaylistParser(master, null).parse(resolvedUri, ByteArrayInputStream(bytes))
        return LoadedPlaylist(requestUri, resolvedUri, bytes, playlist, fromCache = useCached)
    }

    private fun cachePlaylist(loaded: LoadedPlaylist) {
        cacheCompleteResource(loaded.requestUri, loaded.resolvedUri, loaded.bytes)
        cache.rememberMediaType(loaded.requestUri.toString(), MediaTypeResolver.HLS_TYPE)
    }

    private fun cacheCompleteResource(requestUri: Uri, resolvedUri: Uri, bytes: ByteArray) {
        checkCancellation()
        requireHttpUri(resolvedUri)
        // Bytes were counted on fetch. Preserve redirect and length metadata for offline reads.
        val upstream = DataSource.Factory {
            object : DataSource by ByteArrayDataSource(bytes) {
                override fun getUri(): Uri = resolvedUri
            }
        }
        val source = preloadCacheFactory().setUpstreamDataSourceFactory(upstream).createDataSource()
        copy(source, DataSpec.Builder().setUri(requestUri).build(), bytes.size.toLong(), countBudget = false)
    }

    private fun copyResource(resourceUri: Uri, position: Long, requestedLength: Long) {
        if (remainingBytes <= 0) return
        requireHttpUri(resourceUri)
        val key = Triple(resourceUri, position, requestedLength)
        if (!copiedResources.add(key)) return
        val length = if (requestedLength == C.LENGTH_UNSET.toLong()) {
            remainingBytes
        } else {
            minOf(requestedLength, remainingBytes)
        }
        if (length <= 0) return
        val spec = DataSpec.Builder().setUri(resourceUri).setPosition(position).setLength(length).build()
        copy(preloadCacheFactory().createDataSource(), spec, length, countBudget = true)
    }

    private fun preloadCacheFactory() = cache.createDataSourceFactory()
        .setFlags(CacheDataSource.FLAG_BLOCK_ON_CACHE or CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

    private fun readOnlyCacheDataSource(): DataSource = cache.createDataSourceFactory()
        .setCacheWriteDataSinkFactory(null)
        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        .createDataSource()

    private fun copy(source: DataSource, spec: DataSpec, limit: Long, countBudget: Boolean) {
        var remaining = limit
        try {
            checkCancellation()
            source.open(spec)
            val buffer = ByteArray(8192)
            while (remaining > 0) {
                checkCancellation()
                val count = source.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (count == C.RESULT_END_OF_INPUT) break
                remaining -= count
                if (countBudget) remainingBytes -= count
            }
        } finally {
            runCatching { source.close() }
        }
    }

    private fun requireHttpUri(value: Uri) {
        if (value.scheme !in setOf("http", "https") || value.host.isNullOrBlank()) {
            throw IOException("Unsupported HLS resource URI")
        }
    }

    private fun checkCancellation() {
        if (isCancelled.get() || Thread.currentThread().isInterrupted) {
            throw InterruptedIOException("Preload cancelled")
        }
    }

    internal companion object {
        const val MAX_PRELOAD_BYTES = 2L * 1024 * 1024
        private const val MAX_PLAYLIST_BYTES = 256 * 1024
        private const val MAX_SEGMENTS = 100

        fun selectPreferredVariant(
            variants: List<HlsMultivariantPlaylist.Variant>,
            quality: VideoQuality,
        ): HlsMultivariantPlaylist.Variant? {
            if (variants.isEmpty()) return null
            if (quality == VideoQuality.AUTO) {
                return variants.minByOrNull { variant ->
                    variant.format.bitrate.takeIf { it > 0 } ?: Int.MAX_VALUE
                }
            }
            val (targetShortSide, targetBitrate) = when (quality) {
                VideoQuality.P480 -> 480 to 800_000
                VideoQuality.P720 -> 720 to 2_000_000
                VideoQuality.P1080 -> 1080 to 4_000_000
                VideoQuality.AUTO -> return variants.firstOrNull()
            }
            val hasDimensions = variants.any { it.format.width > 0 || it.format.height > 0 }
            return if (hasDimensions) {
                variants.minWithOrNull(
                    compareBy<HlsMultivariantPlaylist.Variant> { variant ->
                        val width = variant.format.width
                        val height = variant.format.height
                        val shortSide = when {
                            width > 0 && height > 0 -> minOf(width, height)
                            width > 0 -> width
                            height > 0 -> height
                            else -> Int.MAX_VALUE / 2
                        }
                        abs(shortSide - targetShortSide)
                    }.thenBy { variant ->
                        val bitrate = variant.format.bitrate.takeIf { it > 0 } ?: targetBitrate
                        abs(bitrate - targetBitrate)
                    },
                )
            } else {
                variants.minByOrNull { variant ->
                    val bitrate = variant.format.bitrate.takeIf { it > 0 } ?: targetBitrate
                    abs(bitrate - targetBitrate)
                }
            }
        }
    }
}
