package com.github.mytv.dv.domain.danmaku

import com.github.mytv.dv.domain.model.VideoItem
import com.github.mytv.dv.network.ApiException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One instance per video/account. Retains at most three minute-long windows, never credentials on disk. */
class DanmakuPlaybackSession(
    private val video: VideoItem,
    private val fetchDetail: suspend () -> VideoItem,
    private val fetchWindow: suspend (Long, Long, Long, DanmakuAccessToken) -> List<DanmakuComment>,
) {
    private val mutex = Mutex()
    private var hasResolvedToken = false
    private var accessToken: DanmakuAccessToken? = null
    private val windows = linkedMapOf<Long, List<DanmakuComment>>()

    /** Explicit user retry: refresh only this video's token without discarding successful windows. */
    suspend fun refreshAccessToken() = mutex.withLock {
        val detail = fetchDetail()
        if (detail.videoId != video.videoId) throw ApiException.InvalidResponse()
        val refreshed = detail.usableToken() ?: throw ApiException.InvalidResponse()
        accessToken = refreshed
        hasResolvedToken = true
    }

    suspend fun load(positionMillis: Long, durationMillis: Long): List<DanmakuComment> = mutex.withLock {
        if (durationMillis <= 0 || positionMillis < 0 || positionMillis >= durationMillis) return@withLock emptyList()
        if (!hasResolvedToken) {
            accessToken = video.usableToken() ?: run {
                val detail = fetchDetail()
                if (detail.videoId != video.videoId) throw ApiException.InvalidResponse()
                detail.usableToken()
            }
            hasResolvedToken = true
        }
        val token = accessToken ?: return@withLock emptyList()
        val start = windowStart(positionMillis)
        // Include the preceding window so comments already in flight survive a minute boundary or seek.
        val starts = if (start > 0) listOf(start - WINDOW_MILLIS, start) else listOf(start)
        for (window in starts) {
            if (window !in windows) {
                val end = window + minOf(WINDOW_MILLIS, durationMillis - window)
                val comments = fetchWindow(window, end, durationMillis, token)
                windows[window] = comments.filter { it.offsetMillis in window until end }.take(2000)
                // Prune after every successful insertion, even if the next window fails or is cancelled.
                windows.keys.filter { it !in starts }.dropLast(1).forEach(windows::remove)
            }
        }
        val result = starts.flatMap { windows.getValue(it) }.distinctBy { it.commentId }.sortedBy { it.offsetMillis }
        result
    }

    private fun VideoItem.usableToken() = danmakuToken?.takeUnless { it.isEmpty } ?: video?.danmakuToken?.takeUnless { it.isEmpty }
    companion object {
        const val WINDOW_MILLIS = 60_000L
        fun windowStart(positionMillis: Long): Long = positionMillis.coerceAtLeast(0) / WINDOW_MILLIS * WINDOW_MILLIS
    }
}
