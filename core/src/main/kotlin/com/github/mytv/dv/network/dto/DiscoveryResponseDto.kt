package com.github.mytv.dv.network.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

@Serializable
internal data class RecommendationResponseDto(
    @SerialName("aweme_list") val videos: List<JsonElement>? = null,
    val cards: List<JsonElement>? = null,
    @SerialName("has_more") @Serializable(with = FlexibleBooleanSerializer::class) val hasMore: Boolean = true,
)

@Serializable
internal data class SearchResponseDto(
    val data: List<JsonElement>? = null,
    @SerialName("aweme_list") val videos: List<JsonElement>? = null,
    @SerialName("cursor") @Serializable(with = FlexibleLongSerializer::class) val nextCursor: Long = 0,
    @SerialName("has_more") @Serializable(with = FlexibleBooleanSerializer::class) val hasMore: Boolean = false,
    @SerialName("search_nil_info") val searchNilInfo: SearchNilInfoDto? = null,
)

@Serializable
internal data class SearchNilInfoDto(
    @SerialName("search_nil_type") @Serializable(with = FlexibleStringSerializer::class) val nilType: String = "",
    @SerialName("search_nil_item") @Serializable(with = FlexibleStringSerializer::class) val nilItem: String = "",
)

@Serializable
internal data class SearchItemDto(@SerialName("aweme_info") val video: VideoItemDto? = null)

@Serializable
internal data class SearchSuggestionsDto(
    val data: List<JsonElement>? = null,
    @SerialName("sug_list") val sugList: List<JsonElement>? = null,
)

@Serializable
internal data class SearchSuggestionDto(
    @Serializable(with = FlexibleStringSerializer::class) val content: String = "",
    @Serializable(with = FlexibleStringSerializer::class) val keyword: String = "",
)

@Serializable
internal data class HotSearchResponseDto(val data: HotSearchDataDto? = null)

@Serializable
internal data class HotSearchDataDto(@SerialName("word_list") val words: List<JsonElement>? = null)

@Serializable
internal data class HotSearchTermDto(
    @Serializable(with = FlexibleStringSerializer::class) val word: String = "",
    @SerialName("hot_value") @Serializable(with = FlexibleLongSerializer::class) val popularity: Long = 0,
    @SerialName("position") @Serializable(with = FlexibleIntSerializer::class) val rank: Int = 0,
)

@Serializable
internal data class VideoDetailResponseDto(@SerialName("aweme_detail") val video: VideoItemDto? = null)

@Serializable
internal data class LiveFeedResponseDto(val data: LiveFeedDataDto? = null)

@Serializable
internal data class LiveFeedDataDto(val data: List<JsonElement>? = null)

@Serializable
internal data class LiveRoomDataDto(
    val room: LiveRoomDto? = null,
    @SerialName("rawdata") @Serializable(with = FlexibleStringSerializer::class) val rawData: String = "",
    @SerialName("web_rid") @Serializable(with = FlexibleStringSerializer::class) val webRoomId: String = "",
)

@Serializable
internal data class LiveRoomDto(
    @SerialName("room_id") @Serializable(with = FlexibleStringSerializer::class) val roomId: String = "",
    @SerialName("room_id_str") @Serializable(with = FlexibleStringSerializer::class) val roomIdStr: String = "",
    @SerialName("id_str") @Serializable(with = FlexibleStringSerializer::class) val idStr: String = "",
    @SerialName("id") @Serializable(with = FlexibleStringSerializer::class) val id: String = "",
    @Serializable(with = FlexibleStringSerializer::class) val title: String = "",
    val cover: UrlListDto? = null,
    @SerialName("user_count_str") @Serializable(with = FlexibleStringSerializer::class) val viewerCountText: String = "",
    val owner: JsonElement? = null,
    @SerialName("stream_url") val streams: LiveStreamsDto? = null,
    @Serializable(with = FlexibleIntSerializer::class) val status: Int = 0,
)

@Serializable
internal data class LiveStreamsDto(
    @SerialName("flv_pull_url") val flvStreams: Map<String, @Serializable(with = FlexibleStringSerializer::class) String>? = null,
    @SerialName("hls_pull_url_map") val hlsStreams: Map<String, @Serializable(with = FlexibleStringSerializer::class) String>? = null,
)

internal data class StreamingCardDto(
    val aweme: StreamingVideoItemDto? = null,
    val awemeInfo: StreamingVideoItemDto? = null,
)

internal data class StreamingRecommendationResponseDto(
    val statusCode: Int? = null,
    val videos: List<StreamingVideoItemDto>? = null,
    val rawVideoCount: Int = 0,
    val cards: List<StreamingCardDto>? = null,
    val rawCardCount: Int = 0,
    val hasMore: Boolean = true,
)

internal data class StreamingSearchItemDto(
    val video: StreamingVideoItemDto? = null,
)

internal data class StreamingSearchResponseDto(
    val statusCode: Int? = null,
    val data: List<StreamingSearchItemDto>? = null,
    val videos: List<StreamingVideoItemDto>? = null,
    val nextCursor: Long = 0,
    val hasMore: Boolean = false,
    val searchNilInfo: SearchNilInfoDto? = null,
)

internal data class StreamingVideoDetailResponseDto(
    val statusCode: Int? = null,
    val video: StreamingVideoItemDto? = null,
)
