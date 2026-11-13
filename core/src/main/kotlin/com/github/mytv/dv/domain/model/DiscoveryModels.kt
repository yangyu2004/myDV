package com.github.mytv.dv.domain.model

data class HotSearchTerm(val keyword: String, val popularity: Long, val rank: Int)

data class LiveRoom(
    val roomId: String,
    val title: String,
    val coverUrls: List<String>,
    val viewerCountText: String,
    val owner: UserProfile?,
    val hlsStreams: Map<String, String>,
    val flvStreams: Map<String, String>,
    val status: Int,
)
