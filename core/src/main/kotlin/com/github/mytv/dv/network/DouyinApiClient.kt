package com.github.mytv.dv.network

import com.github.mytv.dv.auth.SessionCookie
import com.github.mytv.dv.domain.danmaku.DanmakuAccessToken
import com.github.mytv.dv.network.dto.StreamingFeedJsonParser
import com.github.mytv.dv.network.dto.StreamingRecommendationResponseDto
import com.github.mytv.dv.network.dto.StreamingSearchResponseDto
import com.github.mytv.dv.network.dto.StreamingVideoDetailResponseDto
import com.github.mytv.dv.network.dto.StreamingVideoPageDto
import kotlinx.serialization.json.JsonObject

/** Request contracts traced from o5/a0, with transport and signing kept independently testable. */
class DouyinApiClient(
    private val requests: DouyinRequestFactory,
    private val executor: SignedRequestExecutor,
) {
    suspend fun fetchCurrentUser(cookie: SessionCookie): JsonObject {
        if (cookie.isEmpty) throw ApiException.LoginRequired()
        return get("/aweme/v1/web/user/profile/self/", emptyMap(), cookie)
    }

    suspend fun fetchUserProfile(cookie: SessionCookie, secureUserId: String): JsonObject {
        require(secureUserId.matches(Regex("[A-Za-z0-9_-]{1,256}"))) { "Invalid user ID" }
        return get("/aweme/v1/web/user/profile/other/", linkedMapOf(
            "sec_user_id" to secureUserId, "source" to "channel_pc_web",
            "publish_video_strategy_type" to "2", "personal_center_strategy" to "1",
        ), cookie)
    }

    suspend fun recordWatchHistory(cookie: SessionCookie, authorId: String, videoId: String) {
        if (cookie.isEmpty) throw ApiException.LoginRequired()
        require(authorId.matches(SAFE_VIDEO_ID)) { "Invalid author ID" }
        require(videoId.matches(SAFE_VIDEO_ID)) { "Invalid video ID" }
        executor.execute(requests.createPostRequest("/aweme/v1/web/history/write/",
            linkedMapOf("author_id" to authorId, "aweme_id" to videoId), cookie, "https://www.douyin.com"))
    }

    suspend fun setVideoLiked(cookie: SessionCookie, videoId: String, liked: Boolean) {
        if (cookie.isEmpty) throw ApiException.LoginRequired()
        require(videoId.matches(SAFE_VIDEO_ID)) { "Invalid video ID" }
        executor.execute(
            requests.createPostRequest(
                path = "/aweme/v1/web/commit/item/digg/",
                formParameters = linkedMapOf(
                    "aweme_id" to videoId,
                    "item_type" to "0",
                    "type" to if (liked) "1" else "0",
                ),
                cookie = cookie,
                referer = "https://www.douyin.com/video/$videoId",
            ),
        )
    }

    suspend fun setVideoCollected(cookie: SessionCookie, videoId: String, collected: Boolean) {
        if (cookie.isEmpty) throw ApiException.LoginRequired()
        require(videoId.matches(SAFE_VIDEO_ID)) { "Invalid video ID" }
        executor.execute(
            requests.createPostRequest(
                path = "/aweme/v1/web/aweme/collect/",
                formParameters = linkedMapOf(
                    "aweme_id" to videoId,
                    "action" to if (collected) "1" else "0",
                    "aweme_type" to "0",
                ),
                cookie = cookie,
                referer = "https://www.douyin.com/video/$videoId",
            ),
        )
    }

    suspend fun setUserFollowed(
        cookie: SessionCookie,
        userId: String,
        secureUserId: String,
        followed: Boolean,
    ) {
        if (cookie.isEmpty) throw ApiException.LoginRequired()
        require(userId.matches(SAFE_USER_ID)) { "Invalid user ID" }
        require(secureUserId.matches(SAFE_USER_ID)) { "Invalid user ID" }
        executor.execute(
            requests.createPostRequest(
                path = "/aweme/v1/web/commit/follow/user/",
                formParameters = linkedMapOf(
                    "user_id" to userId,
                    "sec_user_id" to secureUserId,
                    "type" to if (followed) "1" else "0",
                    "channel_id" to "3",
                    "from" to "19",
                    "from_pre" to "13",
                ),
                cookie = cookie,
                referer = "https://www.douyin.com/user/$secureUserId",
            ),
        )
    }

    suspend fun fetchFavoriteVideos(cookie: SessionCookie, secureUserId: String, cursor: Long = 0, count: Int = 20): JsonObject {
        require(secureUserId.isNotBlank())
        validatePage(cursor, count)
        return get("/aweme/v1/web/aweme/favorite/", favoriteParams(secureUserId, cursor, count), cookie)
    }

    internal suspend fun fetchFavoriteVideosStreaming(cookie: SessionCookie, secureUserId: String, cursor: Long = 0, count: Int = 20): StreamingVideoPageDto {
        require(secureUserId.isNotBlank())
        validatePage(cursor, count)
        return getStreaming("/aweme/v1/web/aweme/favorite/", favoriteParams(secureUserId, cursor, count), cookie)
    }

    private fun favoriteParams(secureUserId: String, cursor: Long, count: Int) = linkedMapOf(
        "sec_user_id" to secureUserId, "count" to count.toString(), "max_cursor" to cursor.toString(),
        "min_cursor" to "0", "whale_cut_token" to "", "cut_version" to "1", "publish_video_strategy_type" to "2",
    )

    suspend fun fetchCollectedVideos(cookie: SessionCookie, userId: String, secureUserId: String, cursor: Long = 0, count: Int = 20): JsonObject {
        require(userId.isNotBlank() && secureUserId.isNotBlank())
        validatePage(cursor, count)
        return executor.execute {
            requests.createPostRequest("/aweme/v1/web/aweme/listcollection/", collectedParams(userId, secureUserId, cursor, count), cookie)
        }
    }

    internal suspend fun fetchCollectedVideosStreaming(cookie: SessionCookie, userId: String, secureUserId: String, cursor: Long = 0, count: Int = 20): StreamingVideoPageDto {
        require(userId.isNotBlank() && secureUserId.isNotBlank())
        validatePage(cursor, count)
        return executor.executeStreaming(StreamingFeedJsonParser::parseVideoPage, { it.statusCode }) {
            requests.createPostRequest("/aweme/v1/web/aweme/listcollection/", collectedParams(userId, secureUserId, cursor, count), cookie)
        }
    }

    private fun collectedParams(userId: String, secureUserId: String, cursor: Long, count: Int) = linkedMapOf(
        "cursor" to cursor.toString(), "count" to count.toString(), "offset" to cursor.toString(),
        "source_type" to "1", "is_top" to "1", "user_id" to userId, "sec_user_id" to secureUserId,
    )

    suspend fun fetchUserVideos(cookie: SessionCookie, secureUserId: String, cursor: Long = 0, count: Int = 20): JsonObject {
        require(secureUserId.isNotBlank())
        validatePage(cursor, count)
        return get("/aweme/v1/web/aweme/post/", userVideosParams(secureUserId, cursor, count), cookie)
    }

    internal suspend fun fetchUserVideosStreaming(cookie: SessionCookie, secureUserId: String, cursor: Long = 0, count: Int = 20): StreamingVideoPageDto {
        require(secureUserId.isNotBlank())
        validatePage(cursor, count)
        return getStreaming("/aweme/v1/web/aweme/post/", userVideosParams(secureUserId, cursor, count), cookie)
    }

    private fun userVideosParams(secureUserId: String, cursor: Long, count: Int) = linkedMapOf(
        "sec_user_id" to secureUserId, "count" to count.toString(), "max_cursor" to cursor.toString(),
        "locate_query" to "false", "show_live_replay_strategy" to "1", "need_time_list" to if (cursor == 0L) "1" else "0",
        "time_list_query" to "0", "publish_video_strategy_type" to "2",
    )

    suspend fun fetchHistory(cookie: SessionCookie, cursor: Long = 0, count: Int = 20): JsonObject {
        validatePage(cursor, count)
        return get("/aweme/v1/web/history/read/", historyParams(cursor, count), cookie)
    }

    internal suspend fun fetchHistoryStreaming(cookie: SessionCookie, cursor: Long = 0, count: Int = 20): StreamingVideoPageDto {
        validatePage(cursor, count)
        return getStreaming("/aweme/v1/web/history/read/", historyParams(cursor, count), cookie)
    }

    private fun historyParams(cursor: Long, count: Int) = linkedMapOf(
        "count" to count.toString(), "max_cursor" to cursor.toString(), "directory" to "0", "category" to "0", "status" to "0",
    )

    suspend fun fetchFollowing(cookie: SessionCookie, userId: String, secureUserId: String, offset: Long = 0, count: Int = 20): JsonObject {
        require(userId.isNotBlank() && secureUserId.isNotBlank())
        validatePage(offset, count)
        return get("/aweme/v1/web/user/following/list/", linkedMapOf(
            "user_id" to userId, "sec_user_id" to secureUserId, "count" to count.toString(), "offset" to offset.toString(),
            "max_time" to "0", "min_time" to "0", "source_type" to "4", "gps_access" to "0", "address_book_access" to "0", "is_top" to "1",
        ), cookie)
    }

    suspend fun fetchRecommendations(cookie: SessionCookie, refreshIndex: Long = DEFAULT_RECOMMENDATION_REFRESH_INDEX, count: Int = 20): JsonObject {
        validatePage(refreshIndex, count)
        return get("/aweme/v1/web/tab/feed/", recommendationParams(refreshIndex, count), cookie)
    }

    internal suspend fun fetchRecommendationsStreaming(
        cookie: SessionCookie,
        refreshIndex: Long = DEFAULT_RECOMMENDATION_REFRESH_INDEX,
        count: Int = 20,
    ): StreamingRecommendationResponseDto {
        validatePage(refreshIndex, count)
        return executor.executeStreaming(StreamingFeedJsonParser::parseRecommendations, { it.statusCode }) {
            requests.createGetRequest("/aweme/v1/web/tab/feed/", recommendationParams(refreshIndex, count), cookie)
        }
    }

    private fun recommendationParams(refreshIndex: Long, count: Int) = linkedMapOf(
        "tag_id" to "", "share_aweme_id" to "", "live_insert_type" to "", "count" to count.toString(),
        "refresh_index" to refreshIndex.toString(), "video_type_select" to "1",
        "aweme_pc_rec_raw_data" to """{"is_client":false,"ff_danmaku_status":1,"danmaku_switch_status":1,"is_auto_play":0,"is_full_screen":0,"is_full_webscreen":0,"is_mute":0,"is_speed":1,"is_visible":1,"related_recommend":1}""",
    )

    suspend fun searchVideos(cookie: SessionCookie, keyword: String, offset: Long = 0, count: Int = 15): JsonObject {
        validateKeyword(keyword)
        validatePage(offset, count)
        val referer = "https://www.douyin.com/search/${java.net.URLEncoder.encode(keyword, "UTF-8")}?type=general"
        return executor.execute {
            requests.createGetRequest("/aweme/v1/web/general/search/single/", searchParams(keyword, offset, count), cookie, referer)
        }
    }

    internal suspend fun searchVideosStreaming(cookie: SessionCookie, keyword: String, offset: Long = 0, count: Int = 15): StreamingSearchResponseDto {
        validateKeyword(keyword)
        validatePage(offset, count)
        val referer = "https://www.douyin.com/search/${java.net.URLEncoder.encode(keyword, "UTF-8")}?type=general"
        return executor.executeStreaming(StreamingFeedJsonParser::parseSearchResults, { it.statusCode }) {
            requests.createGetRequest("/aweme/v1/web/general/search/single/", searchParams(keyword, offset, count), cookie, referer)
        }
    }

    private fun searchParams(keyword: String, offset: Long, count: Int) = linkedMapOf(
        "search_channel" to "aweme_general", "enable_history" to "0", "keyword" to keyword,
        "query_correct_type" to "1", "offset" to offset.toString(), "count" to count.toString(),
        "need_filter_settings" to "0", "list_type" to "single",
    )

    suspend fun fetchSearchSuggestions(cookie: SessionCookie, keyword: String): JsonObject {
        validateKeyword(keyword)
        return get("/aweme/v1/web/search/sug/", linkedMapOf("keyword" to keyword, "source" to "aweme_video_web"), cookie)
    }

    suspend fun fetchHotSearches(cookie: SessionCookie): JsonObject =
        get("/aweme/v1/web/hot/search/list/", emptyMap(), cookie)

    suspend fun fetchVideoDetail(cookie: SessionCookie, videoId: String): JsonObject {
        require(videoId.matches(Regex("[A-Za-z0-9_-]{1,128}"))) { "Invalid video ID" }
        return executor.execute {
            requests.createGetRequest("/aweme/v1/web/aweme/detail/", mapOf("aweme_id" to videoId),
                cookie, "https://www.douyin.com/video/$videoId")
        }
    }

    internal suspend fun fetchVideoDetailStreaming(cookie: SessionCookie, videoId: String): StreamingVideoDetailResponseDto {
        require(videoId.matches(Regex("[A-Za-z0-9_-]{1,128}"))) { "Invalid video ID" }
        return executor.executeStreaming(StreamingFeedJsonParser::parseVideoDetail, { it.statusCode }) {
            requests.createGetRequest("/aweme/v1/web/aweme/detail/", mapOf("aweme_id" to videoId),
                cookie, "https://www.douyin.com/video/$videoId")
        }
    }

    suspend fun fetchFollowedLiveRooms(cookie: SessionCookie): JsonObject =
        get("/webcast/web/feed/follow/", mapOf("scene" to "aweme_pc_follow_top"), cookie)

    suspend fun fetchDanmaku(cookie: SessionCookie, videoId: String, startMillis: Long, endMillis: Long,
        durationMillis: Long, token: DanmakuAccessToken): JsonObject {
        require(videoId.matches(Regex("[A-Za-z0-9_-]{1,128}"))) { "Invalid video ID" }
        require(startMillis >= 0 && endMillis > startMillis && endMillis <= durationMillis && endMillis - startMillis <= 60_000)
        require(!token.isEmpty) { "Danmaku token required" }
        return executor.execute {
            requests.createGetRequest("/aweme/v1/web/danmaku/get_v2/", linkedMapOf(
                "app_name" to "aweme", "format" to "json", "group_id" to videoId, "item_id" to videoId,
                "start_time" to startMillis.toString(), "end_time" to endMillis.toString(), "duration" to durationMillis.toString(),
                "authentication_token" to token.toRequestValue(), "pc_libra_divert" to "Windows", "support_h265" to "0",
                "support_dash" to "1", "version_code" to "170400", "version_name" to "17.4.0",
            ), cookie, "https://www.douyin.com/video/$videoId")
        }
    }

    private fun validateKeyword(keyword: String) {
        require(keyword.isNotBlank() && keyword.length <= 200 && keyword.none { it.isISOControl() }) { "Invalid search query" }
    }

    private suspend fun get(path: String, parameters: Map<String, String>, cookie: SessionCookie) =
        executor.execute { requests.createGetRequest(path, parameters, cookie) }

    private suspend fun getStreaming(path: String, parameters: Map<String, String>, cookie: SessionCookie) =
        executor.executeStreaming(StreamingFeedJsonParser::parseVideoPage, { it.statusCode }) {
            requests.createGetRequest(path, parameters, cookie)
        }

    private fun validatePage(cursor: Long, count: Int) {
        require(cursor >= 0 && count in 1..100) { "Invalid pagination" }
    }

    companion object {
        const val DEFAULT_RECOMMENDATION_REFRESH_INDEX = 1L
        private val SAFE_VIDEO_ID = Regex("[A-Za-z0-9_-]{1,128}")
        private val SAFE_USER_ID = Regex("[A-Za-z0-9_-]{1,256}")
    }
}
