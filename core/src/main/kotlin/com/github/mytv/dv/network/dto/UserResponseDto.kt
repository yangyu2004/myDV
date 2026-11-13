package com.github.mytv.dv.network.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

@Serializable
internal data class UserProfileResponseDto(val user: UserProfileDto? = null)

@Serializable
internal data class UserProfileDto(
    @SerialName("uid") @Serializable(with = FlexibleStringSerializer::class) val userId: String = "",
    @SerialName("id_str") @Serializable(with = FlexibleStringSerializer::class) val fallbackUserId: String = "",
    @SerialName("sec_uid") @Serializable(with = FlexibleStringSerializer::class) val secureUserId: String = "",
    @Serializable(with = FlexibleStringSerializer::class) val nickname: String = "",
    @SerialName("avatar_thumb") val thumbnail: UrlListDto? = null,
    @SerialName("avatar_medium") val avatar: UrlListDto? = null,
    @SerialName("signature") @Serializable(with = FlexibleStringSerializer::class) val biography: String = "",
    @SerialName("follower_count") @Serializable(with = FlexibleLongSerializer::class) val followerCount: Long = 0,
    @SerialName("following_count") @Serializable(with = FlexibleLongSerializer::class) val followingCount: Long = 0,
    @SerialName("total_favorited") @Serializable(with = FlexibleLongSerializer::class) val receivedLikeCount: Long = 0,
    @SerialName("aweme_count") @Serializable(with = FlexibleLongSerializer::class) val publishedVideoCount: Long = 0,
    @SerialName("favoriting_count") @Serializable(with = FlexibleLongSerializer::class) val likedVideoCount: Long = 0,
    @SerialName("follow_status") @Serializable(with = FlexibleIntSerializer::class) val followStatus: Int = 0,
)

@Serializable
internal data class FollowingPageDto(
    val followings: List<JsonElement>? = null,
    @SerialName("has_more") @Serializable(with = FlexibleBooleanSerializer::class) val hasMore: Boolean = false,
    @SerialName("offset") @Serializable(with = FlexibleLongSerializer::class) val nextOffset: Long = 0,
)
