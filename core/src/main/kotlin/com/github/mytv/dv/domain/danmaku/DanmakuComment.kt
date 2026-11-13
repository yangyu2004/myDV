package com.github.mytv.dv.domain.danmaku

data class DanmakuComment(val commentId: String, val text: String, val offsetMillis: Long) {
    @Volatile internal var assignedLane: Int = -1
    @Volatile internal var assignedLaneCount: Int = 0
    @Volatile internal var assignedDurationMillis: Long = 0L
}

/** Kept in memory only. Avoid exposing the service token through model toString(). */
class DanmakuAccessToken(private val value: String) {
    init { require(value.length <= 16_384 && value.none { it.isISOControl() }) { "Invalid danmaku token" } }
    val isEmpty: Boolean get() = value.isBlank()
    fun toRequestValue(): String = value
    override fun toString(): String = "DanmakuAccessToken(REDACTED)"
}
