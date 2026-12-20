package com.github.mytv.dv.network.dto

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.*
import java.util.Locale

/** Tolerant boolean serializer accepting booleans, integers (!= 0), numeric/boolean strings and null. */
object FlexibleBooleanSerializer : KSerializer<Boolean> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("com.github.mytv.dv.network.dto.FlexibleBoolean", PrimitiveKind.BOOLEAN)

    override fun serialize(encoder: Encoder, value: Boolean) = encoder.encodeBoolean(value)

    override fun deserialize(decoder: Decoder): Boolean {
        val jsonDecoder = decoder as? JsonDecoder ?: return decoder.decodeBoolean()
        return when (val element = jsonDecoder.decodeJsonElement()) {
            is JsonNull -> false
            is JsonPrimitive -> {
                element.booleanOrNull
                    ?: element.longOrNull?.let { it != 0L }
                    ?: when (element.content.trim().lowercase(Locale.US)) {
                        "true", "1" -> true
                        "false", "0", "" -> false
                        else -> element.content.trim().toLongOrNull()?.let { it != 0L } ?: false
                    }
            }
            else -> false
        }
    }
}

/** Tolerant 64-bit integer serializer accepting numbers, numeric strings and null -> 0L. */
object FlexibleLongSerializer : KSerializer<Long> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("com.github.mytv.dv.network.dto.FlexibleLong", PrimitiveKind.LONG)

    override fun serialize(encoder: Encoder, value: Long) = encoder.encodeLong(value)

    override fun deserialize(decoder: Decoder): Long {
        val jsonDecoder = decoder as? JsonDecoder ?: return decoder.decodeLong()
        return when (val element = jsonDecoder.decodeJsonElement()) {
            is JsonNull -> 0L
            is JsonPrimitive -> {
                element.longOrNull
                    ?: element.content.trim().let { text ->
                        text.toLongOrNull() ?: text.toDoubleOrNull()?.toLong() ?: 0L
                    }
            }
            else -> 0L
        }
    }
}

/** Tolerant 32-bit integer serializer accepting numbers, numeric strings and null -> 0. */
object FlexibleIntSerializer : KSerializer<Int> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("com.github.mytv.dv.network.dto.FlexibleInt", PrimitiveKind.INT)

    override fun serialize(encoder: Encoder, value: Int) = encoder.encodeInt(value)

    override fun deserialize(decoder: Decoder): Int {
        val jsonDecoder = decoder as? JsonDecoder ?: return decoder.decodeInt()
        return when (val element = jsonDecoder.decodeJsonElement()) {
            is JsonNull -> 0
            is JsonPrimitive -> {
                element.intOrNull
                    ?: element.longOrNull?.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())?.toInt()
                    ?: element.content.trim().let { text ->
                        text.toIntOrNull() ?: text.toDoubleOrNull()?.toInt() ?: 0
                    }
            }
            else -> 0
        }
    }
}

/** Tolerant string serializer accepting strings, unquoted 64-bit integers/primitives and null -> "". */
object FlexibleStringSerializer : KSerializer<String> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("com.github.mytv.dv.network.dto.FlexibleString", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: String) = encoder.encodeString(value)

    override fun deserialize(decoder: Decoder): String {
        val jsonDecoder = decoder as? JsonDecoder ?: return decoder.decodeString()
        return when (val element = jsonDecoder.decodeJsonElement()) {
            is JsonNull -> ""
            is JsonPrimitive -> element.content
            else -> ""
        }
    }
}

/** Tolerant positive/boolean flag serializer accepting booleans, positive integers (> 0), strings and null. */
object PositiveFlagSerializer : KSerializer<Boolean> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("com.github.mytv.dv.network.dto.PositiveFlag", PrimitiveKind.BOOLEAN)

    override fun serialize(encoder: Encoder, value: Boolean) = encoder.encodeBoolean(value)

    override fun deserialize(decoder: Decoder): Boolean {
        val jsonDecoder = decoder as? JsonDecoder ?: return decoder.decodeBoolean()
        return when (val element = jsonDecoder.decodeJsonElement()) {
            is JsonNull -> false
            is JsonPrimitive -> {
                element.booleanOrNull
                    ?: element.longOrNull?.let { it > 0L }
                    ?: when (element.content.trim().lowercase(Locale.US)) {
                        "true", "1" -> true
                        "false", "0", "" -> false
                        else -> element.content.trim().toLongOrNull()?.let { it > 0L } ?: false
                    }
            }
            else -> false
        }
    }
}

/** Kept as alias for backward compatibility. */
typealias PaginationFlagSerializer = FlexibleBooleanSerializer

internal data class StreamingVideoPageDto(
    val statusCode: Int? = null,
    val videos: List<StreamingVideoItemDto>? = null,
    val rawVideoCount: Int = 0,
    val malformedVideos: Boolean = false,
    val hasMore: Boolean = false,
    val maxCursor: Long = 0,
    val cursor: Long = 0,
) {
    val nextCursor: Long get() = if (maxCursor != 0L) maxCursor else cursor
}

