package com.github.mytv.dv.domain.danmaku

enum class DanmakuFontSize(val scale: Float) { EXTRA_SMALL(0.5f), SMALL(0.75f), MEDIUM(1f), LARGE(1.25f), EXTRA_LARGE(1.5f) }
enum class DanmakuSpeed(val scale: Float) { SLOW(0.5f), NORMAL(1f), FAST(1.5f) }

data class DanmakuSettings(
    val isEnabled: Boolean = true,
    val opacity: Float = 1f,
    val areaFraction: Float = 1f,
    val fontSize: DanmakuFontSize = DanmakuFontSize.MEDIUM,
    val speed: DanmakuSpeed = DanmakuSpeed.NORMAL,
) {
    init { require(opacity in OPACITIES && areaFraction in AREAS) }
    val traversalDurationMillis: Long get() = (8000 / speed.scale).toLong()
    companion object {
        val OPACITIES = listOf(0f, 0.25f, 0.5f, 0.75f, 1f)
        val AREAS = listOf(0.1f, 0.25f, 0.5f, 0.75f, 1f)
    }
}
