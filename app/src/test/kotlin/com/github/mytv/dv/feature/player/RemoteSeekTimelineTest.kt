package com.github.mytv.dv.feature.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteSeekTimelineTest {

    @Test
    fun `clampPosition bounds seek targets safely across known and unknown durations`() {
        assertEquals(0L, RemoteSeekMath.clampPosition(-5_000L, 60_000L))
        assertEquals(60_000L, RemoteSeekMath.clampPosition(85_000L, 60_000L))
        assertEquals(25_000L, RemoteSeekMath.clampPosition(25_000L, 60_000L))

        // Unknown duration (<= 0) prevents negatives without imposing a false upper bound.
        assertEquals(0L, RemoteSeekMath.clampPosition(-500L, 0L))
        assertEquals(42_000L, RemoteSeekMath.clampPosition(42_000L, -1L))
    }

    @Test
    fun `scrub speed scales proportionally with duration and ramps smoothly over hold duration`() {
        val shortStart = RemoteSeekMath.computeScrubRatePerSecond(durationMillis = 15_000L, heldElapsedMillis = 0L)
        val mediumStart = RemoteSeekMath.computeScrubRatePerSecond(durationMillis = 180_000L, heldElapsedMillis = 0L)
        val mediumSustained = RemoteSeekMath.computeScrubRatePerSecond(durationMillis = 180_000L, heldElapsedMillis = 1_000L)
        val longAccelerated = RemoteSeekMath.computeScrubRatePerSecond(durationMillis = 1_800_000L, heldElapsedMillis = 3_500L)

        assertTrue(mediumStart > shortStart)
        assertTrue(mediumSustained > mediumStart)
        assertTrue(longAccelerated > mediumSustained)
        assertTrue(longAccelerated <= 75_000.0)
    }

    @Test
    fun `advanceScrubPosition moves continuously forward and backward and clamps cleanly`() {
        val forwardStep = RemoteSeekMath.advanceScrubPosition(
            currentMillis = 20_000L,
            direction = 1,
            deltaWallMillis = 40L,
            heldElapsedMillis = 800L,
            durationMillis = 180_000L,
        )
        assertEquals(20_600L, forwardStep)

        val backwardClamped = RemoteSeekMath.advanceScrubPosition(
            currentMillis = 200L,
            direction = -1,
            deltaWallMillis = 200L,
            heldElapsedMillis = 1_000L,
            durationMillis = 180_000L,
        )
        assertEquals(0L, backwardClamped)

        val forwardClamped = RemoteSeekMath.advanceScrubPosition(
            currentMillis = 179_800L,
            direction = 1,
            deltaWallMillis = 500L,
            heldElapsedMillis = 1_000L,
            durationMillis = 180_000L,
        )
        assertEquals(180_000L, forwardClamped)
    }

    @Test
    fun `seek clocks and deltas format consistently from zero to multi-hour durations`() {
        assertEquals("00:00", RemoteSeekMath.formatClock(0L))
        assertEquals("00:00", RemoteSeekMath.formatClock(500L))
        assertEquals("02:35", RemoteSeekMath.formatClock(155_000L))
        assertEquals("01:02:05", RemoteSeekMath.formatClock(3_725_000L))

        assertEquals("0秒", RemoteSeekMath.formatDelta(0L))
        assertEquals("+5秒", RemoteSeekMath.formatDelta(5_000L))
        assertEquals("-15秒", RemoteSeekMath.formatDelta(-15_000L))
        assertEquals("+01:15", RemoteSeekMath.formatDelta(75_000L))
        assertEquals("-1秒", RemoteSeekMath.formatDelta(-400L))

        val preview = SeekPreviewState(
            isVisible = true,
            isScrubbing = false,
            isPendingCommit = true,
            anchorPositionMillis = 10_000L,
            targetPositionMillis = 25_000L,
            durationMillis = 120_000L,
        )
        assertEquals(15_000L, preview.deltaMillis)
    }
}
