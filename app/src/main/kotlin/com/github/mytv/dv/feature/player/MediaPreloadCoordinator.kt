package com.github.mytv.dv.feature.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.preload.DefaultPreloadManager
import androidx.media3.exoplayer.source.preload.PreloadException
import androidx.media3.exoplayer.source.preload.PreloadManagerListener
import androidx.media3.exoplayer.source.preload.TargetPreloadStatusControl
import com.github.mytv.dv.playback.DeviceMemoryPolicy
import com.github.mytv.dv.playback.MediaCache
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

internal data class PreloadSourceKey(
    val mediaId: String,
    val url: String,
)

internal data class PreloadWindowDiff(
    val keysToRemove: List<PreloadSourceKey>,
    val itemsToAdd: List<QueuedMediaItem>,
    val aheadOffsetByKey: Map<PreloadSourceKey, Int>,
)

/**
 * Pure planning helpers for sliding-window PreloadMediaSource coordination and
 * lock-free disk preload ordering.
 */
@UnstableApi
internal object MediaPreloadPlanner {

    fun extractUpcomingItems(
        adjacentQueue: List<QueuedMediaItem>,
        activeMediaId: String,
        excludedUrls: Set<String>,
        maxAheadItems: Int,
    ): List<QueuedMediaItem> {
        if (maxAheadItems <= 0 || adjacentQueue.isEmpty()) return emptyList()
        val activeIndex = adjacentQueue.indexOfFirst { it.mediaId == activeMediaId }
        if (activeIndex < 0) return emptyList()
        val result = ArrayList<QueuedMediaItem>(maxAheadItems)
        for (idx in (activeIndex + 1) until adjacentQueue.size) {
            val item = adjacentQueue[idx]
            if (item.mediaId == activeMediaId || item.url in excludedUrls) continue
            if (result.none { it.mediaId == item.mediaId && it.url == item.url }) {
                result += item
                if (result.size >= maxAheadItems) break
            }
        }
        return result
    }

    fun computeWindowDiff(
        existingKeys: Set<PreloadSourceKey>,
        upcomingItems: List<QueuedMediaItem>,
        failedKeys: Set<PreloadSourceKey>,
    ): PreloadWindowDiff {
        val eligible = upcomingItems.filter { item ->
            PreloadSourceKey(item.mediaId, item.url) !in failedKeys
        }
        val aheadOffsetByKey = LinkedHashMap<PreloadSourceKey, Int>(eligible.size)
        eligible.forEachIndexed { idx, item ->
            val key = PreloadSourceKey(item.mediaId, item.url)
            if (key !in aheadOffsetByKey) {
                aheadOffsetByKey[key] = idx + 1
            }
        }
        val keysToRemove = existingKeys.filter { it !in aheadOffsetByKey }
        val itemsToAdd = eligible.filter { item ->
            PreloadSourceKey(item.mediaId, item.url) !in existingKeys
        }
        return PreloadWindowDiff(
            keysToRemove = keysToRemove,
            itemsToAdd = itemsToAdd,
            aheadOffsetByKey = aheadOffsetByKey,
        )
    }

    /**
     * Checks whether existing registered ranks violate desired ahead ordering
     * (e.g., `[A, B] -> [B, A]` or a newly inserted +1 would get a higher rank than retained +2).
     */
    fun needsRankReindex(
        existingRankByKey: Map<PreloadSourceKey, Int>,
        aheadOffsetByKey: Map<PreloadSourceKey, Int>,
    ): Boolean {
        if (existingRankByKey.isEmpty() || aheadOffsetByKey.isEmpty()) return false
        val desiredOrder = aheadOffsetByKey.entries.sortedBy { it.value }.map { it.key }
        val retainedRanks = desiredOrder.mapNotNull { existingRankByKey[it] }
        if (retainedRanks.zipWithNext().any { (a, b) -> a > b }) return true
        // If an earlier offset is newly inserted while a later offset is retained, the new entry
        // would receive a larger rank and lose priority in RankingDataComparator.
        var sawMissing = false
        for (key in desiredOrder) {
            if (key !in existingRankByKey) {
                sawMissing = true
            } else if (sawMissing) {
                return true
            }
        }
        return false
    }

