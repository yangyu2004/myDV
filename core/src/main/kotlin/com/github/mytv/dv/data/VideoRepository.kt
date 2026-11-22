package com.github.mytv.dv.data

import com.github.mytv.dv.auth.SessionCookie
import com.github.mytv.dv.domain.danmaku.DanmakuAccessToken
import com.github.mytv.dv.domain.danmaku.DanmakuComment
import com.github.mytv.dv.domain.model.HotSearchTerm
import com.github.mytv.dv.domain.model.LiveRoom
import com.github.mytv.dv.domain.model.UserProfile
import com.github.mytv.dv.domain.model.VideoItem
import com.github.mytv.dv.domain.pagination.Page
import com.github.mytv.dv.network.ApiException
import com.github.mytv.dv.network.DouyinApiClient
import com.github.mytv.dv.network.dto.ApiResponseDecoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

enum class VideoLibrary { PUBLISHED, LIKED, COLLECTED, HISTORY }

class VideoRepository(
    private val api: DouyinApiClient,
    private val decoder: ApiResponseDecoder = ApiResponseDecoder(),
    private val minRecommendationItems: Int = DEFAULT_MIN_RECOMMENDATION_ITEMS,
    private val maxRecommendationBatches: Int = DEFAULT_MAX_RECOMMENDATION_BATCHES,
    private val recommendationConcurrency: Int = DEFAULT_RECOMMENDATION_CONCURRENCY,
) {
    init {
        require(minRecommendationItems >= 1) { "minRecommendationItems must be >= 1" }
        require(maxRecommendationBatches >= 1) { "maxRecommendationBatches must be >= 1" }
        require(recommendationConcurrency >= 1) { "recommendationConcurrency must be >= 1" }
    }
    suspend fun fetchCurrentUser(cookie: SessionCookie): UserProfile = guardParameters {
        decoder.decodeUser(api.fetchCurrentUser(cookie))
    }

    suspend fun fetchUserProfile(cookie: SessionCookie, secureUserId: String): UserProfile = guardParameters {
        val user = decoder.decodeUser(api.fetchUserProfile(cookie, secureUserId))
        if (user.secureUserId != secureUserId) throw ApiException.InvalidResponse()
        user
    }

    suspend fun recordWatchHistory(cookie: SessionCookie, authorId: String, videoId: String) = guardParameters {
        api.recordWatchHistory(cookie, authorId, videoId)
    }

    suspend fun setVideoLiked(cookie: SessionCookie, videoId: String, liked: Boolean) = guardParameters {
        api.setVideoLiked(cookie, videoId, liked)
    }

    suspend fun setVideoCollected(cookie: SessionCookie, videoId: String, collected: Boolean) = guardParameters {
        api.setVideoCollected(cookie, videoId, collected)
    }

    suspend fun setUserFollowed(
        cookie: SessionCookie,
        userId: String,
        secureUserId: String,
        followed: Boolean,
    ) = guardParameters {
        api.setUserFollowed(cookie, userId, secureUserId, followed)
    }

    suspend fun fetchVideos(library: VideoLibrary, cookie: SessionCookie, user: UserProfile, cursor: Long = 0): Page<VideoItem> = guardParameters {
        val data = when (library) {
            VideoLibrary.PUBLISHED -> api.fetchUserVideos(cookie, user.secureUserId, cursor)
            VideoLibrary.LIKED -> api.fetchFavoriteVideos(cookie, user.secureUserId, cursor)
            VideoLibrary.COLLECTED -> api.fetchCollectedVideos(cookie, user.userId, user.secureUserId, cursor)
            VideoLibrary.HISTORY -> api.fetchHistory(cookie, cursor)
        }
        decoder.decodeVideoPage(data)
    }

    suspend fun fetchFollowing(cookie: SessionCookie, user: UserProfile, offset: Long = 0): Page<UserProfile> = guardParameters {
        decoder.decodeFollowingPage(api.fetchFollowing(cookie, user.userId, user.secureUserId, offset))
    }

    suspend fun fetchRecommendations(cookie: SessionCookie, refreshIndex: Long = 0): Page<VideoItem> = guardParameters {
        require(refreshIndex in 0 until Long.MAX_VALUE) { "Invalid pagination" }
        val aggregated = ArrayList<VideoItem>(minRecommendationItems)
        val seenIds = HashSet<String>()
        var currentRefreshIndex = refreshIndex
        var hasMore = true
        var batches = 0
        var stoppedOnTransientFailure = false
        while (
            !stoppedOnTransientFailure &&
            batches < maxRecommendationBatches &&
            aggregated.size < minRecommendationItems &&
            hasMore &&
            currentRefreshIndex < Long.MAX_VALUE
        ) {
            val missing = minRecommendationItems - aggregated.size
            val maxRemaining = minOf(
                (maxRecommendationBatches - batches).toLong(),
                Long.MAX_VALUE - currentRefreshIndex,
            ).toInt()
            val waveSize = if (batches == 0 && minRecommendationItems < MIN_PARALLEL_FIRST_WAVE_ITEMS) {
                1
            } else {
                ((missing + ESTIMATED_ITEMS_PER_BATCH - 1) / ESTIMATED_ITEMS_PER_BATCH)
                    .coerceIn(1, minOf(recommendationConcurrency, maxRemaining))
            }

            val results = if (waveSize == 1) {
                listOf(
                    fetchRecommendationBatchResult(cookie, currentRefreshIndex),
                )
            } else {
                coroutineScope {
                    (0 until waveSize).map { offset ->
                        val batchCursor = currentRefreshIndex + offset
                        async {
                            fetchRecommendationBatchResult(cookie, batchCursor)
                        }
                    }.awaitAll()
                }
            }

            var firstTransientFailure: Throwable? = null
            var waveSucceeded = false
            for (result in results) {
                val exception = result.exceptionOrNull()
                if (exception != null) {
                    if (exception is CancellationException) throw exception
                    if (exception is ApiException.LoginRequired || exception is ApiException.VerificationRequired) {
                        throw exception
                    }
                    if (firstTransientFailure == null) {
                        firstTransientFailure = exception
                    }
                    continue
                }
                val page = result.getOrThrow()
                waveSucceeded = true
                for (item in page.items) {
                    if (seenIds.add(item.videoId)) aggregated.add(item)
                }
                currentRefreshIndex = maxOf(currentRefreshIndex, page.nextCursor)
                hasMore = hasMore && page.hasMore
                batches++
            }
            if (firstTransientFailure != null) {
                if (!waveSucceeded && aggregated.isEmpty()) {
                    if (firstTransientFailure is ApiException) throw firstTransientFailure
                    throw ApiException.InvalidResponse()
                }
                stoppedOnTransientFailure = true
            }
        }
        Page(aggregated, currentRefreshIndex, hasMore)
    }

    suspend fun searchVideos(cookie: SessionCookie, keyword: String, offset: Long = 0): Page<VideoItem> = guardParameters {
        decoder.decodeSearchResults(api.searchVideos(cookie, keyword, offset))
    }

    suspend fun fetchSearchSuggestions(cookie: SessionCookie, keyword: String): List<String> = guardParameters {
        decoder.decodeSearchSuggestions(api.fetchSearchSuggestions(cookie, keyword))
    }

    suspend fun fetchHotSearches(cookie: SessionCookie): List<HotSearchTerm> = guardParameters {
        decoder.decodeHotSearches(api.fetchHotSearches(cookie))
    }

    suspend fun fetchVideoDetail(cookie: SessionCookie, videoId: String): VideoItem = guardParameters {
        decoder.decodeVideoDetail(api.fetchVideoDetail(cookie, videoId))
    }

    suspend fun fetchDanmaku(
        cookie: SessionCookie,
        videoId: String,
        startMillis: Long,
        endMillis: Long,
        durationMillis: Long,
        token: DanmakuAccessToken,
    ): List<DanmakuComment> = guardParameters {
        decoder.decodeDanmaku(api.fetchDanmaku(cookie, videoId, startMillis, endMillis, durationMillis, token))
    }

    suspend fun fetchFollowedLiveRooms(cookie: SessionCookie): List<LiveRoom> = guardParameters {
        decoder.decodeLiveRooms(api.fetchFollowedLiveRooms(cookie))
    }

    private suspend fun fetchRecommendationBatchResult(
        cookie: SessionCookie,
        batchCursor: Long,
    ): Result<Page<VideoItem>> = try {
        Result.success(
            decoder.decodeRecommendations(
                api.fetchRecommendations(cookie, batchCursor),
                batchCursor,
            ),
        )
    } catch (exception: CancellationException) {
        throw exception
    } catch (exception: ApiException.LoginRequired) {
        // Fail fast so sibling parallel batches cancel immediately instead of waiting on slow timeouts.
        throw exception
    } catch (exception: ApiException.VerificationRequired) {
        throw exception
    } catch (throwable: Throwable) {
        Result.failure(throwable)
    }

    private inline fun <T> guardParameters(block: () -> T): T =
        try {
            block()
        } catch (_: IllegalArgumentException) {
            throw ApiException.InvalidResponse()
        }

    private companion object {
        const val DEFAULT_MIN_RECOMMENDATION_ITEMS = 8
        const val DEFAULT_MAX_RECOMMENDATION_BATCHES = 8
        const val DEFAULT_RECOMMENDATION_CONCURRENCY = 4
        const val MIN_PARALLEL_FIRST_WAVE_ITEMS = 4
        const val ESTIMATED_ITEMS_PER_BATCH = 3
    }
}
