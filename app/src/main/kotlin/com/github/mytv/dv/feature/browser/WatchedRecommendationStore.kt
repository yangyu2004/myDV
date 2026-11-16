package com.github.mytv.dv.feature.browser

import android.content.Context
import androidx.core.content.edit
import com.github.mytv.dv.domain.playback.InMemoryRecommendationHistoryStore
import com.github.mytv.dv.domain.playback.RecommendationHistoryCodec
import com.github.mytv.dv.domain.playback.RecommendationHistorySnapshot
import com.github.mytv.dv.domain.playback.RecommendationHistoryStore

class PreferencesRecommendationHistoryStore(context: Context) : RecommendationHistoryStore {
    private val appContext = context.applicationContext
    private val lock = Any()
    private val prefs by lazy {
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    override fun read(accountId: String): RecommendationHistorySnapshot = synchronized(lock) {
        val safeAccount = sanitizeAccountKey(accountId) ?: return RecommendationHistorySnapshot()
        runCatching {
            val raw = prefs.getString(prefKey(safeAccount), null) ?: return RecommendationHistorySnapshot()
            decodeSnapshot(raw)
        }.getOrDefault(RecommendationHistorySnapshot())
    }

    override fun recordWatched(accountId: String, videoId: String) {
        synchronized(lock) {
            val safeAccount = sanitizeAccountKey(accountId) ?: return
            val trimmedId = videoId.trim()
            if (!InMemoryRecommendationHistoryStore.SAFE_VIDEO_ID_REGEX.matches(trimmedId)) return
            val current = read(safeAccount)
            val wasEmpty = current.watchedIds.isEmpty()
            val updated = LinkedHashSet<String>(current.watchedIds.size + 1).apply {
                addAll(current.watchedIds)
                remove(trimmedId)
                add(trimmedId)
            }
            InMemoryRecommendationHistoryStore.trimOldest(updated)
            val nextOffset = if (wasEmpty && current.coldStartOffset == 0L) {
                InMemoryRecommendationHistoryStore.COLD_START_STEP
            } else {
                current.coldStartOffset
            }
            writeSnapshotLocked(safeAccount, current.copy(watchedIds = updated, coldStartOffset = nextOffset))
        }
    }

    override fun updateColdStartOffset(accountId: String, offset: Long) {
        synchronized(lock) {
            val safeAccount = sanitizeAccountKey(accountId) ?: return
            val bounded = offset.coerceIn(0L, InMemoryRecommendationHistoryStore.MAX_COLD_START_OFFSET)
            val current = read(safeAccount)
            if (current.coldStartOffset == bounded) return
            writeSnapshotLocked(safeAccount, current.copy(coldStartOffset = bounded))
        }
    }

    override fun clear(accountId: String) {
        synchronized(lock) {
            val safeAccount = sanitizeAccountKey(accountId) ?: return
            runCatching {
                prefs.edit { remove(prefKey(safeAccount)) }
            }
        }
    }

    private fun writeSnapshotLocked(safeAccount: String, snapshot: RecommendationHistorySnapshot) {
        runCatching {
            prefs.edit { putString(prefKey(safeAccount), encodeSnapshot(snapshot)) }
        }
    }

    internal companion object {
        private const val PREFS_NAME = "mydv_douyin_watched_recommendations"
        private val SAFE_ACCOUNT_REGEX = Regex("[A-Za-z0-9_-]{1,256}")

        private fun prefKey(accountId: String): String = "watched_$accountId"

        private fun sanitizeAccountKey(accountId: String): String? =
            accountId.trim().takeIf { it.matches(SAFE_ACCOUNT_REGEX) }

        internal fun encodeSnapshot(snapshot: RecommendationHistorySnapshot): String =
            RecommendationHistoryCodec.encode(snapshot)

        internal fun decodeSnapshot(raw: String): RecommendationHistorySnapshot =
            RecommendationHistoryCodec.decode(raw)
    }
}