    /**
     * Filters out upcoming items actively managed by [DefaultPreloadManager] so
     * [VideoPreloader] never contends on `SimpleCache`'s exclusive `[0, 5 MB)` write lock
     * while a paused `ProgressiveMediaPeriod` keeps its `CacheDataSource` open after
     * reaching `STAGE_LOADED_FOR_DURATION_MS` or `STAGE_TRACKS_SELECTED`.
     */
    fun orderDiskPreloadUrls(
        preloadUrls: List<String>,
        primaryPreloadUrl: String?,
    ): List<String> = orderDiskPreloadUrls(
        preloadUrls = preloadUrls,
        managedUrls = listOfNotNull(primaryPreloadUrl?.takeIf { it.isNotBlank() }),
    )

    fun orderDiskPreloadUrls(
        preloadUrls: List<String>,
        managedUrls: Collection<String>,
    ): List<String> {
        if (preloadUrls.isEmpty() || managedUrls.isEmpty()) return preloadUrls
        val managedNormalized = managedUrls
            .asSequence()
            .filter { it.isNotBlank() }
            .map { MediaCache.normalizeCacheKey(it) }
            .toHashSet()
        if (managedNormalized.isEmpty()) return preloadUrls
        return preloadUrls.filter { url ->
            MediaCache.normalizeCacheKey(url) !in managedNormalized
        }
    }

    @UnstableApi
    fun statusForAheadOffset(
        policy: DeviceMemoryPolicy.SourcePreloadPolicy,
        aheadOffset: Int,
    ): DefaultPreloadManager.Status? {
        if (aheadOffset <= 0 || aheadOffset > policy.maxAheadItems) return null
        return when (aheadOffset) {
            1 -> DefaultPreloadManager.Status(
                DefaultPreloadManager.Status.STAGE_LOADED_FOR_DURATION_MS,
                policy.primaryDurationMs,
            )
            else -> if (policy.secondaryDurationMs > 0L) {
                DefaultPreloadManager.Status(
                    DefaultPreloadManager.Status.STAGE_LOADED_FOR_DURATION_MS,
                    policy.secondaryDurationMs,
                )
            } else {
                DefaultPreloadManager.Status(DefaultPreloadManager.Status.STAGE_TRACKS_SELECTED)
            }
        }
    }
}

@UnstableApi
internal data class PlayerPreloadSession(
    val player: ExoPlayer,
    val coordinator: MediaPreloadCoordinator?,
)

/**
 * Coordinates Media3 [DefaultPreloadManager] for single-decoder instant VOD transitions.
 *
 * Preloads upcoming [MediaSource]s (disk/cache read + MP4 moov demux + track selection +
 * 1.5s-2.5s of demuxed audio/video samples in the shared Allocator) without instantiating
 * a second hardware video decoder or touching the hardware Overlay plane.
 */
