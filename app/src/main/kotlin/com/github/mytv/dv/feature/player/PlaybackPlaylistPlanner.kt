package com.github.mytv.dv.feature.player

import androidx.media3.datasource.HttpDataSource
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlaybackException
import com.github.mytv.dv.domain.model.VideoItem

/**
 * Lightweight descriptor of a playable item inside ExoPlayer's adjacent playlist window.
 */
internal data class QueuedMediaItem(
    val mediaId: String,
    val url: String,
    val mimeType: String? = null,
)

/**
 * Result of building an adjacent playback queue around the currently active item.
 */
internal data class AdjacentQueueWindow(
    val items: List<QueuedMediaItem>,
    val activeIndex: Int,
)

/**
 * Plan for updating trailing playlist items without disturbing the currently playing index.
 */
internal data class TrailingSyncPlan(
    val keepTrailingCount: Int,
    val itemsToAppend: List<QueuedMediaItem>,
)

/**
 * Pure playlist-window planning and source-error filtering helpers shared by the TV player.
 */
internal object PlaybackPlaylistPlanner {
    const val MAX_PAST_ITEMS = 1
    const val MAX_AHEAD_ITEMS = 2

    fun buildAdjacentWindow(
        items: List<VideoItem>,
        selectedIndex: Int,
        activeMediaId: String,
        activeUrl: String,
        activeMimeType: String?,
        maxPastItems: Int = MAX_PAST_ITEMS,
        maxAheadItems: Int = MAX_AHEAD_ITEMS,
        resolveNeighborSource: (VideoItem) -> QueuedMediaItem?,
    ): AdjacentQueueWindow {
        val activeEntry = QueuedMediaItem(activeMediaId, activeUrl, activeMimeType)
        if (selectedIndex !in items.indices) {
            return AdjacentQueueWindow(items = listOf(activeEntry), activeIndex = 0)
        }
        val safePast = maxPastItems.coerceAtLeast(0)
        val safeAhead = maxAheadItems.coerceAtLeast(0)
        val window = mutableListOf<QueuedMediaItem>()
        val pastStart = (selectedIndex - safePast).coerceAtLeast(0)
        for (idx in pastStart until selectedIndex) {
            val neighbor = items.getOrNull(idx)?.takeIf { it.videoId != activeMediaId }
            val resolved = neighbor?.let(resolveNeighborSource)
            if (resolved != null && resolved.mediaId !in window.map { it.mediaId }) {
                window += resolved
            }
        }
        val activeIndex = window.size
        window += activeEntry
        val aheadEnd = (selectedIndex + safeAhead).coerceAtMost(items.lastIndex)
        for (idx in (selectedIndex + 1)..aheadEnd) {
            val neighbor = items.getOrNull(idx)?.takeIf { it.videoId != activeMediaId }
            val resolved = neighbor?.let(resolveNeighborSource)
            if (resolved != null && window.none { it.mediaId == resolved.mediaId }) {
                window += resolved
            }
        }
        return AdjacentQueueWindow(items = window, activeIndex = activeIndex)
    }

    fun findMatchingIndex(
        existing: List<Pair<String, String?>>,
        targetMediaId: String,
        targetUrl: String,
    ): Int = existing.indexOfFirst { (id, uri) ->
        id == targetMediaId && uri == targetUrl
    }

    fun computeTrailingSyncPlan(
        existingTrailing: List<Pair<String, String?>>,
        desiredTrailing: List<QueuedMediaItem>,
    ): TrailingSyncPlan {
        var keepCount = 0
        val limit = minOf(existingTrailing.size, desiredTrailing.size)
        while (keepCount < limit) {
            val (existingId, existingUri) = existingTrailing[keepCount]
            val desired = desiredTrailing[keepCount]
            if (existingId != desired.mediaId || existingUri != desired.url) break
            keepCount++
        }
        return TrailingSyncPlan(
            keepTrailingCount = keepCount,
            itemsToAppend = desiredTrailing.drop(keepCount),
        )
    }

    fun computeAutoTransitionStep(
        queueMediaIds: List<String>,
        previousMediaId: String?,
        newMediaId: String?,
    ): Int {
        if (previousMediaId == null || newMediaId == null || previousMediaId == newMediaId) return 1
        val prevIdx = queueMediaIds.indexOf(previousMediaId)
        val newIdx = queueMediaIds.indexOf(newMediaId)
        return if (prevIdx >= 0 && newIdx > prevIdx) newIdx - prevIdx else 1
    }

    /**
     * Extracts the failing HTTP/HTTPS URI from a source-level [ExoPlaybackException], if present.
     */
    @UnstableApi
    fun extractFailingSourceUri(exception: PlaybackException): String? {
        val exoError = exception as? ExoPlaybackException ?: return null
        if (exoError.type != ExoPlaybackException.TYPE_SOURCE) return null
        var cause: Throwable? = runCatching { exoError.sourceException }.getOrNull()
        var depth = 0
        while (cause != null && depth < 6) {
            if (cause is HttpDataSource.HttpDataSourceException) {
                return cause.dataSpec.uri.toString()
            }
            cause = cause.cause
            depth++
        }
        return null
    }

    /**
     * Returns true when a source-level HTTP error belongs strictly to a speculatively queued
     * upcoming item rather than [activeUrl], so active foreground playback is never interrupted.
     */
    @UnstableApi
    fun isForeignQueuedSourceError(
        exception: PlaybackException,
        activeUrl: String?,
        queuedUrls: Set<String>,
    ): Boolean {
        return isForeignQueuedSourceUri(
            failingUri = extractFailingSourceUri(exception),
            activeUrl = activeUrl,
            queuedUrls = queuedUrls,
        )
    }

    internal fun isForeignQueuedSourceUri(
        failingUri: String?,
        activeUrl: String?,
        queuedUrls: Set<String>,
    ): Boolean {
        if (activeUrl.isNullOrBlank() || failingUri.isNullOrBlank()) return false
        return failingUri != activeUrl && failingUri in queuedUrls
    }
}
