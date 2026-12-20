package com.github.mytv.dv.domain.playback

/** User-selectable video decoding and stream codec preference. */
enum class DecoderStrategy {
    H264_FIRST,
    SMART,
    HARDWARE_FIRST,
    SOFTWARE_FIRST,
    FORCE_H264,
    FORCE_HEVC,
}

/** Codec family inferred for a playback URL candidate from API metadata. */
enum class StreamCodec {
    HEVC,
    H264,
    UNKNOWN,
}

/** Playback URL paired with its inferred stream codec family and dimensions. */
data class PlaybackCandidate(
    val url: String,
    val codec: StreamCodec = StreamCodec.UNKNOWN,
    val width: Int = 0,
    val height: Int = 0,
)

/** Orientation-independent maximum video resolution supported by a hardware decoder. */
data class VideoDimensionLimit(
    val maxLongSide: Int,
    val maxShortSide: Int,
) {
    fun supports(width: Int, height: Int): Boolean {
        if (width <= 0 || height <= 0 || maxLongSide <= 0 || maxShortSide <= 0) return true
        val longSide = maxOf(width, height)
        val shortSide = minOf(width, height)
        return longSide <= maxLongSide && shortSide <= maxShortSide
    }
}

/** Maximum safe hardware video decoder dimensions per codec family on the current device. */
data class HardwareVideoLimits(
    val h264: VideoDimensionLimit? = null,
    val hevc: VideoDimensionLimit? = null,
) {
    fun limitFor(codec: StreamCodec): VideoDimensionLimit? = when (codec) {
        StreamCodec.H264 -> h264
        StreamCodec.HEVC -> hevc
        StreamCodec.UNKNOWN -> h264 ?: hevc
    }
}
