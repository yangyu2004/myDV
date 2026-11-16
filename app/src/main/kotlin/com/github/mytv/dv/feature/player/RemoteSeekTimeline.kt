package com.github.mytv.dv.feature.player

import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Snapshot representing the current seek-preview / continuous-scrub HUD state.
 * Keeps target preview decoupled from [androidx.media3.common.Player.getCurrentPosition]
 * until the player finishes jumping, preventing stale bar positions or flicker.
 */
internal data class SeekPreviewState(
    val isVisible: Boolean = false,
    val isScrubbing: Boolean = false,
    val isPendingCommit: Boolean = false,
    val direction: Int = 1,
    val anchorPositionMillis: Long = 0L,
    val targetPositionMillis: Long = 0L,
    val durationMillis: Long = 0L,
    val bufferedPositionMillis: Long = 0L,
) {
    val deltaMillis: Long get() = targetPositionMillis - anchorPositionMillis
}

/** Pure timing, speed-curve, clamping, and formatting rules for TV remote seeking and scrubbing. */
internal object RemoteSeekMath {
    const val STEP_MILLIS = 5_000L
    const val COMMIT_DELAY_MILLIS = 500L
    const val HUD_LINGER_MILLIS = 1_200L
    const val SCRUB_TICK_MILLIS = 40L
    const val SCRUB_INITIAL_STEP_MILLIS = 1_500L

    private const val FULL_BAR_SWEEP_SECONDS = 12.0
    private const val MIN_SCRUB_RATE_MS_PER_SEC = 4_000.0
    private const val MAX_SCRUB_RATE_MS_PER_SEC = 45_000.0
    private const val UNKNOWN_DURATION_RATE_MS_PER_SEC = 10_000.0
    private const val HARD_MAX_SCRUB_RATE_MS_PER_SEC = 75_000.0

    fun clampPosition(positionMillis: Long, durationMillis: Long): Long {
        val nonNegative = positionMillis.coerceAtLeast(0L)
        return if (durationMillis > 0L) nonNegative.coerceAtMost(durationMillis) else nonNegative
    }

    /**
     * Proportional scrub speed (ms of media per second held) scaled cleanly to total duration
     * with a gentle ramp-in for accuracy and ramp-up for long holds.
     */
    fun computeScrubRatePerSecond(durationMillis: Long, heldElapsedMillis: Long): Double {
        val baseRate = if (durationMillis > 0L) {
            (durationMillis / FULL_BAR_SWEEP_SECONDS)
                .coerceIn(MIN_SCRUB_RATE_MS_PER_SEC, MAX_SCRUB_RATE_MS_PER_SEC)
        } else {
            UNKNOWN_DURATION_RATE_MS_PER_SEC
        }
        val elapsed = heldElapsedMillis.coerceAtLeast(0L)
        val multiplier = when {
            elapsed < 500L -> 0.70 + 0.30 * (elapsed / 500.0)
            elapsed <= 2_000L -> 1.0
            else -> 1.0 + ((elapsed - 2_000.0) / 2_500.0).coerceAtMost(0.8)
        }
        return (baseRate * multiplier).coerceAtMost(HARD_MAX_SCRUB_RATE_MS_PER_SEC)
    }

    fun advanceScrubPosition(
        currentMillis: Long,
        direction: Int,
        deltaWallMillis: Long,
        heldElapsedMillis: Long,
        durationMillis: Long,
    ): Long {
        val safeCurrent = clampPosition(currentMillis, durationMillis)
        if (direction == 0 || deltaWallMillis <= 0L) return safeCurrent
        val sign = if (direction > 0) 1L else -1L
        val ratePerSec = computeScrubRatePerSecond(durationMillis, heldElapsedMillis)
        val deltaAdvance = (ratePerSec * (deltaWallMillis / 1_000.0)).roundToLong().coerceAtLeast(1L)
        return clampPosition(safeCurrent + sign * deltaAdvance, durationMillis)
    }

    fun formatClock(millis: Long): String {
        val totalSeconds = millis.coerceAtLeast(0L) / 1_000L
        val hours = totalSeconds / 3_600L
        val minutes = (totalSeconds % 3_600L) / 60L
        val seconds = totalSeconds % 60L
        val mm = minutes.toString().padStart(2, '0')
        val ss = seconds.toString().padStart(2, '0')
        return if (hours > 0L) {
            "${hours.toString().padStart(2, '0')}:$mm:$ss"
        } else {
            "$mm:$ss"
        }
    }

    fun formatDelta(deltaMillis: Long): String {
        if (deltaMillis == 0L) return "0秒"
        val sign = if (deltaMillis > 0L) "+" else "-"
        val absSeconds = (abs(deltaMillis) / 1_000L).coerceAtLeast(1L)
        return if (absSeconds < 60L) {
            "$sign${absSeconds}秒"
        } else {
            "$sign${formatClock(absSeconds * 1_000L)}"
        }
    }
}
