package com.github.mytv.dv.network.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

@Serializable
internal data class DanmakuResponseDto(@SerialName("danmaku_list") val comments: List<JsonElement>? = null)

@Serializable
internal data class DanmakuCommentDto(
    @SerialName("danmaku_id") @Serializable(with = FlexibleStringSerializer::class) val commentId: String = "",
    @Serializable(with = FlexibleStringSerializer::class) val text: String = "",
    @SerialName("offset_time") @Serializable(with = FlexibleLongSerializer::class) val offsetMillis: Long = 0,
    @Serializable(with = FlexibleIntSerializer::class) val status: Int = 0,
    @SerialName("is_ad") @Serializable(with = FlexibleBooleanSerializer::class) val isAdvertisement: Boolean = false,
)
