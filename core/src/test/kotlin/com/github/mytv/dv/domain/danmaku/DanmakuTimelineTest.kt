package com.github.mytv.dv.domain.danmaku

import kotlin.test.*

class DanmakuTimelineTest {
    @Test fun `same lane never overlaps and excess simultaneous comments are omitted`() {
        val timeline = DanmakuTimeline.create(listOf(
            DanmakuComment("a", "first", 0), DanmakuComment("b", "second", 0),
            DanmakuComment("c", "third", 0), DanmakuComment("d", "later", 8000),
        ), 100f, 60f, 30f, 8000L) { 20f }
        assertEquals(listOf("a", "b"), timeline.visibleAt(4000).map { it.comment.commentId })
        assertEquals(40f, timeline.visibleAt(4000).first().leftPixels)
        assertEquals(listOf("d"), timeline.visibleAt(8000).map { it.comment.commentId })
    }

    @Test fun `seek and pause use media position without accumulating wall clock drift`() {
        val timeline = DanmakuTimeline.create(listOf(DanmakuComment("a", "hello", 1000)), 100f, 30f, 30f, 8000L) { 20f }
        assertTrue(timeline.visibleAt(999).isEmpty())
        assertEquals(timeline.visibleAt(4000), timeline.visibleAt(4000))
        assertTrue(timeline.visibleAt(9000).isEmpty())
        assertEquals(100f, timeline.visibleAt(1000).single().leftPixels)
    }

    @Test fun `area and speed affect lane count and lifetime`() {
        val items = (0..3).map { DanmakuComment("$it", "text", 0) }
        val timeline = DanmakuTimeline.create(items, 100f, 30f, 30f, 4000L) { 30f }
        assertEquals(1, timeline.visibleAt(100).size)
        assertTrue(timeline.visibleAt(4000).isEmpty())
        assertTrue(DanmakuTimeline.create(items, 0f, 0f, 30f, 4000L) { 30f }.visibleAt(0).isEmpty())
    }
    @Test fun `dense timeline matches lane schedule through forward backward and edge positions`() {
        val comments = (0 until 4000).map { index ->
            DanmakuComment("comment-$index", "dense-$index", index * 30L)
        }.shuffled(kotlin.random.Random(42))
        val width: (String) -> Float = { it.length * 8f }
        val duration = 4000L
        val timeline = DanmakuTimeline.create(comments, 1920f, 360f, 30f, duration, width)
        val lanes = LongArray(12)
        val accepted = comments.sortedBy { it.offsetMillis }.mapNotNull { comment ->
            val lane = lanes.indices.filter { lanes[it] <= comment.offsetMillis }.maxByOrNull { lanes[it] } ?: return@mapNotNull null
            lanes[lane] = comment.offsetMillis + duration
            comment to lane
        }
        val positions = (0L..124000L step 137).toList() + (124000L downTo 0L step 211).toList() +
            listOf(-1L, Long.MIN_VALUE, Long.MAX_VALUE, 0, 3999, 4000, 4001)
        for (position in positions) {
            val expected = if (position < 0) emptyList() else accepted.filter { (comment, _) ->
                comment.offsetMillis <= position && position - comment.offsetMillis < duration
            }.map { (comment, lane) -> VisibleDanmaku(comment,
                1920f - (1920f + width(comment.text)) * ((position - comment.offsetMillis).toFloat() / duration), lane * 30f) }
            assertEquals(expected, timeline.visibleAt(position), "position=$position")
        }
    }

    @Test fun `negative and extreme clocks never wrap into a visible late comment`() {
        val latest = Long.MAX_VALUE - 8000
        val timeline = DanmakuTimeline.create(listOf(DanmakuComment("late", "late", latest)), 100f, 30f, 30f, 8000) { 20f }
        assertTrue(timeline.visibleAt(Long.MIN_VALUE).isEmpty())
        assertTrue(timeline.visibleAt(-8002).isEmpty())
        assertEquals("late", timeline.visibleAt(latest).single().comment.commentId)
        assertEquals(1, timeline.visibleAt(Long.MAX_VALUE - 1).size)
        assertTrue(timeline.visibleAt(Long.MAX_VALUE).isEmpty())
    }

