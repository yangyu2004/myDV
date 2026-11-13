package com.github.mytv.dv.domain.danmaku

data class VisibleDanmaku(val comment: DanmakuComment, val leftPixels: Float, val topPixels: Float)

/** A deterministic schedule driven by media time; seeking backwards needs no mutable reset. */
class DanmakuTimeline private constructor(
    private val entries: List<Entry>,
    private val viewportWidth: Float,
    private val durationMillis: Long,
    private val laneCount: Int,
    private val lanesById: Map<String, Int>,
) {
    private data class Entry(val comment: DanmakuComment, val lane: Int, val topPixels: Float, val textWidth: Float)

    fun laneAssignments(): Map<String, Int> = lanesById

    fun visibleAt(positionMillis: Long): List<VisibleDanmaku> = buildList {
        forEachVisibleAt(positionMillis) { comment, left, top -> add(VisibleDanmaku(comment, left, top)) }
    }

    /** The renderer can draw directly without creating a list and wrapper for every visible item. */
    fun forEachVisibleAt(positionMillis: Long, draw: (DanmakuComment, Float, Float) -> Unit) {
        if (positionMillis < 0 || entries.isEmpty()) return
        // All entries have the same lifetime and are sorted by start time. Entries at
        // position - duration are already expired; this subtraction cannot underflow here.
        var index = firstEntryAfter(positionMillis - durationMillis)
        while (index < entries.size) {
            val entry = entries[index]
            if (entry.comment.offsetMillis > positionMillis) break
            val elapsed = positionMillis - entry.comment.offsetMillis
            draw(entry.comment, viewportWidth - (viewportWidth + entry.textWidth) *
                (elapsed.toFloat() / durationMillis), entry.topPixels)
            index++
        }
    }

    private fun firstEntryAfter(offsetMillis: Long): Int {
        var lower = 0
        var upper = entries.size
        while (lower < upper) {
            val middle = lower + (upper - lower) / 2
            if (entries[middle].comment.offsetMillis <= offsetMillis) lower = middle + 1 else upper = middle
        }
        return lower
    }

    companion object {
        fun create(
            comments: List<DanmakuComment>,
            viewportWidth: Float,
            areaHeight: Float,
            lineHeight: Float,
            durationMillis: Long,
            measureText: (String) -> Float,
        ): DanmakuTimeline = create(
            comments = comments,
            viewportWidth = viewportWidth,
            areaHeight = areaHeight,
            lineHeight = lineHeight,
            durationMillis = durationMillis,
            measureText = measureText,
            retainedLanes = emptyMap(),
        )

        fun create(
            comments: List<DanmakuComment>,
            viewportWidth: Float,
            areaHeight: Float,
            lineHeight: Float,
            durationMillis: Long,
            measureText: (String) -> Float,
            previous: DanmakuTimeline?,
        ): DanmakuTimeline {
            val expectedLanes = if (lineHeight.isFinite() && lineHeight > 0 && areaHeight.isFinite() && areaHeight >= lineHeight) {
                (areaHeight / lineHeight).toInt().coerceAtMost(100)
            } else {
                0
            }
            val retained = if (previous != null && previous.laneCount == expectedLanes && previous.durationMillis == durationMillis) {
                previous.laneAssignments()
            } else {
                emptyMap()
            }
            return create(
                comments = comments,
                viewportWidth = viewportWidth,
                areaHeight = areaHeight,
                lineHeight = lineHeight,
                durationMillis = durationMillis,
                measureText = measureText,
                retainedLanes = retained,
            )
        }

        fun create(
            comments: List<DanmakuComment>,
            viewportWidth: Float,
            areaHeight: Float,
            lineHeight: Float,
            durationMillis: Long,
            measureText: (String) -> Float,
            retainedLanes: Map<String, Int>,
        ): DanmakuTimeline {
            require(lineHeight.isFinite() && lineHeight > 0 && durationMillis in 1..60_000)
            require(viewportWidth.isFinite() && areaHeight.isFinite())
            if (viewportWidth <= 0 || areaHeight < lineHeight) {
                return DanmakuTimeline(emptyList(), viewportWidth, durationMillis, 0, emptyMap())
            }
            val laneCount = (areaHeight / lineHeight).toInt().coerceAtMost(100)
            val availableAt = LongArray(laneCount)
            val seenIds = HashSet<String>()
            val entries = ArrayList<Entry>()
            val assignedLanes = LinkedHashMap<String, Int>()
            for (comment in comments.sortedBy { it.offsetMillis }) {
                if (!seenIds.add(comment.commentId)) continue
                if (comment.offsetMillis < 0 || comment.offsetMillis > Long.MAX_VALUE - durationMillis) continue
                val priorLane = retainedLanes[comment.commentId]
                    ?: comment.assignedLane.takeIf {
                        it >= 0 && comment.assignedLaneCount == laneCount && comment.assignedDurationMillis == durationMillis
                    }
                var lane = if (priorLane != null && priorLane in 0 until laneCount && availableAt[priorLane] <= comment.offsetMillis) {
                    priorLane
                } else {
                    -1
                }
                if (lane < 0) {
                    for (candidate in availableAt.indices) {
                        if (availableAt[candidate] <= comment.offsetMillis &&
                            (lane < 0 || availableAt[candidate] > availableAt[lane])
                        ) {
                            lane = candidate
                        }
                    }
                }
                if (lane < 0) continue
                val width = measureText(comment.text)
                if (!width.isFinite() || width < 0) continue
                availableAt[lane] = comment.offsetMillis + durationMillis
                comment.assignedLane = lane
                comment.assignedLaneCount = laneCount
                comment.assignedDurationMillis = durationMillis
                assignedLanes[comment.commentId] = lane
                entries += Entry(comment, lane, lane * lineHeight, width)
            }
            return DanmakuTimeline(entries, viewportWidth, durationMillis, laneCount, assignedLanes)
        }
    }
}
