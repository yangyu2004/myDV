package com.github.mytv.dv.feature.browser

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.VisibleForTesting
import androidx.core.content.edit
import com.github.mytv.dv.domain.playback.InMemoryRecommendationHistoryStore
import com.github.mytv.dv.domain.playback.RecommendationHistoryCodec
import com.github.mytv.dv.domain.playback.RecommendationHistorySnapshot
import com.github.mytv.dv.domain.playback.RecommendationHistoryStore
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

class PreferencesRecommendationHistoryStore internal constructor(
    private val preferencesProvider: () -> SharedPreferences,
    private val persistDelayMillis: Long = DEFAULT_PERSIST_DELAY_MILLIS,
    private val executor: ScheduledExecutorService = sharedWriterExecutor,
) : RecommendationHistoryStore {

    constructor(context: Context) : this(
        preferencesProvider = {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        },
    )

    private data class PendingWrite(
        val version: Long,
        val future: ScheduledFuture<*>,
    )

    private val lock = Any()
    private val prefs by lazy(preferencesProvider)
    // In-memory snapshot cache eliminates 1,000-ID JSON decode+encode+XML disk flush
    // on the Android Main thread during every single video swipe.
    private val memoryCache = HashMap<String, RecommendationHistorySnapshot>()
    // Monotonic per-account mutation version guards against post-clear resurrection,
    // out-of-order disk overwrites, and orphaned ScheduledFutures.
    private val accountVersions = HashMap<String, Long>()
    private val pendingWrites = HashMap<String, PendingWrite>()

    override fun read(accountId: String): RecommendationHistorySnapshot = synchronized(lock) {
        val safeAccount = sanitizeAccountKey(accountId) ?: return RecommendationHistorySnapshot()
        readLocked(safeAccount)
    }

    override fun recordWatched(accountId: String, videoId: String) {
        val immediateWrite: Triple<String, Long, RecommendationHistorySnapshot>?
        synchronized(lock) {
            val safeAccount = sanitizeAccountKey(accountId) ?: return
            val trimmedId = videoId.trim()
            if (!InMemoryRecommendationHistoryStore.SAFE_VIDEO_ID_REGEX.matches(trimmedId)) return
            val current = readLocked(safeAccount)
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
            val nextSnapshot = current.copy(watchedIds = updated, coldStartOffset = nextOffset)
            memoryCache[safeAccount] = nextSnapshot
            val version = bumpVersionLocked(safeAccount)
            immediateWrite = schedulePersistLocked(safeAccount, version, nextSnapshot)
        }
        if (immediateWrite != null) {
            writeSnapshotIfVersionMatches(immediateWrite.first, immediateWrite.second, immediateWrite.third)
        }
    }

    override fun updateColdStartOffset(accountId: String, offset: Long) {
        val immediateWrite: Triple<String, Long, RecommendationHistorySnapshot>?
        synchronized(lock) {
            val safeAccount = sanitizeAccountKey(accountId) ?: return
            val bounded = offset.coerceIn(0L, InMemoryRecommendationHistoryStore.MAX_COLD_START_OFFSET)
            val current = readLocked(safeAccount)
            if (current.coldStartOffset == bounded) return
            val nextSnapshot = current.copy(coldStartOffset = bounded)
            memoryCache[safeAccount] = nextSnapshot
            val version = bumpVersionLocked(safeAccount)
            immediateWrite = schedulePersistLocked(safeAccount, version, nextSnapshot)
        }
        if (immediateWrite != null) {
            writeSnapshotIfVersionMatches(immediateWrite.first, immediateWrite.second, immediateWrite.third)
        }
    }

    override fun clear(accountId: String) {
        synchronized(lock) {
            val safeAccount = sanitizeAccountKey(accountId) ?: return
            bumpVersionLocked(safeAccount)
            pendingWrites.remove(safeAccount)?.future?.cancel(false)
            memoryCache.remove(safeAccount)
            runCatching {
                prefs.edit { remove(prefKey(safeAccount)) }
            }
        }
    }

    /**
     * Immediately flushes any pending coalesced writes to SharedPreferences on the background
     * writer thread without blocking the caller (e.g., on `TRIM_MEMORY_UI_HIDDEN`).
     */
    fun flushPendingWritesAsync() {
        val hasPending = synchronized(lock) { pendingWrites.isNotEmpty() }
        if (!hasPending) return
        runCatching {
            executor.execute { flushPendingWrites() }
        }
    }

    /**
     * Immediately flushes any pending coalesced writes to SharedPreferences.
     * Useful on lifecycle stop/teardown or deterministic tests.
     */
    @VisibleForTesting
    internal fun flushPendingWrites() {
        val toPersist = synchronized(lock) {
            val entries = pendingWrites.entries.toList()
            entries.mapNotNull { (account, pending) ->
                pendingWrites.remove(account)
                pending.future.cancel(false)
                val currentVersion = accountVersions[account]
                if (currentVersion != pending.version) {
                    null
                } else {
                    memoryCache[account]?.let { snapshot -> Triple(account, pending.version, snapshot) }
                }
            }
        }
        for ((account, version, snapshot) in toPersist) {
            writeSnapshotIfVersionMatches(account, version, snapshot)
        }
    }

    private fun readLocked(safeAccount: String): RecommendationHistorySnapshot {
        memoryCache[safeAccount]?.let { return it }
        val loaded = runCatching {
            val raw = prefs.getString(prefKey(safeAccount), null) ?: return@runCatching RecommendationHistorySnapshot()
            decodeSnapshot(raw)
        }.getOrDefault(RecommendationHistorySnapshot())
        memoryCache[safeAccount] = loaded
        return loaded
    }

    private fun bumpVersionLocked(safeAccount: String): Long {
        val next = (accountVersions[safeAccount] ?: 0L) + 1L
        accountVersions[safeAccount] = next
        return next
    }

    private fun schedulePersistLocked(
        safeAccount: String,
        version: Long,
        snapshot: RecommendationHistorySnapshot,
    ): Triple<String, Long, RecommendationHistorySnapshot>? {
        pendingWrites.remove(safeAccount)?.future?.cancel(false)
        if (persistDelayMillis <= 0L) {
            return Triple(safeAccount, version, snapshot)
        }
        val future = executor.schedule(
            {
                val snapshotToWrite = synchronized(lock) {
                    if (accountVersions[safeAccount] != version) return@schedule
                    val currentPending = pendingWrites[safeAccount]
                    if (currentPending == null || currentPending.version != version) return@schedule
                    pendingWrites.remove(safeAccount)
                    memoryCache[safeAccount]
                } ?: return@schedule
                writeSnapshotIfVersionMatches(safeAccount, version, snapshotToWrite)
            },
            persistDelayMillis,
            TimeUnit.MILLISECONDS,
        )
        pendingWrites[safeAccount] = PendingWrite(version = version, future = future)
        return null
    }

    private fun writeSnapshotIfVersionMatches(
        safeAccount: String,
        expectedVersion: Long,
        snapshot: RecommendationHistorySnapshot,
    ) {
        // Encode off-lock so Main thread swipes never block on JSON serialization.
        val encoded = runCatching { encodeSnapshot(snapshot) }.getOrNull() ?: return
        synchronized(lock) {
            if (accountVersions[safeAccount] != expectedVersion) return
            if (safeAccount !in memoryCache) return
            runCatching {
                prefs.edit { putString(prefKey(safeAccount), encoded) }
            }
        }
    }

    internal companion object {
        private const val PREFS_NAME = "mydv_douyin_watched_recommendations"
        private const val DEFAULT_PERSIST_DELAY_MILLIS = 1_500L
        private val SAFE_ACCOUNT_REGEX = Regex("[A-Za-z0-9_-]{1,256}")

        private val sharedWriterExecutor: ScheduledExecutorService by lazy {
            Executors.newSingleThreadScheduledExecutor { runnable ->
                Thread(runnable, "mydv-rec-history-writer").apply { isDaemon = true }
            }
        }

        private fun prefKey(accountId: String): String = "watched_$accountId"

        private fun sanitizeAccountKey(accountId: String): String? =
            accountId.trim().takeIf { it.matches(SAFE_ACCOUNT_REGEX) }

        internal fun encodeSnapshot(snapshot: RecommendationHistorySnapshot): String =
            RecommendationHistoryCodec.encode(snapshot)

        internal fun decodeSnapshot(raw: String): RecommendationHistorySnapshot =
            RecommendationHistoryCodec.decode(raw)
    }
}
