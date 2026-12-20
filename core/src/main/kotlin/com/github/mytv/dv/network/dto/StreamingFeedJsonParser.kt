package com.github.mytv.dv.network.dto

import com.github.mytv.dv.network.ApiException
import java.io.Reader
import java.io.StringReader

/**
 * Zero-DOM streaming parser for Douyin feed/search/library/detail endpoints.
 *
 * Guarantees:
 * - Unknown fields (e.g. huge tracking blobs) are skipped with zero heap allocation.
 * - Malformed individual array elements or nested objects are skipped per-item without failing the page.
 * - Top-level structural mismatches on business fields set `malformed*` flags instead of throwing early,
 *   so [com.github.mytv.dv.network.SignedRequestExecutor] always validates `status_code` first.
 */
internal object StreamingFeedJsonParser {

    fun parseVideoPage(reader: Reader): StreamingVideoPageDto {
        val json = StreamingJsonReader(reader)
        if (json.peek() != JsonToken.BEGIN_OBJECT) throw ApiException.InvalidResponse()
        var statusCode: Int? = null
        var videos: MutableList<StreamingVideoItemDto>? = null
        var rawVideoCount = 0
        var malformedVideos = false
        var hasMore = false
        var maxCursor = 0L
        var cursor = 0L

        json.beginObject()
        while (json.hasNextProperty()) {
            when (json.nextName()) {
                "status_code" -> statusCode = json.readStrictStatusCode()
                "aweme_list" -> when (json.peek()) {
                    JsonToken.BEGIN_ARRAY -> {
                        malformedVideos = false
                        rawVideoCount = 0
                        val list = ArrayList<StreamingVideoItemDto>()
                        json.beginArray()
                        while (json.hasNextElement()) {
                            rawVideoCount += 1
                            parseVideoItemOrSkip(json)?.let(list::add)
                        }
                        json.endArray()
                        videos = list
                    }
                    JsonToken.NULL -> {
                        json.nextNull()
                        malformedVideos = false
                        rawVideoCount = 0
                        videos = null
                    }
                    else -> {
                        json.skipValue()
                        malformedVideos = true
                        videos = null
                    }
                }
                "has_more" -> hasMore = json.readFlexibleBoolean()
                "max_cursor" -> maxCursor = json.readFlexibleLong()
                "cursor" -> cursor = json.readFlexibleLong()
                else -> json.skipValue()
            }
        }
        json.endObject()
        json.expectEof()

        return StreamingVideoPageDto(
            statusCode = statusCode,
            videos = videos,
            rawVideoCount = rawVideoCount,
            malformedVideos = malformedVideos,
            hasMore = hasMore,
            maxCursor = maxCursor,
            cursor = cursor,
        )
    }

