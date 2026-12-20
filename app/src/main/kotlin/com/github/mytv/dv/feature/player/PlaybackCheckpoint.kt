package com.github.mytv.dv.feature.player

/** UI-owned resume state; contains no Player, Context, URL or account credentials. */
internal data class PlaybackCheckpoint(val mediaId: String, val positionMillis: Long, val shouldPlay: Boolean)

/** Rules controlling which playback positions should resume when switching back to a video. */
internal object VideoResumePolicy {
    const val MIN_RESUME_POSITION_MILLIS = 1_500L
    const val END_REPLAY_MARGIN_MILLIS = 2_000L
    const val MAX_RETAINED_ENTRIES = 100

    fun normalizeSavablePosition(
        positionMillis: Long,
        durationMillis: Long,
        hasEnded: Boolean = false,
    ): Long? {
        if (hasEnded || positionMillis < MIN_RESUME_POSITION_MILLIS) return null
        if (durationMillis > 0L && positionMillis >= durationMillis - END_REPLAY_MARGIN_MILLIS) return null
        return positionMillis
    }
}

/**
 * Bounded insertion-ordered memory of recent video playback positions for reversible vertical
 * switches within a browsing session. Reads never mutate structure so they are safe during Compose
 * composition.
 */
internal class VideoResumeMemory(
    private val maxEntries: Int = VideoResumePolicy.MAX_RETAINED_ENTRIES,
) {
    private val safeMaxEntries = maxEntries.coerceAtLeast(1)
    private val entries = LinkedHashMap<String, Long>()

    val size: Int
        get() = entries.size

    operator fun get(mediaId: String?): Long? {
        if (mediaId.isNullOrBlank()) return null
        return entries[mediaId]
    }

    fun record(
        mediaId: String,
        positionMillis: Long,
        durationMillis: Long,
        hasEnded: Boolean = false,
    ) {
        if (mediaId.isBlank()) return
        val normalized = VideoResumePolicy.normalizeSavablePosition(
            positionMillis = positionMillis,
            durationMillis = durationMillis,
            hasEnded = hasEnded,
        )
        if (normalized == null) {
            entries.remove(mediaId)
            return
        }
        entries.remove(mediaId)
        entries[mediaId] = normalized
        trimToMax()
    }

    fun clear(mediaId: String) {
        entries.remove(mediaId)
    }

    fun clearAll() {
        entries.clear()
    }

    fun toSavedList(): List<Any> = buildList(entries.size * 2) {
        for ((id, positionMillis) in entries) {
            add(id)
            add(positionMillis)
        }
    }

    private fun trimToMax() {
        while (entries.size > safeMaxEntries) {
            val iterator = entries.entries.iterator()
            if (!iterator.hasNext()) break
            iterator.next()
            iterator.remove()
        }
    }

    companion object {
        fun fromSavedList(
            values: List<Any>,
            maxEntries: Int = VideoResumePolicy.MAX_RETAINED_ENTRIES,
        ): VideoResumeMemory = VideoResumeMemory(maxEntries).apply {
            var index = 0
            while (index + 1 < values.size) {
                val id = values[index] as? String
                val positionMillis = values[index + 1] as? Long
                if (!id.isNullOrBlank() && positionMillis != null && positionMillis >= VideoResumePolicy.MIN_RESUME_POSITION_MILLIS) {
                    entries.remove(id)
                    entries[id] = positionMillis
                }
                index += 2
            }
            trimToMax()
        }
    }
}

internal fun resolveAdjacentBoundaryHint(
    selectedIndex: Int,
    itemCount: Int,
    offset: Int,
    hasMore: Boolean,
    isWaitingForNext: Boolean,
    noun: String = "条视频",
): String? {
    if (offset == 0 || itemCount <= 0 || selectedIndex !in 0 until itemCount) return null
    val targetIndex = selectedIndex + offset
    return when {
        targetIndex < 0 -> "已是第一$noun"
        targetIndex >= itemCount && !hasMore && !isWaitingForNext -> "已是最后一$noun"
        else -> null
    }
}
