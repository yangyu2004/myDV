package com.github.mytv.dv.feature.player

import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.github.mytv.dv.app.MyDvApplication
import com.github.mytv.dv.domain.danmaku.DanmakuPlaybackSession
import com.github.mytv.dv.domain.danmaku.DanmakuSettings
import com.github.mytv.dv.domain.playback.DecoderStrategy
import com.github.mytv.dv.domain.playback.StreamCodec
import com.github.mytv.dv.domain.playback.VideoQuality
import com.github.mytv.dv.feature.common.TvPaginationLoadingBar
import com.github.mytv.dv.playback.DecoderCapabilityChecker
import com.github.mytv.dv.playback.DeviceMemoryPolicy
import com.github.mytv.dv.playback.MediaCache
import com.github.mytv.dv.playback.MediaTypeResolver
import com.github.mytv.dv.playback.VideoPreloader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.IOException

internal val NoOpAdjacent: (Int) -> Unit = {}

internal data class PlaybackOverlayState(
    val isPaused: Boolean,
    val interactionTick: Int,
    val isDialogOrErrorOpen: Boolean,
)

private val RANGE_REJECTED_HTTP_CODES = setOf(400, 403, 405, 416, 501)

private const val PLAYER_MIN_BUFFER_MS = 8_000
private const val PLAYER_MAX_BUFFER_MS = 24_000
// 350 ms starts "instantly" but on low-end boxes / weak networks every swipe then
// rebuffer-stutters until the buffer catches up; ~700 ms still feels instant while
// giving the decoder upstream slack.
private const val PLAYER_BUFFER_FOR_PLAYBACK_MS = 700
private const val PLAYER_BUFFER_AFTER_REBUFFER_MS = 2_000

private class ExplicitCloseFlag {
    var value: Boolean = false
}