@UnstableApi
internal class MediaPreloadCoordinator private constructor(
    private val policy: DeviceMemoryPolicy.SourcePreloadPolicy,
    private val preloadManager: DefaultPreloadManager,
    private val state: SharedControlState,
) {
    private data class RegisteredEntry(
        val key: PreloadSourceKey,
        val mediaItem: MediaItem,
        val rank: Int,
    )

    private class SharedControlState(
        val policy: DeviceMemoryPolicy.SourcePreloadPolicy,
    ) {
        val isPaused = AtomicBoolean(false)
        val rankToAheadOffset = ConcurrentHashMap<Int, Int>()
        val targetControl = TargetPreloadStatusControl<Int> { rank ->
            if (isPaused.get()) return@TargetPreloadStatusControl null
            val offset = rankToAheadOffset[rank] ?: return@TargetPreloadStatusControl null
            MediaPreloadPlanner.statusForAheadOffset(policy, offset)
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val entries = LinkedHashMap<PreloadSourceKey, RegisteredEntry>()
    private val mediaItemToKey = LinkedHashMap<MediaItem, PreloadSourceKey>()
    private val failedKeys = LinkedHashMap<PreloadSourceKey, Boolean>()
    private val nextRank = AtomicInteger(1)

    private var primaryKey: PreloadSourceKey? = null
    private var primarySettledSignal: CompletableDeferred<Unit> = CompletableDeferred(Unit)
    private var activeHandedOffItem: MediaItem? = null
    // True once ExoPlayer has consumed the handed-off PreloadMediaPeriod (or no handoff is active),
    // making preloadManager.invalidate() safe without risking PreloadMediaSource.clear() wiping an
    // unconsumed preloadingMediaPeriodAndKey before createPeriod() runs.
    private var activeHandOffConsumed: Boolean = true
    private var released: Boolean = false

    val maxAheadItems: Int get() = policy.maxAheadItems

    private val listener = object : PreloadManagerListener {
        override fun onCompleted(mediaItem: MediaItem) {
            if (released) return
            val key = mediaItemToKey[mediaItem] ?: return
            if (key == primaryKey) {
                markPrimarySettled()
            }
        }

        override fun onError(exception: PreloadException) {
            if (released) return
            val failedItem = exception.mediaItem
            val key = mediaItemToKey[failedItem] ?: return
            rememberFailure(key)
            val entry = entries.remove(key)
            if (entry != null) {
                state.rankToAheadOffset.remove(entry.rank)
                mediaItemToKey.remove(entry.mediaItem)
                if (activeHandedOffItem != entry.mediaItem) {
                    val itemToRemove = entry.mediaItem
                    // Defer removal out of PreloadManagerListener.onError to avoid re-entrantly
                    // mutating BasePreloadManager's priority queue while it dispatches errors.
                    mainHandler.post {
                        if (!released && activeHandedOffItem != itemToRemove) {
                            runCatching { preloadManager.remove(itemToRemove) }
                        }
                    }
                }
            }
            if (key == primaryKey) {
                primaryKey = null
                markPrimarySettled()
            }
        }
    }

    init {
        preloadManager.addListener(listener)
        preloadManager.setCurrentPlayingIndex(0)
        register(this)
    }

    fun isPrimaryPreloading(): Boolean =
        !released && !state.isPaused.get() && !primarySettledSignal.isCompleted

    suspend fun awaitPrimarySettled(timeoutMs: Long) {
        if (!isPrimaryPreloading() || timeoutMs <= 0L) return
        val signal = primarySettledSignal
        withTimeoutOrNull(timeoutMs) { signal.await() }
    }

    fun currentPrimaryUrl(): String? = primaryKey?.takeIf { it in entries }?.url

    fun currentManagedUrls(): Set<String> = entries.keys.mapTo(HashSet(entries.size)) { it.url }

    /**
     * Pauses speculative preloading of secondary items during a preloaded switch WITHOUT calling
     * `preloadManager.invalidate()`, so `PreloadMediaSource.clear()` cannot race ahead of
     * `ExoPlayer.createPeriod()` on the just-handed-off source while preventing
     * `onUsedByPlayer -> maybeAdvanceToNextSource` from starting +2 before the first frame renders.
     */
    fun suspendPendingForSwitch() {
        if (released) return
        state.isPaused.set(true)
        markPrimarySettled()
    }

    /**
     * Marks that ExoPlayer has rendered the first frame of the currently active item,
     * confirming any handed-off `PreloadMediaPeriod` has been consumed.
     */
    fun markActiveHandOffConsumed() {
        activeHandOffConsumed = true
    }

    /**
     * Synchronizes the upcoming preload window. Must be called on the application main thread
     * after the current video has rendered its first frame so foreground startup is never starved.
     */
    fun syncUpcoming(upcomingItems: List<QueuedMediaItem>) {
        if (released) return
        val wasPaused = state.isPaused.getAndSet(false)
        val capped = upcomingItems.take(policy.maxAheadItems)
        val diff = MediaPreloadPlanner.computeWindowDiff(
            existingKeys = entries.keys,
            upcomingItems = capped,
            failedKeys = failedKeys.keys,
        )

        var mutated = wasPaused

        for (key in diff.keysToRemove) {
            val entry = entries.remove(key) ?: continue
            state.rankToAheadOffset.remove(entry.rank)
            mediaItemToKey.remove(entry.mediaItem)
            if (activeHandedOffItem != entry.mediaItem) {
                runCatching { preloadManager.remove(entry.mediaItem) }
            }
            mutated = true
        }

        // Preserve strict rank ordering (+1 before +2) so DefaultPreloadManager's
        // RankingDataComparator always prioritizes the immediate next item first.
        val existingRanks = entries.mapValues { it.value.rank }
        if (MediaPreloadPlanner.needsRankReindex(existingRanks, diff.aheadOffsetByKey)) {
            val staleEntries = entries.values.toList()
            entries.clear()
            staleEntries.forEach { entry ->
                state.rankToAheadOffset.remove(entry.rank)
                mediaItemToKey.remove(entry.mediaItem)
                if (activeHandedOffItem != entry.mediaItem) {
                    runCatching { preloadManager.remove(entry.mediaItem) }
                }
            }
            mutated = true
        }

        val itemsToInsert = capped.filter { item ->
            val key = PreloadSourceKey(item.mediaId, item.url)
            key in diff.aheadOffsetByKey && key !in entries
        }
        val insertedKeys = HashSet<PreloadSourceKey>(itemsToInsert.size)

        for (item in itemsToInsert) {
            val key = PreloadSourceKey(item.mediaId, item.url)
            val offset = diff.aheadOffsetByKey[key] ?: continue
            val mediaItem = MediaItem.Builder()
                .setUri(item.url)
                .setMediaId(item.mediaId)
                .setMimeType(item.mimeType)
                .build()
            val rank = nextRank.getAndIncrement()
            val entry = RegisteredEntry(key = key, mediaItem = mediaItem, rank = rank)
            entries[key] = entry
            mediaItemToKey[mediaItem] = key
            state.rankToAheadOffset[rank] = offset
            preloadManager.add(mediaItem, rank)
            insertedKeys += key
            mutated = true
        }

        var primaryPromoted = false
        for ((key, offset) in diff.aheadOffsetByKey) {
            val entry = entries[key] ?: continue
            val previousOffset = state.rankToAheadOffset.put(entry.rank, offset)
            if (previousOffset != offset) {
                mutated = true
                if (offset == 1) primaryPromoted = true
            }
        }

        val newPrimaryKey = diff.aheadOffsetByKey.entries.firstOrNull { it.value == 1 }?.key
        val primaryNeedsAwait = newPrimaryKey != null &&
            (newPrimaryKey != primaryKey || newPrimaryKey in insertedKeys || primaryPromoted || wasPaused)
        primaryKey = newPrimaryKey
        if (newPrimaryKey == null) {
            markPrimarySettled()
        } else if (primaryNeedsAwait) {
            resetPrimaryPending()
        }

        if (mutated) {
            preloadManager.invalidate()
        }
    }

    /**
     * Hands off an already-preloaded [MediaSource] for `(mediaId, url)` to [ExoPlayer].
     * Each preloaded source is handed off at most once; callers MUST invoke
     * [releaseSupersededHandOff] immediately after passing the new source to [ExoPlayer].
     */
    fun consumePreloadedSource(mediaId: String, url: String): MediaSource? {
        if (released) return null
        val key = PreloadSourceKey(mediaId, url)
        if (key in failedKeys) return null
        val entry = entries.remove(key) ?: return null
        state.rankToAheadOffset.remove(entry.rank)
        mediaItemToKey.remove(entry.mediaItem)
        if (key == primaryKey) {
            primaryKey = null
            markPrimarySettled()
        }
        val source = runCatching { preloadManager.getMediaSource(entry.mediaItem) }.getOrNull()
        if (source == null) {
            runCatching { preloadManager.remove(entry.mediaItem) }
        }
        return source
    }

    /**
     * Tracks the newly active handed-off [MediaItem] (or `null` if playback used a fresh source)
     * and releases any previously handed-off [MediaItem] now that [ExoPlayer] has replaced it.
     */
    fun releaseSupersededHandOff(newHandedOffItem: MediaItem?) {
        val previous = activeHandedOffItem
        activeHandedOffItem = newHandedOffItem
        activeHandOffConsumed = (newHandedOffItem == null)
        if (!released && previous != null && previous != newHandedOffItem) {
            runCatching { preloadManager.remove(previous) }
        }
    }

    fun pause() {
        if (released) return
        if (state.isPaused.compareAndSet(false, true)) {
            markPrimarySettled()
            if (activeHandOffConsumed) {
                runCatching { preloadManager.invalidate() }
            }
        }
    }

    fun resume() {
        if (released || !activeHandOffConsumed) return
        if (state.isPaused.compareAndSet(true, false) && entries.isNotEmpty()) {
            val activePrimary = primaryKey
            if (activePrimary != null && activePrimary in entries) {
                resetPrimaryPending()
            }
            runCatching { preloadManager.invalidate() }
        }
    }

    fun clearPending(clearFailures: Boolean = false) {
        if (released) return
        val snapshot = entries.values.toList()
        entries.clear()
        snapshot.forEach { entry ->
            state.rankToAheadOffset.remove(entry.rank)
            mediaItemToKey.remove(entry.mediaItem)
            if (activeHandedOffItem != entry.mediaItem) {
                runCatching { preloadManager.remove(entry.mediaItem) }
            }
        }
        if (clearFailures) {
            failedKeys.clear()
        }
        primaryKey = null
        markPrimarySettled()
        // Flush BasePreloadManager.sourceHolderPriorityQueue strong references when safe.
        if (snapshot.isNotEmpty() && activeHandOffConsumed) {
            runCatching { preloadManager.invalidate() }
        }
    }

    fun clearPendingFromAnyThread(clearFailures: Boolean = false) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            clearPending(clearFailures = clearFailures)
        } else {
            mainHandler.post { clearPending(clearFailures = clearFailures) }
        }
    }

    /**
     * Releases the underlying [DefaultPreloadManager]. Always call AFTER [ExoPlayer.release].
     */
    fun release() {
        if (released) return
        released = true
        unregister(this)
        state.isPaused.set(true)
        state.rankToAheadOffset.clear()
        entries.clear()
        mediaItemToKey.clear()
        failedKeys.clear()
        activeHandedOffItem = null
        activeHandOffConsumed = true
        primaryKey = null
        markPrimarySettled()
        runCatching { preloadManager.removeListener(listener) }
        runCatching { preloadManager.release() }
    }

    private fun markPrimarySettled() {
        primarySettledSignal.complete(Unit)
    }

    private fun resetPrimaryPending() {
        primarySettledSignal.complete(Unit)
        primarySettledSignal = CompletableDeferred()
    }

    private fun rememberFailure(key: PreloadSourceKey) {
        if (key in failedKeys) return
        if (failedKeys.size >= MAX_TRACKED_FAILURES) {
            val eldest = failedKeys.entries.iterator().next().key
            failedKeys.remove(eldest)
        }
        failedKeys[key] = true
    }

    companion object {
        private const val MAX_TRACKED_FAILURES = 64

        private val activeInstances =
            Collections.newSetFromMap(WeakHashMap<MediaPreloadCoordinator, Boolean>())

        private fun register(instance: MediaPreloadCoordinator) {
            synchronized(activeInstances) { activeInstances.add(instance) }
        }

        private fun unregister(instance: MediaPreloadCoordinator) {
            synchronized(activeInstances) { activeInstances.remove(instance) }
        }

        /**
         * Drops all pending in-memory preloaded sources under memory pressure or sign-out
         * without disturbing currently playing foreground video.
         */
        fun clearAll(clearFailures: Boolean = false) {
            val targets = synchronized(activeInstances) { activeInstances.toList() }
            targets.forEach { runCatching { it.clearPendingFromAnyThread(clearFailures = clearFailures) } }
        }

        fun createSession(
            context: Context,
            memoryTier: DeviceMemoryPolicy.MemoryTier,
            mediaSourceFactory: MediaSource.Factory,
            renderersFactory: RenderersFactory,
            loadControl: LoadControl,
        ): PlayerPreloadSession {
            val policy = DeviceMemoryPolicy.resolveSourcePreloadPolicy(memoryTier)
            val state = SharedControlState(policy)
            val builder = DefaultPreloadManager.Builder(context, state.targetControl)
                .setMediaSourceFactory(mediaSourceFactory)
                .setRenderersFactory(renderersFactory)
                .setLoadControl(loadControl)
            val exoBuilder = ExoPlayer.Builder(context)
                .setDetachSurfaceTimeoutMs(PLAYER_DETACH_SURFACE_TIMEOUT_MS)
                .setReleaseTimeoutMs(PLAYER_RELEASE_TIMEOUT_MS)
            val player = builder.buildExoPlayer(exoBuilder)
            val preloadManager = builder.build()
            val coordinator = MediaPreloadCoordinator(
                policy = policy,
                preloadManager = preloadManager,
                state = state,
            )
            return PlayerPreloadSession(player = player, coordinator = coordinator)
        }
    }
}
