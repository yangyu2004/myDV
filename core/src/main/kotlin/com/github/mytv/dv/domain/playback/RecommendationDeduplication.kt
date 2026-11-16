package com.github.mytv.dv.domain.playback

import com.github.mytv.dv.domain.model.VideoItem
import com.github.mytv.dv.domain.pagination.Page
import com.github.mytv.dv.network.ApiException
import kotlinx.coroutines.CancellationException

data class RecommendationHistorySnapshot(
    val watchedIds: Set<String> = emptySet(),
    val coldStartOffset: Long = 0L,
)

interface RecommendationHistoryStore {
    fun read(accountId: String): RecommendationHistorySnapshot
    fun recordWatched(accountId: String, videoId: String)
    fun updateColdStartOffset(accountId: String, offset: Long)
    fun clear(accountId: String)
}

class InMemoryRecommendationHistoryStore : RecommendationHistoryStore {
    private val lock = Any()
    private val watchedByAccount = mutableMapOf<String, LinkedHashSet<String>>()
    private val offsetsByAccount = mutableMapOf<String, Long>()

    override fun read(accountId: String): RecommendationHistorySnapshot = synchronized(lock) {
        if (accountId.isBlank()) return RecommendationHistorySnapshot()
        val watched = watchedByAccount[accountId]?.let { LinkedHashSet(it) } ?: emptySet()
        val offset = offsetsByAccount[accountId] ?: 0L
        RecommendationHistorySnapshot(watchedIds = watched, coldStartOffset = offset)
    }

    override fun recordWatched(accountId: String, videoId: String) {
        synchronized(lock) {
            if (accountId.isBlank() || !SAFE_VIDEO_ID_REGEX.matches(videoId)) return
            val existing = watchedByAccount.getOrPut(accountId) { LinkedHashSet() }
            val wasEmpty = existing.isEmpty()
            existing.remove(videoId)
            existing.add(videoId)
            trimOldest(existing, MAX_WATCHED_IDS)
            if (wasEmpty && (offsetsByAccount[accountId] ?: 0L) == 0L) {
                offsetsByAccount[accountId] = COLD_START_STEP
            }
        }
    }

    override fun updateColdStartOffset(accountId: String, offset: Long) {
        synchronized(lock) {
            if (accountId.isBlank()) return
            offsetsByAccount[accountId] = offset.coerceIn(0L, MAX_COLD_START_OFFSET)
        }
    }

    override fun clear(accountId: String) {
        synchronized(lock) {
            if (accountId.isBlank()) return
            watchedByAccount.remove(accountId)
            offsetsByAccount.remove(accountId)
        }
    }

    companion object {
        const val MAX_WATCHED_IDS = 1000
        const val MAX_COLD_START_OFFSET = 12L
        const val COLD_START_STEP = 3L
        val SAFE_VIDEO_ID_REGEX = Regex("[A-Za-z0-9_-]{1,128}")

        fun trimOldest(ids: LinkedHashSet<String>, maxSize: Int = MAX_WATCHED_IDS) {
            while (ids.size > maxSize) {
                val oldest = ids.firstOrNull() ?: break
                ids.remove(oldest)
            }
        }
    }
}

/**
 * Filters previously watched recommendation IDs and advances past already-seen batches
 * on cold start / pagination without letting local filtering strand the user on an empty page.
 */
object RecommendationDeduplicator {
    const val DEFAULT_MIN_VISIBLE_UNSEEN_ITEMS = 6
    const val DEFAULT_MAX_EXTRA_ADVANCES = 3
    const val DEFAULT_BASE_REFRESH_INDEX = 1L

    suspend fun loadFilteredPage(
        requestCursor: Long,
        excludedIds: Set<String>,
        coldStartOffset: Long,
        isVisibleCandidate: (VideoItem) -> Boolean = { true },
        fetchPage: suspend (cursor: Long) -> Page<VideoItem>,
        minVisibleUnseenItems: Int = DEFAULT_MIN_VISIBLE_UNSEEN_ITEMS,
        maxExtraPageAdvances: Int = DEFAULT_MAX_EXTRA_ADVANCES,
        onColdStartOffsetResolved: (Long) -> Unit = {},
        baseStartCursor: Long = 0L,
    ): Page<VideoItem> {
        require(baseStartCursor >= 0L) { "baseStartCursor must be >= 0" }
        val boundedOffset = if (excludedIds.isNotEmpty()) {
            coldStartOffset.coerceIn(0L, InMemoryRecommendationHistoryStore.MAX_COLD_START_OFFSET)
        } else {
            0L
        }
        var effectiveStart = if (requestCursor == 0L) {
            baseStartCursor + boundedOffset
        } else {
            requestCursor
        }

        var currentPage = fetchPage(effectiveStart)
        if (requestCursor == 0L && effectiveStart > baseStartCursor && currentPage.items.isEmpty()) {
            effectiveStart = baseStartCursor
            onColdStartOffsetResolved(0L)
            currentPage = fetchPage(baseStartCursor)
        }

        val unseenItems = ArrayList<VideoItem>()
        val seenUnseenIds = HashSet<String>()
        val fallbackRawItems = ArrayList<VideoItem>()
        val seenRawIds = HashSet<String>()

        fun absorb(page: Page<VideoItem>) {
            for (item in page.items) {
                if (seenRawIds.add(item.videoId)) {
                    fallbackRawItems.add(item)
                }
                if (item.videoId !in excludedIds && seenUnseenIds.add(item.videoId)) {
                    unseenItems.add(item)
                }
            }
        }

        absorb(currentPage)
        var latestCursor = currentPage.nextCursor
        var latestHasMore = currentPage.hasMore
        var extraAdvances = 0

        while (
            excludedIds.isNotEmpty() &&
            unseenItems.count(isVisibleCandidate) < minVisibleUnseenItems &&
            latestHasMore &&
            extraAdvances < maxExtraPageAdvances
        ) {
            val nextPage = try {
                fetchPage(latestCursor)
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: ApiException) {
                if (
                    (unseenItems.isNotEmpty() || fallbackRawItems.isNotEmpty()) &&
                    exception !is ApiException.LoginRequired &&
                    exception !is ApiException.VerificationRequired
                ) {
                    break
                }
                throw exception
            }
            extraAdvances += 1
            absorb(nextPage)
            if (nextPage.nextCursor == latestCursor && nextPage.hasMore) {
                latestHasMore = false
                break
            }
            latestCursor = nextPage.nextCursor
            latestHasMore = nextPage.hasMore
        }

        if (requestCursor == 0L) {
            val relativeOffset = (effectiveStart - baseStartCursor).coerceAtLeast(0L)
            val nextSeed = if (excludedIds.isEmpty()) {
                0L
            } else {
                val maxSeed = InMemoryRecommendationHistoryStore.MAX_COLD_START_OFFSET
                val step = InMemoryRecommendationHistoryStore.COLD_START_STEP
                val candidate = relativeOffset + step
                if (candidate > maxSeed) 0L else candidate
            }
            onColdStartOffsetResolved(nextSeed)
        }

        val finalItems = if (unseenItems.isNotEmpty()) unseenItems else fallbackRawItems
        val minNextCursor = maxOf(requestCursor + 1L, effectiveStart + 1L)
        val normalizedCursor = if (latestHasMore) maxOf(latestCursor, minNextCursor) else latestCursor
        return Page(finalItems, normalizedCursor, latestHasMore)
    }
}