@UnstableApi
@Composable
internal fun MediaPlaybackScreen(
    mediaId: String,
    url: String?,
    title: String,
    cache: MediaCache,
    preloadUrls: List<String> = emptyList(),
    isLive: Boolean = false,
    playbackSpeed: Float = 1f,
    onClose: () -> Unit,
    onAdjacent: (Int) -> Unit = NoOpAdjacent,
    onSettings: (() -> Unit)? = null,
    onDetails: (() -> Unit)? = null,
    danmakuSession: DanmakuPlaybackSession? = null,
    danmakuSettings: DanmakuSettings = DanmakuSettings(),
    resumeCheckpoint: PlaybackCheckpoint? = null,
    onCheckpoint: (PlaybackCheckpoint) -> Unit = {},
    fallbackUrls: List<String> = emptyList(),
    onOpenNavigation: (() -> Unit)? = null,
    onRefreshUrl: (suspend () -> String?)? = null,
    preloadQuality: VideoQuality = VideoQuality.AUTO,
    isExternalOverlayOpen: Boolean = false,
    isWaitingForNextVideo: Boolean = false,
    onMenuKeyOverride: (() -> Unit)? = null,
    onDoubleConfirm: (() -> Unit)? = null,
    onLongConfirm: (() -> Unit)? = null,
    showControllerOnConfirm: Boolean = !isLive,
    decoderStrategy: DecoderStrategy = DecoderStrategy.SMART,
    candidateCodecs: Map<String, StreamCodec> = emptyMap(),
    emptyUrlMessage: String? = null,
    overlayContent: (@Composable BoxScope.(PlaybackOverlayState) -> Unit)? = null,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var useSoftwareFallback by remember(mediaId, decoderStrategy) { mutableStateOf(false) }
    var hasAttemptedSoftwareFallback by remember(mediaId, decoderStrategy) { mutableStateOf(false) }
    var pendingFallbackPositionMs by remember(mediaId) { mutableStateOf<Long?>(null) }
    var pendingFallbackShouldPlay by remember(mediaId) { mutableStateOf<Boolean?>(null) }
    val notifiedFallbackToasts = remember(mediaId, decoderStrategy) { mutableSetOf<String>() }

    val player = remember(cache, isLive, decoderStrategy, useSoftwareFallback) {
        val dataSource = if (isLive) cache.createStreamingDataSourceFactory() else cache.createDataSourceFactory()
        val (minBufferMs, maxBufferMs) = DeviceMemoryPolicy.resolveBufferDurationsMs(context)
        val targetBufferBytes = DeviceMemoryPolicy.resolveTargetBufferBytes(context)
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                minBufferMs,
                maxBufferMs,
                PLAYER_BUFFER_FOR_PLAYBACK_MS,
                PLAYER_BUFFER_AFTER_REBUFFER_MS,
            )
            // Cap buffered bytes so high-bitrate streams cannot balloon the heap
            // on 2 GB projectors; high-memory boxes keep the uncapped default.
            .setTargetBufferBytes(targetBufferBytes)
            .build()
        val codecSelector = DecoderCapabilityChecker.buildMediaCodecSelector(
            strategy = decoderStrategy,
            useSoftwareFallback = useSoftwareFallback,
        )
        val renderersFactory = DefaultRenderersFactory(context)
            .setMediaCodecSelector(codecSelector)
            .setEnableDecoderFallback(true)
        ExoPlayer.Builder(context, renderersFactory)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSource))
            .build()
    }
    // ON_STOP temporarily pauses the player; retain the user's intent separately.
    var resumeOnStart by remember(player) { mutableStateOf(false) }
    var isPlayerPlayWhenReady by remember(player) { mutableStateOf(true) }
    var playerPlaybackState by remember(player) { mutableIntStateOf(Player.STATE_IDLE) }
    var hasRenderedFirstFrame by remember(player, mediaId) { mutableStateOf(false) }
    var isAttemptPrepared by remember(player, mediaId) { mutableStateOf(false) }
    var interactionTick by remember { mutableIntStateOf(0) }

    val captureCheckpoint = {
        player.currentMediaItem?.let { media ->
            val positionMillis = if (isLive || player.playbackState == Player.STATE_ENDED) {
                0L
            } else {
                player.currentPosition.coerceAtLeast(0L)
            }
            val shouldPlay = when {
                player.playbackState == Player.STATE_ENDED -> true
                lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) -> player.playWhenReady
                else -> resumeOnStart
            }
            PlaybackCheckpoint(media.mediaId, positionMillis, shouldPlay)
        }
    }
    // Android saves instance state before composition disposal. Read the current
    // player here, rather than relying on the later navigation checkpoint callback.
    val savedCheckpoint = rememberSaveable(
        mediaId,
        isLive,
        saver = listSaver<PlaybackCheckpoint, Any>(
            save = { fallback ->
                val checkpoint = captureCheckpoint() ?: fallback
                listOf(checkpoint.mediaId, checkpoint.positionMillis, checkpoint.shouldPlay)
            },
            restore = { PlaybackCheckpoint(it[0] as String, it[1] as Long, it[2] as Boolean) },
        ),
    ) { resumeCheckpoint?.takeIf { it.mediaId == mediaId } ?: PlaybackCheckpoint(mediaId, 0L, true) }

    val applicationPreloader = (context.applicationContext as? MyDvApplication)?.videoPreloader
    val preloader = remember(cache, context) {
        applicationPreloader ?: VideoPreloader(context, cache)
    }
    val initialCandidates = remember(url, fallbackUrls) {
        buildList {
            if (url != null) add(url)
            for (fallback in fallbackUrls) {
                if (fallback.isNotBlank() && fallback !in this) {
                    add(fallback)
                }
            }
        }
    }
    var candidateUrls by remember(mediaId, url, fallbackUrls) { mutableStateOf(initialCandidates) }
    var candidateIndex by remember(mediaId, url, fallbackUrls) { mutableIntStateOf(0) }
    var hasAutoRefreshed by remember(mediaId) { mutableStateOf(false) }
    var refreshAttempt by remember(mediaId) { mutableIntStateOf(0) }
    var isManualRefresh by remember(mediaId) { mutableStateOf(false) }
    var pendingFailureError by remember(mediaId) { mutableStateOf<String?>(null) }

    val activeUrl = candidateUrls.getOrNull(candidateIndex)

    var error by remember(mediaId) { mutableStateOf<String?>(null) }
    var hasAttemptedLiveWindowRecovery by remember(player, activeUrl) { mutableStateOf(false) }
    var typeProbeAttempt by remember(activeUrl, mediaId) { mutableIntStateOf(0) }
    var hasTypeProbeFailed by remember(activeUrl, mediaId) { mutableStateOf(false) }
    var isMenuVisible by remember { mutableStateOf(false) }
    var playerView by remember { mutableStateOf<RemotePlayerView?>(null) }
    var hasDanmakuError by remember(mediaId) { mutableStateOf(false) }
    var danmakuRetryTrigger by remember(mediaId) { mutableIntStateOf(0) }

    val isExplicitlyClosing = remember(mediaId) { ExplicitCloseFlag() }
    val hasAdjacentHandler = onAdjacent !== NoOpAdjacent
    val advance by rememberUpdatedState(onAdjacent)
    val currentPreloads by rememberUpdatedState(preloadUrls)
    val currentPreloadQuality by rememberUpdatedState(preloadQuality)
    val currentFallbackUrls by rememberUpdatedState(fallbackUrls)
    val saveCheckpoint by rememberUpdatedState(onCheckpoint)
    val refreshUrlCallback by rememberUpdatedState(onRefreshUrl)
    val currentMenuKeyOverride by rememberUpdatedState(onMenuKeyOverride)
    val currentDoubleConfirm by rememberUpdatedState(onDoubleConfirm)
    val currentLongConfirm by rememberUpdatedState(onLongConfirm)

    fun playbackFailureMessage(): String = when {
        isLive && onSettings != null -> "直播连接中断或已停播，请重试或切换清晰度"
        isLive -> "直播连接中断或已停播，请重试或返回列表"
        onSettings != null -> "播放失败，请重试或切换清晰度"
        else -> "播放失败，请重试或返回列表"
    }

    fun handleFallbackFailure(
        reason: FallbackFailureReason,
        failureMessage: String,
        fromTypeProbe: Boolean,
    ) {
        val decision = FirstFrameFallbackController.decideFallback(
            candidateUrls = candidateUrls,
            candidateIndex = candidateIndex,
            candidateCodecs = candidateCodecs,
            strategy = decoderStrategy,
            useSoftwareFallback = useSoftwareFallback,
            hasAttemptedSoftwareFallback = hasAttemptedSoftwareFallback,
            reason = reason,
        )
        decision.toastMessage?.let { toastText ->
            if (notifiedFallbackToasts.add(toastText)) {
                Toast.makeText(context, toastText, Toast.LENGTH_LONG).show()
            }
        }
        when {
            decision.activateSoftwareFallback -> {
                error = null
                hasTypeProbeFailed = false
                pendingFallbackPositionMs = if (isLive) 0L else player.currentPosition.coerceAtLeast(0L)
                pendingFallbackShouldPlay = if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    player.playWhenReady
                } else {
                    resumeOnStart
                }
                hasAttemptedSoftwareFallback = true
                useSoftwareFallback = true
                val targetIndex = decision.nextCandidateIndex ?: 0
                if (targetIndex == candidateIndex) {
                    typeProbeAttempt++
                } else {
                    candidateIndex = targetIndex
                }
            }
            decision.nextCandidateIndex != null -> {
                error = null
                hasTypeProbeFailed = false
                candidateIndex = decision.nextCandidateIndex
            }
            refreshUrlCallback != null && !hasAutoRefreshed -> {
                hasAutoRefreshed = true
                isManualRefresh = false
                hasTypeProbeFailed = fromTypeProbe
                pendingFailureError = decision.terminalHint ?: failureMessage
                refreshAttempt++
            }
            else -> {
                hasTypeProbeFailed = fromTypeProbe
                error = decision.terminalHint ?: failureMessage
            }
        }
    }

    fun handleClose() {
        isExplicitlyClosing.value = true
        onClose()
    }

    val currentHandleFallbackFailure by rememberUpdatedState(::handleFallbackFailure)
    val currentPlaybackFailureMessage by rememberUpdatedState(::playbackFailureMessage)

    BackHandler { if (isMenuVisible) isMenuVisible = false else handleClose() }

    LaunchedEffect(refreshAttempt, mediaId) {
        if (refreshAttempt == 0) return@LaunchedEffect
        val callback = refreshUrlCallback
        val manual = isManualRefresh
        val failedUrl = activeUrl
        if (callback == null) {
            error = pendingFailureError ?: currentPlaybackFailureMessage()
            return@LaunchedEffect
        }
        val freshUrl = try {
            callback()
        } catch (exception: CancellationException) {
            throw exception
        } catch (_: Throwable) {
            null
        }
        withContext(Dispatchers.Main.immediate) {
            if (!freshUrl.isNullOrBlank() && (freshUrl.startsWith("https://") || freshUrl.startsWith("http://"))) {
                error = null
                pendingFailureError = null
                hasTypeProbeFailed = false
                candidateUrls = buildList {
                    add(freshUrl)
                    for (fallback in currentFallbackUrls) {
                        if (fallback.isNotBlank() && fallback !in this) {
                            add(fallback)
                        }
                    }
                }
                candidateIndex = 0
                if (freshUrl == failedUrl) {
                    typeProbeAttempt++
                }
            } else if (manual && activeUrl != null) {
                error = null
                pendingFailureError = null
                if (hasTypeProbeFailed) {
                    typeProbeAttempt++
                } else {
                    if (isLive && player.isCommandAvailable(Player.COMMAND_SEEK_TO_DEFAULT_POSITION)) {
                        player.seekToDefaultPosition()
                    }
                    player.prepare()
                    player.play()
                }
            } else {
                error = pendingFailureError ?: currentPlaybackFailureMessage()
            }
        }
    }

    LaunchedEffect(activeUrl, mediaId, player, typeProbeAttempt) {
        // Keep player access on its application looper even when the composition
        // coroutine uses a test/frame continuation interceptor rather than Main.
        withContext(Dispatchers.Main.immediate) {
            error = null
            hasTypeProbeFailed = false
            hasAttemptedLiveWindowRecovery = false
            hasRenderedFirstFrame = false
            isAttemptPrepared = false
            if (activeUrl == null || (!activeUrl.startsWith("https://") && !activeUrl.startsWith("http://"))) {
                if (activeUrl != null && candidateIndex + 1 < candidateUrls.size) {
                    candidateIndex++
                    return@withContext
                }
                player.stop()
                error = emptyUrlMessage ?: if (isLive) "直播已结束或暂无可用直播流" else "此内容暂无可播放地址"
            } else {
                val fallbackPosition = pendingFallbackPositionMs
                val fallbackPlay = pendingFallbackShouldPlay
                val isSameMedia = player.currentMediaItem?.mediaId == mediaId
                val resume = savedCheckpoint.takeIf { player.currentMediaItem == null && it.mediaId == mediaId }
                val position = when {
                    isLive -> 0L
                    fallbackPosition != null -> fallbackPosition
                    isSameMedia -> player.currentPosition.coerceAtLeast(0L)
                    else -> resume?.positionMillis ?: 0L
                }
                val shouldPlay = when {
                    fallbackPlay != null -> fallbackPlay
                    isSameMedia -> if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) player.playWhenReady else resumeOnStart
                    else -> resume?.shouldPlay ?: true
                }
                pendingFallbackPositionMs = null
                pendingFallbackShouldPlay = null
                if (!isSameMedia) player.stop()
                val uri = activeUrl.toUri()
                val resolution = try {
                    MediaTypeResolver.inferFromUri(uri) ?: runInterruptible(Dispatchers.IO) {
                        MediaTypeResolver(cache).resolve(uri, allowCached = !isLive)
                    }
                } catch (probeError: IOException) {
                    // HTTP reads may report interruption as IOException. A superseded
                    // request must not stop the player already prepared by the new effect.
                    currentCoroutineContext().ensureActive()
                    val statusCode = (probeError as? HttpDataSource.InvalidResponseCodeException)?.responseCode
                    if (statusCode in RANGE_REJECTED_HTTP_CODES) {
                        MediaTypeResolver.Resolution(isHls = false)
                    } else {
                        player.stop()
                        currentHandleFallbackFailure(FallbackFailureReason.OTHER, "无法读取播放地址，请重试", true)
                        return@withContext
                    }
                }
                currentCoroutineContext().ensureActive()
                resumeOnStart = shouldPlay
                val effectivePlayWhenReady = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && shouldPlay
                isPlayerPlayWhenReady = effectivePlayWhenReady
                player.setMediaItem(
                    MediaItem.Builder()
                        .setUri(activeUrl)
                        .setMediaId(mediaId)
                        .setMimeType(resolution.mimeType)
                        .build(),
                    position,
                )
                player.prepare()
                isAttemptPrepared = true
                player.playWhenReady = effectivePlayWhenReady
                playerPlaybackState = player.playbackState
            }
        }
    }

    LaunchedEffect(
        activeUrl,
        mediaId,
        player,
        typeProbeAttempt,
        isAttemptPrepared,
        hasRenderedFirstFrame,
        isPlayerPlayWhenReady,
        error,
        decoderStrategy,
        useSoftwareFallback,
    ) {
        if (
            activeUrl == null ||
            !isAttemptPrepared ||
            hasRenderedFirstFrame ||
            !isPlayerPlayWhenReady ||
            error != null ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        ) {
            return@LaunchedEffect
        }
        delay(FIRST_FRAME_TIMEOUT_MS)
        withContext(Dispatchers.Main.immediate) {
            if (
                hasRenderedFirstFrame ||
                error != null ||
                !isPlayerPlayWhenReady ||
                !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            ) {
                return@withContext
            }
            val isAudioOnlyReady = player.playbackState == Player.STATE_READY &&
                player.currentTracks.groups.isNotEmpty() &&
                player.currentTracks.groups.none { it.type == C.TRACK_TYPE_VIDEO }
            if (!isAudioOnlyReady) {
                currentHandleFallbackFailure(
                    FallbackFailureReason.FIRST_FRAME_TIMEOUT,
                    currentPlaybackFailureMessage(),
                    false,
                )
            }
        }
    }

    val shouldOwnFocus = !isMenuVisible && error == null && !isExternalOverlayOpen

    LaunchedEffect(playbackSpeed, player) { player.setPlaybackSpeed(playbackSpeed) }
    LaunchedEffect(shouldOwnFocus, playerView) {
        if (shouldOwnFocus) {
            // Wait for any dialog window to detach before returning native key focus.
            withFrameNanos { playerView?.ensurePlayerFocus() }
        }
    }
    LaunchedEffect(preloadUrls, preloadQuality, preloader) {
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            preloader.preload(preloadUrls, preloadQuality)
        }
    }
    DisposableEffect(preloader) {
        onDispose {
            if (preloader === applicationPreloader) {
                preloader.cancel()
            } else {
                preloader.close()
            }
        }
    }
    DisposableEffect(player, lifecycle, preloader) {
        isPlayerPlayWhenReady = player.playWhenReady
        playerPlaybackState = player.playbackState
        val listener = object : Player.Listener {
            override fun onPlayerError(exception: PlaybackException) {
                if (isLive && exception.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW &&
                    !hasAttemptedLiveWindowRecovery &&
                    player.isCommandAvailable(Player.COMMAND_SEEK_TO_DEFAULT_POSITION) &&
                    player.isCommandAvailable(Player.COMMAND_PREPARE)
                ) {
                    // The old position no longer exists on the server. Preserve pause intent,
                    // and allow only one automatic recovery for this source until a user retries.
                    hasAttemptedLiveWindowRecovery = true
                    player.seekToDefaultPosition()
                    player.prepare()
                } else {
                    val failureReason = if (FirstFrameFallbackController.isDecoderPlaybackException(exception)) {
                        FallbackFailureReason.DECODER_ERROR
                    } else {
                        FallbackFailureReason.OTHER
                    }
                    currentHandleFallbackFailure(failureReason, currentPlaybackFailureMessage(), false)
                }
            }

            override fun onRenderedFirstFrame() {
                hasRenderedFirstFrame = true
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                isPlayerPlayWhenReady = playWhenReady
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                playerPlaybackState = playbackState
                if (playbackState == Player.STATE_ENDED) advance(1)
            }
        }
        // Avoid cancelling/restarting preload on initial mount when lifecycle is already STARTED.
        var ignoreInitialStart = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                ignoreInitialStart = false
                resumeOnStart = player.playWhenReady
                player.pause()
                preloader.cancel()
            } else if (event == Lifecycle.Event.ON_START) {
                if (ignoreInitialStart) {
                    ignoreInitialStart = false
                } else {
                    if (resumeOnStart) player.play()
                    preloader.preload(currentPreloads, currentPreloadQuality)
                }
            }
        }
        player.addListener(listener)
        lifecycle.addObserver(observer)
        onDispose {
            if (!isExplicitlyClosing.value) {
                captureCheckpoint()?.let(saveCheckpoint)
            }
            lifecycle.removeObserver(observer)
            player.removeListener(listener)
            player.release()
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onPreviewKeyEvent { keyEvent ->
                val native = keyEvent.nativeKeyEvent
                val view = playerView
                if (
                    shouldOwnFocus &&
                    view != null &&
                    view.isAttachedToWindow &&
                    !view.hasFocus() &&
                    native.keyCode != KeyEvent.KEYCODE_BACK
                ) {
                    view.ensurePlayerFocus()
                    view.dispatchKeyEvent(native)
                } else {
                    false
                }
            },
    ) {
        AndroidView(
            factory = { ctx ->
                RemotePlayerView(ctx).apply {
                    this.player = player
                    isLiveStream = isLive
                    useController = !isLive
                    this.showControllerOnConfirm = showControllerOnConfirm && !isLive
                    allowLiveAdjacentSwitch = hasAdjacentHandler
                    shouldAutoFocus = shouldOwnFocus
                    onConfirmInteraction = { interactionTick++ }
                    this.onDoubleConfirm = currentDoubleConfirm
                    this.onLongConfirm = currentLongConfirm
                    onOpenMenu = {
                        val override = currentMenuKeyOverride
                        if (override != null) {
                            override()
                        } else {
                            isMenuVisible = !isMenuVisible
                        }
                    }
                    onAdjacentVideo = { advance(it) }
                    setShowFastForwardButton(!isLive)
                    setShowRewindButton(!isLive)
                    ensurePlayerFocus()
                }.also { playerView = it }
            },
            modifier = Modifier.fillMaxSize(),
            update = { view ->
                if (view.player !== player) view.player = player
                view.isLiveStream = isLive
                if (isLive && view.useController) {
                    view.hideController()
                    view.useController = false
                } else if (!isLive && !view.useController) {
                    view.useController = true
                }
                view.showControllerOnConfirm = showControllerOnConfirm && !isLive
                view.allowLiveAdjacentSwitch = hasAdjacentHandler
                view.shouldAutoFocus = shouldOwnFocus
                view.onDoubleConfirm = currentDoubleConfirm
                view.onLongConfirm = currentLongConfirm
                view.setShowFastForwardButton(!isLive)
                view.setShowRewindButton(!isLive)
                if (shouldOwnFocus && !view.hasFocus()) {
                    view.ensurePlayerFocus()
                }
            },
            onRelease = {
                it.shouldAutoFocus = false
                it.onOpenMenu = {}
                it.onAdjacentVideo = {}
                it.onConfirmInteraction = {}
                it.onDoubleConfirm = null
                it.onLongConfirm = null
                it.player = null
            },
        )
        if (!isLive && danmakuSession != null && danmakuSettings.isEnabled && danmakuSettings.opacity > 0f) {
            key(mediaId) {
                PlayerDanmakuOverlay(
                    player = player,
                    mediaId = mediaId,
                    session = danmakuSession,
                    settings = danmakuSettings,
                    playbackSpeed = playbackSpeed,
                    externalRetryTrigger = danmakuRetryTrigger,
                    onErrorChanged = { hasDanmakuError = it },
                )
            }
        }
        if (overlayContent != null) {
            val isDialogOrErrorOpen = error != null || isMenuVisible || isExternalOverlayOpen
            val isPaused = !isPlayerPlayWhenReady &&
                playerPlaybackState != Player.STATE_IDLE &&
                error == null
            overlayContent(
                PlaybackOverlayState(
                    isPaused = isPaused,
                    interactionTick = interactionTick,
                    isDialogOrErrorOpen = isDialogOrErrorOpen,
                ),
            )
        }
        if (isWaitingForNextVideo && error == null && !isMenuVisible) {
            TvPaginationLoadingBar(
                text = "正在加载下一条精彩视频…",
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 36.dp),
            )
        }
        if (error != null || isMenuVisible) {
            val canRetryError = error != null && (activeUrl != null || onRefreshUrl != null)
            PlaybackErrorAndMenuDialog(
                error = error,
                isMenuVisible = isMenuVisible,
                title = title,
                canRetryError = canRetryError,
                hasDanmakuError = hasDanmakuError,
                onRetry = {
                    val priorError = error
                    error = null
                    hasAttemptedLiveWindowRecovery = false
                    useSoftwareFallback = false
                    hasAttemptedSoftwareFallback = false
                    hasRenderedFirstFrame = false
                    isAttemptPrepared = false
                    pendingFallbackPositionMs = null
                    pendingFallbackShouldPlay = null
                    notifiedFallbackToasts.clear()
                    if (refreshUrlCallback != null) {
                        isManualRefresh = true
                        pendingFailureError = priorError
                        refreshAttempt++
                    } else if (candidateUrls.size > 1 && candidateIndex != 0) {
                        candidateIndex = 0
                    } else if (hasTypeProbeFailed) {
                        typeProbeAttempt++
                    } else {
                        if (isLive && player.isCommandAvailable(Player.COMMAND_SEEK_TO_DEFAULT_POSITION)) {
                            player.seekToDefaultPosition()
                        }
                        player.prepare()
                        player.play()
                    }
                },
                onResumePlay = { isMenuVisible = false },
                onClosePlayer = ::handleClose,
                onOpenNavigation = onOpenNavigation,
                onDetails = onDetails,
                onSettings = onSettings,
                onRetryDanmaku = { danmakuRetryTrigger++ },
            )
        }
    }
}