    fun parseRecommendations(reader: Reader): StreamingRecommendationResponseDto {
        val json = StreamingJsonReader(reader)
        if (json.peek() != JsonToken.BEGIN_OBJECT) throw ApiException.InvalidResponse()
        var statusCode: Int? = null
        var videos: MutableList<StreamingVideoItemDto>? = null
        var rawVideoCount = 0
        var cards: MutableList<StreamingCardDto>? = null
        var rawCardCount = 0
        var hasMore = true

        json.beginObject()
        while (json.hasNextProperty()) {
            when (json.nextName()) {
                "status_code" -> statusCode = json.readStrictStatusCode()
                "aweme_list" -> when (json.peek()) {
                    JsonToken.BEGIN_ARRAY -> {
                        rawVideoCount = 0
                        val list = ArrayList<StreamingVideoItemDto>()
                        json.beginArray()
                        while (json.hasNextElement()) {
                            rawVideoCount += 1
                            parseVideoItemOrSkip(json)?.let(list::add)
                        }
                        json.endArray()
                        videos = list
                    }
                    JsonToken.NULL -> {
                        json.nextNull()
                        rawVideoCount = 0
                        videos = null
                    }
                    else -> {
                        json.skipValue()
                        rawVideoCount = 0
                        videos = null
                    }
                }
                "cards" -> when (json.peek()) {
                    JsonToken.BEGIN_ARRAY -> {
                        rawCardCount = 0
                        val list = ArrayList<StreamingCardDto>()
                        json.beginArray()
                        while (json.hasNextElement()) {
                            rawCardCount += 1
                            parseCardOrSkip(json)?.let(list::add)
                        }
                        json.endArray()
                        cards = list
                    }
                    JsonToken.NULL -> {
                        json.nextNull()
                        rawCardCount = 0
                        cards = null
                    }
                    else -> {
                        json.skipValue()
                        rawCardCount = 0
                        cards = null
                    }
                }
                "has_more" -> hasMore = json.readFlexibleBoolean()
                else -> json.skipValue()
            }
        }
        json.endObject()
        json.expectEof()

        return StreamingRecommendationResponseDto(
            statusCode = statusCode,
            videos = videos,
            rawVideoCount = rawVideoCount,
            cards = cards,
            rawCardCount = rawCardCount,
            hasMore = hasMore,
        )
    }

    fun parseSearchResults(reader: Reader): StreamingSearchResponseDto {
        val json = StreamingJsonReader(reader)
        if (json.peek() != JsonToken.BEGIN_OBJECT) throw ApiException.InvalidResponse()
        var statusCode: Int? = null
        var data: MutableList<StreamingSearchItemDto>? = null
        var videos: MutableList<StreamingVideoItemDto>? = null
        var nextCursor = 0L
        var hasMore = false
        var searchNilInfo: SearchNilInfoDto? = null

        json.beginObject()
        while (json.hasNextProperty()) {
            when (json.nextName()) {
                "status_code" -> statusCode = json.readStrictStatusCode()
                "data" -> when (json.peek()) {
                    JsonToken.BEGIN_ARRAY -> {
                        val list = ArrayList<StreamingSearchItemDto>()
                        json.beginArray()
                        while (json.hasNextElement()) {
                            parseSearchItemOrSkip(json)?.let(list::add)
                        }
                        json.endArray()
                        data = list
                    }
                    JsonToken.NULL -> {
                        json.nextNull()
                        data = null
                    }
                    else -> {
                        json.skipValue()
                        data = null
                    }
                }
                "aweme_list" -> when (json.peek()) {
                    JsonToken.BEGIN_ARRAY -> {
                        val list = ArrayList<StreamingVideoItemDto>()
                        json.beginArray()
                        while (json.hasNextElement()) {
                            parseVideoItemOrSkip(json)?.let(list::add)
                        }
                        json.endArray()
                        videos = list
                    }
                    JsonToken.NULL -> {
                        json.nextNull()
                        videos = null
                    }
                    else -> {
                        json.skipValue()
                        videos = null
                    }
                }
                "cursor" -> nextCursor = json.readFlexibleLong()
                "has_more" -> hasMore = json.readFlexibleBoolean()
                "search_nil_info" -> searchNilInfo = parseSearchNilInfoOrSkip(json)
                else -> json.skipValue()
            }
        }
        json.endObject()
        json.expectEof()

        return StreamingSearchResponseDto(
            statusCode = statusCode,
            data = data,
            videos = videos,
            nextCursor = nextCursor,
            hasMore = hasMore,
            searchNilInfo = searchNilInfo,
        )
    }

    fun parseVideoDetail(reader: Reader): StreamingVideoDetailResponseDto {
        val json = StreamingJsonReader(reader)
        if (json.peek() != JsonToken.BEGIN_OBJECT) throw ApiException.InvalidResponse()
        var statusCode: Int? = null
        var video: StreamingVideoItemDto? = null

        json.beginObject()
        while (json.hasNextProperty()) {
            when (json.nextName()) {
                "status_code" -> statusCode = json.readStrictStatusCode()
                "aweme_detail" -> video = parseVideoItemOrSkip(json)
                else -> json.skipValue()
            }
        }
        json.endObject()
        json.expectEof()

        return StreamingVideoDetailResponseDto(
            statusCode = statusCode,
            video = video,
        )
    }