internal data class StreamingVideoItemDto(
    val videoId: String = "",
    val description: String = "",
    val video: StreamingVideoMediaDto? = null,
    val danmakuToken: String = "",
    val author: UserProfileDto? = null,
    val statistics: VideoStatisticsDto? = null,
    val createdAtSeconds: Long = 0,
    val contentType: Int = 0,
    val isLiked: Boolean = false,
    val isCollected: Boolean = false,
)

internal data class StreamingVideoMediaDto(
    val bitRates: List<BitRateDto>? = null,
    val playAddress: UrlListDto? = null,
    val playAddressH264: UrlListDto? = null,
    val cover: UrlListDto? = null,
    val durationMillis: Long = 0,
    val width: Int = 0,
    val height: Int = 0,
    val danmakuToken: String = "",
)

@Serializable
internal data class VideoPageDto(
    @SerialName("aweme_list") val videos: List<JsonElement>? = null,
    @SerialName("has_more") @Serializable(with = FlexibleBooleanSerializer::class) val hasMore: Boolean = false,
    @SerialName("max_cursor") @Serializable(with = FlexibleLongSerializer::class) val maxCursor: Long = 0,
    @SerialName("cursor") @Serializable(with = FlexibleLongSerializer::class) val cursor: Long = 0,
) {
    val nextCursor: Long get() = if (maxCursor != 0L) maxCursor else cursor
}

@Serializable
internal data class VideoItemDto(
    @SerialName("aweme_id") @Serializable(with = FlexibleStringSerializer::class) val videoId: String = "",
    @SerialName("desc") @Serializable(with = FlexibleStringSerializer::class) val description: String = "",
    val video: VideoMediaDto? = null,
    @SerialName("authentication_token") @Serializable(with = FlexibleStringSerializer::class) val danmakuToken: String = "",
    val author: JsonElement? = null,
    val statistics: VideoStatisticsDto? = null,
    @SerialName("create_time") @Serializable(with = FlexibleLongSerializer::class) val createdAtSeconds: Long = 0,
    @SerialName("aweme_type") @Serializable(with = FlexibleIntSerializer::class) val contentType: Int = 0,
    @SerialName("user_digged") @Serializable(with = PositiveFlagSerializer::class) val isLiked: Boolean = false,
    @SerialName("collect_stat") @Serializable(with = PositiveFlagSerializer::class) val isCollected: Boolean = false,
)

@Serializable
internal data class VideoMediaDto(
    @SerialName("bit_rate") val bitRates: List<JsonElement>? = null,
    @SerialName("play_addr") val playAddress: UrlListDto? = null,
    // Douyin serves HEVC (bytevc1) by default to sessions advertising hevc
    // support; this is the H.264 fallback for devices whose decoders reject it.
    @SerialName("play_addr_h264") val playAddressH264: UrlListDto? = null,
    val cover: UrlListDto? = null,
    @SerialName("duration") @Serializable(with = FlexibleLongSerializer::class) val durationMillis: Long = 0,
    @Serializable(with = FlexibleIntSerializer::class) val width: Int = 0,
    @Serializable(with = FlexibleIntSerializer::class) val height: Int = 0,
    @SerialName("authentication_token") @Serializable(with = FlexibleStringSerializer::class) val danmakuToken: String = "",
)

@Serializable
internal data class UrlListDto(
    @SerialName("url_list") val urls: List<@Serializable(with = FlexibleStringSerializer::class) String>? = null,
    @Serializable(with = FlexibleIntSerializer::class) val width: Int = 0,
    @Serializable(with = FlexibleIntSerializer::class) val height: Int = 0,
)

@Serializable
internal data class BitRateDto(
    @SerialName("gear_name") @Serializable(with = FlexibleStringSerializer::class) val gearName: String = "",
    @SerialName("play_addr") val playAddress: UrlListDto? = null,
    @SerialName("play_addr_h264") val playAddressH264: UrlListDto? = null,
    @SerialName("is_bytevc1") @Serializable(with = PositiveFlagSerializer::class) val isBytevc1: Boolean = false,
)

@Serializable
internal data class VideoStatisticsDto(
    @SerialName("digg_count") @Serializable(with = FlexibleLongSerializer::class) val likeCount: Long = 0,
    @SerialName("comment_count") @Serializable(with = FlexibleLongSerializer::class) val commentCount: Long = 0,
    @SerialName("share_count") @Serializable(with = FlexibleLongSerializer::class) val shareCount: Long = 0,
    @SerialName("collect_count") @Serializable(with = FlexibleLongSerializer::class) val collectionCount: Long = 0,
    @SerialName("play_count") @Serializable(with = FlexibleLongSerializer::class) val playCount: Long = 0,
)
