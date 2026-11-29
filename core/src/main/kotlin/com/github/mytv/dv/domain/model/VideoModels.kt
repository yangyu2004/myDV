package com.github.mytv.dv.domain.model

import com.github.mytv.dv.domain.danmaku.DanmakuAccessToken

typealias VideoQuality = com.github.mytv.dv.domain.playback.VideoQuality

/** A playable address and its ordered CDN candidates. */
data class PlayAddress(
    val urlList: List<String> = emptyList(),
    val width: Int = 0,
    val height: Int = 0,
)
data class BitRate(
    val gearName: String? = null,
    val playAddress: PlayAddress? = null,
    val playAddressH264: PlayAddress? = null,
    val playAddressHevc: PlayAddress? = null,
)

data class VideoMedia(
    val bitRates: List<BitRate> = emptyList(),
    val playAddress: PlayAddress? = null,
    val coverUrls: List<String> = emptyList(),
    val durationMillis: Long = 0,
    val width: Int = 0,
    val height: Int = 0,
    val danmakuToken: DanmakuAccessToken? = null,
    val playAddressH264: PlayAddress? = null,
    val playAddressHevc: PlayAddress? = null,
)

data class VideoItem(
    val video: VideoMedia? = null,
    val videoId: String = "",
    val description: String = "",
    val author: UserProfile? = null,
    val statistics: VideoStatistics = VideoStatistics(),
    val createdAtSeconds: Long = 0,
    val contentType: Int = 0,
    val danmakuToken: DanmakuAccessToken? = null,
    val isLiked: Boolean = false,
    val isCollected: Boolean = false,
)

data class VideoStatistics(
    val likeCount: Long = 0,
    val commentCount: Long = 0,
    val shareCount: Long = 0,
    val collectionCount: Long = 0,
    val playCount: Long = 0,
)