    private fun parseCardOrSkip(json: StreamingJsonReader): StreamingCardDto? {
        if (json.peek() != JsonToken.BEGIN_OBJECT) {
            json.skipValue()
            return null
        }
        var aweme: StreamingVideoItemDto? = null
        var awemeInfo: StreamingVideoItemDto? = null
        json.beginObject()
        while (json.hasNextProperty()) {
            when (json.nextName()) {
                "aweme" -> aweme = parseCardAwemeOrSkip(json)
                "aweme_info" -> awemeInfo = parseCardAwemeOrSkip(json)
                else -> json.skipValue()
            }
        }
        json.endObject()
        return if (aweme != null || awemeInfo != null) StreamingCardDto(aweme, awemeInfo) else null
    }

    private fun parseCardAwemeOrSkip(json: StreamingJsonReader): StreamingVideoItemDto? = when (json.peek()) {
        JsonToken.BEGIN_OBJECT -> parseVideoItem(json)
        JsonToken.STRING -> {
            val raw = json.nextString()
            if (raw.isBlank()) {
                null
            } else {
                runCatching {
                    val nested = StreamingJsonReader(StringReader(raw))
                    val item = parseVideoItemOrSkip(nested)
                    nested.expectEof()
                    item
                }.getOrNull()
            }
        }
        else -> {
            json.skipValue()
            null
        }
    }

    private fun parseSearchItemOrSkip(json: StreamingJsonReader): StreamingSearchItemDto? {
        if (json.peek() != JsonToken.BEGIN_OBJECT) {
            json.skipValue()
            return null
        }
        var video: StreamingVideoItemDto? = null
        json.beginObject()
        while (json.hasNextProperty()) {
            when (json.nextName()) {
                "aweme_info" -> video = parseVideoItemOrSkip(json)
                else -> json.skipValue()
            }
        }
        json.endObject()
        return video?.let(::StreamingSearchItemDto)
    }

    private fun parseSearchNilInfoOrSkip(json: StreamingJsonReader): SearchNilInfoDto? {
        if (json.peek() != JsonToken.BEGIN_OBJECT) {
            json.skipValue()
            return null
        }
        var nilType = ""
        var nilItem = ""
        json.beginObject()
        while (json.hasNextProperty()) {
            when (json.nextName()) {
                "search_nil_type" -> nilType = json.readFlexibleString()
                "search_nil_item" -> nilItem = json.readFlexibleString()
                else -> json.skipValue()
            }
        }
        json.endObject()
        return SearchNilInfoDto(nilType = nilType, nilItem = nilItem)
    }

    private fun parseVideoItemOrSkip(json: StreamingJsonReader): StreamingVideoItemDto? {
        if (json.peek() != JsonToken.BEGIN_OBJECT) {
            json.skipValue()
            return null
        }
        return parseVideoItem(json)
    }