    @Test fun `direct drawing preserves ordering duplicate suppression and invalid measurement behavior`() {
        val comments = listOf(DanmakuComment("same", "first", 0), DanmakuComment("same", "duplicate", 4000),
            DanmakuComment("invalid", "bad", 0), DanmakuComment("valid", "second", 0),
            DanmakuComment("overflow", "ignored", Long.MAX_VALUE), DanmakuComment("negative", "ignored", -1))
        val measured = mutableListOf<String>()
        val timeline = DanmakuTimeline.create(comments, 100f, 60f, 30f, 4000) {
            measured += it
            if (it == "bad") Float.NaN else 20f
        }
        val drawn = mutableListOf<VisibleDanmaku>()
        timeline.forEachVisibleAt(2000) { comment, left, top -> drawn += VisibleDanmaku(comment, left, top) }
        assertEquals(listOf("first", "bad", "second"), measured)
        assertEquals(listOf("same", "valid"), drawn.map { it.comment.commentId })
        assertEquals(listOf(0f, 30f), drawn.map { it.topPixels })
        assertEquals(timeline.visibleAt(2000), drawn)
        assertTrue(timeline.visibleAt(4000).isEmpty())
    }

    @Test fun `benchmark records bounded production and stress timeline queries`() {
        val reports = mutableListOf<String>()
        for (count in listOf(4000, 100000)) {
            val comments = (0 until count).map { DanmakuComment("$it", "benchmark-$it", it * 30L) }
            val started = System.nanoTime()
            val timeline = DanmakuTimeline.create(comments, 1920f, 360f, 30f, 4000) { 96f }
            val buildNanos = System.nanoTime() - started
            repeat(2000) { timeline.visibleAt(it * 137L % (count * 30L)) }
            var checksum = 0L
            val queryStarted = System.nanoTime()
            repeat(20000) { index -> checksum += timeline.visibleAt(index * 137L % (count * 30L)).size }
            reports += "input=$count buildNs=$buildNanos queries=20000 queryNs=${System.nanoTime() - queryStarted} checksum=$checksum"
            assertTrue(checksum > 0)
        }
        println(reports.joinToString("\n"))
    }

    @Test fun `in flight comments keep stable vertical lanes when earlier minute window is evicted`() {
        val window0 = listOf(
            DanmakuComment("w0-1", "early-1", 10_000),
            DanmakuComment("w0-2", "early-2", 11_000),
            DanmakuComment("w0-3", "early-3", 20_000),
        )
        val window1 = listOf(
            DanmakuComment("w1-in-flight", "crossing-boundary", 118_000),
        )
        val window2 = listOf(
            DanmakuComment("w2-next", "after-boundary", 121_000),
        )
        val firstTimeline = DanmakuTimeline.create(window0 + window1, 1920f, 120f, 30f, 8000L) { 100f }
        val topBeforeEviction = firstTimeline.visibleAt(120_500).single { it.comment.commentId == "w1-in-flight" }.topPixels
        assertEquals(30f, topBeforeEviction, "MRU packing places w1-in-flight in lane 1 before window0 eviction")

        // 1. Shared DanmakuComment instances (live session window transition via 6-arg create):
        val secondTimeline = DanmakuTimeline.create(window1 + window2, 1920f, 120f, 30f, 8000L) { 100f }
        val topAfterEviction = secondTimeline.visibleAt(120_500).single { it.comment.commentId == "w1-in-flight" }.topPixels
        assertEquals(topBeforeEviction, topAfterEviction)

        // 2. Fresh DanmakuComment instances via explicit previous timeline:
        val freshWindow1 = listOf(DanmakuComment("w1-in-flight", "crossing-boundary", 118_000))
        val explicitRetained = DanmakuTimeline.create(freshWindow1 + window2, 1920f, 120f, 30f, 8000L, { 100f }, firstTimeline)
        assertEquals(topBeforeEviction, explicitRetained.visibleAt(120_500).single { it.comment.commentId == "w1-in-flight" }.topPixels)
    }
}
