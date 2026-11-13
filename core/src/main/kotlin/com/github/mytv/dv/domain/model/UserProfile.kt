package com.github.mytv.dv.domain.model

data class UserProfile(
    val userId: String,
    val secureUserId: String,
    val nickname: String,
    val avatarUrls: List<String> = emptyList(),
    val biography: String = "",
    val followerCount: Long = 0,
    val followingCount: Long = 0,
    val receivedLikeCount: Long = 0,
    val publishedVideoCount: Long = 0,
    val likedVideoCount: Long = 0,
    val isFollowed: Boolean = false,
)