    private fun parseVideoItem(json: StreamingJsonReader): StreamingVideoItemDto {
        var videoId = ""
        var description = ""
        var video: StreamingVideoMediaDto? = null
        var danmakuToken = ""
        var author: UserProfileDto? = null
        var statistics: VideoStatisticsDto? = null
        var createdAtSeconds = 0L
        var contentType = 0
        var isLiked = false
        var isCollected = false

        json.beginObject()
        while (json.hasNextProperty()) {
            when (json.nextName()) {
                "aweme_id" -> videoId = json.readFlexibleString()
                "desc" -> description = json.readFlexibleString()
                "video" -> video = parseVideoMediaOrSkip(json)
                "authentication_token" -> danmakuToken = json.readFlexibleString()
                "author" -> author = parseUserProfileOrSkip(json)
                "statistics" -> statistics = parseStatisticsOrSkip(json)
                "create_time" -> createdAtSeconds = json.readFlexibleLong()
                "aweme_type" -> contentType = json.readFlexibleInt()
                "user_digged" -> isLiked = json.readPositiveFlag()
                "collect_stat" -> isCollected = json.readPositiveFlag()
                else -> json.skipValue()
            }
        }
        json.endObject()

        return StreamingVideoItemDto(
            videoId = videoId,
            description = description,
            video = video,
            danmakuToken = danmakuToken,
            author = author,
            statistics = statistics,
            createdAtSeconds = createdAtSeconds,
            contentType = contentType,
            isLiked = isLiked,
            isCollected = isCollected,
        )
    }

    private fun parseVideoMediaOrSkip(json: StreamingJsonReader): StreamingVideoMediaDto? {
        if (json.peek() != JsonToken.BEGIN_OBJECT) {
            json.skipValue()
            return null
        }
        var bitRates: MutableList<BitRateDto>? = null
        var playAddress: UrlListDto? = null
        var playAddressH264: UrlListDto? = null
        var cover: UrlListDto? = null
        var durationMillis = 0L
        var width = 0
        var height = 0
        var danmakuToken = ""

        json.beginObject()
        while (json.hasNextProperty()) {
            when (json.nextName()) {
                "bit_rate" -> {
                    if (json.peek() == JsonToken.BEGIN_ARRAY) {
                        val list = ArrayList<BitRateDto>()
                        json.beginArray()
                        while (json.hasNextElement()) {
                            parseBitRateOrSkip(json)?.let(list::add)
                        }
                        json.endArray()
                        bitRates = list
                    } else {
                        json.skipValue()
                    }
                }
                "play_addr" -> playAddress = parseUrlListOrSkip(json)
                "play_addr_h264" -> playAddressH264 = parseUrlListOrSkip(json)
                "cover" -> cover = parseUrlListOrSkip(json)
                "duration" -> durationMillis = json.readFlexibleLong()
                "width" -> width = json.readFlexibleInt()
                "height" -> height = json.readFlexibleInt()
                "authentication_token" -> danmakuToken = json.readFlexibleString()
                else -> json.skipValue()
            }
        }
        json.endObject()

        return StreamingVideoMediaDto(
            bitRates = bitRates,
            playAddress = playAddress,
            playAddressH264 = playAddressH264,
            cover = cover,
            durationMillis = durationMillis,
            width = width,
            height = height,
            danmakuToken = danmakuToken,
        )
    }

    private fun parseBitRateOrSkip(json: StreamingJsonReader): BitRateDto? {
        if (json.peek() != JsonToken.BEGIN_OBJECT) {
            json.skipValue()
            return null
        }
        var gearName = ""
        var playAddress: UrlListDto? = null
        var playAddressH264: UrlListDto? = null
        var isBytevc1 = false

        json.beginObject()
        while (json.hasNextProperty()) {
            when (json.nextName()) {
                "gear_name" -> gearName = json.readFlexibleString()
                "play_addr" -> playAddress = parseUrlListOrSkip(json)
                "play_addr_h264" -> playAddressH264 = parseUrlListOrSkip(json)
                "is_bytevc1" -> isBytevc1 = json.readPositiveFlag()
                else -> json.skipValue()
            }
        }
        json.endObject()

        return BitRateDto(
            gearName = gearName,
            playAddress = playAddress,
            playAddressH264 = playAddressH264,
            isBytevc1 = isBytevc1,
        )
    }

