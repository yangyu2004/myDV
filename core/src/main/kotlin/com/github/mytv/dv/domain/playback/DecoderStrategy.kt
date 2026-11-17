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

/** Playback URL paired with its inferred stream codec family. */
data class PlaybackCandidate(
    val url: String,
    val codec: StreamCodec = StreamCodec.UNKNOWN,
)