    private fun parseUrlListOrSkip(json: StreamingJsonReader): UrlListDto? {
        if (json.peek() != JsonToken.BEGIN_OBJECT) {
            json.skipValue()
            return null
        }
        var urls: MutableList<String>? = null
        var width = 0
        var height = 0

        json.beginObject()
        while (json.hasNextProperty()) {
            when (json.nextName()) {
                "url_list" -> {
                    if (json.peek() == JsonToken.BEGIN_ARRAY) {
                        val list = ArrayList<String>()
                        json.beginArray()
                        while (json.hasNextElement()) {
                            list.add(json.readFlexibleString())
                        }
                        json.endArray()
                        urls = list
                    } else {
                        json.skipValue()
                    }
                }
                "width" -> width = json.readFlexibleInt()
                "height" -> height = json.readFlexibleInt()
                else -> json.skipValue()
            }
        }
        json.endObject()

        return UrlListDto(urls = urls, width = width, height = height)
    }

    private fun parseUserProfileOrSkip(json: StreamingJsonReader): UserProfileDto? {
        if (json.peek() != JsonToken.BEGIN_OBJECT) {
            json.skipValue()
            return null
        }
        var userId = ""
        var fallbackUserId = ""
        var secureUserId = ""
        var nickname = ""
        var thumbnail: UrlListDto? = null
        var avatar: UrlListDto? = null
        var biography = ""
        var followerCount = 0L
        var followingCount = 0L
        var receivedLikeCount = 0L
        var publishedVideoCount = 0L
        var likedVideoCount = 0L
        var followStatus = 0

        json.beginObject()
        while (json.hasNextProperty()) {
            when (json.nextName()) {
                "uid" -> userId = json.readFlexibleString()
                "id_str" -> fallbackUserId = json.readFlexibleString()
                "sec_uid" -> secureUserId = json.readFlexibleString()
                "nickname" -> nickname = json.readFlexibleString()
                "avatar_thumb" -> thumbnail = parseUrlListOrSkip(json)
                "avatar_medium" -> avatar = parseUrlListOrSkip(json)
                "signature" -> biography = json.readFlexibleString()
                "follower_count" -> followerCount = json.readFlexibleLong()
                "following_count" -> followingCount = json.readFlexibleLong()
                "total_favorited" -> receivedLikeCount = json.readFlexibleLong()
                "aweme_count" -> publishedVideoCount = json.readFlexibleLong()
                "favoriting_count" -> likedVideoCount = json.readFlexibleLong()
                "follow_status" -> followStatus = json.readFlexibleInt()
                else -> json.skipValue()
            }
        }
        json.endObject()

        return UserProfileDto(
            userId = userId,
            fallbackUserId = fallbackUserId,
            secureUserId = secureUserId,
            nickname = nickname,
            thumbnail = thumbnail,
            avatar = avatar,
            biography = biography,
            followerCount = followerCount,
            followingCount = followingCount,
            receivedLikeCount = receivedLikeCount,
            publishedVideoCount = publishedVideoCount,
            likedVideoCount = likedVideoCount,
            followStatus = followStatus,
        )
    }

    private fun parseStatisticsOrSkip(json: StreamingJsonReader): VideoStatisticsDto? {
        if (json.peek() != JsonToken.BEGIN_OBJECT) {
            json.skipValue()
            return null
        }
        var likeCount = 0L
        var commentCount = 0L
        var shareCount = 0L
        var collectionCount = 0L
        var playCount = 0L

        json.beginObject()
        while (json.hasNextProperty()) {
            when (json.nextName()) {
                "digg_count" -> likeCount = json.readFlexibleLong()
                "comment_count" -> commentCount = json.readFlexibleLong()
                "share_count" -> shareCount = json.readFlexibleLong()
                "collect_count" -> collectionCount = json.readFlexibleLong()
                "play_count" -> playCount = json.readFlexibleLong()
                else -> json.skipValue()
            }
        }
        json.endObject()

        return VideoStatisticsDto(
            likeCount = likeCount,
            commentCount = commentCount,
            shareCount = shareCount,
            collectionCount = collectionCount,
            playCount = playCount,
        )
    }
}
