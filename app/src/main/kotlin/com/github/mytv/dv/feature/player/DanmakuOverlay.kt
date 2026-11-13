package com.github.mytv.dv.feature.player

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.github.mytv.dv.domain.danmaku.DanmakuComment
import com.github.mytv.dv.domain.danmaku.DanmakuPlaybackSession
import com.github.mytv.dv.domain.danmaku.DanmakuSettings
import com.github.mytv.dv.domain.danmaku.DanmakuTimeline
import com.github.mytv.dv.network.ApiException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.math.roundToLong

private const val ASYNC_TIMELINE_THRESHOLD = 32
private const val EMPTY_COMMENTS_POLL_MILLIS = 250L

private data class TimelineSpec(
    val comments: List<DanmakuComment>,
    val viewport: IntSize,
    val fontPixels: Float,
    val lineHeight: Float,
    val topPadding: Float,
    val areaFraction: Float,
    val traversalDurationMillis: Long,
)

private class RetainedTimelineHolder {
    var value: DanmakuTimeline? = null
}

@Composable
internal fun PlayerDanmakuOverlay(
    player: Player,
    mediaId: String,
    session: DanmakuPlaybackSession,
    settings: DanmakuSettings,
    playbackSpeed: Float = 1f,
    externalRetryTrigger: Int = 0,
    onErrorChanged: (Boolean) -> Unit = {},
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val density = LocalDensity.current
    val reportError by rememberUpdatedState(onErrorChanged)
    var positionMillis by remember(mediaId) { mutableLongStateOf(0L) }
    var durationMillis by remember(mediaId) { mutableLongStateOf(0L) }
    var comments by remember(session) { mutableStateOf(emptyList<DanmakuComment>()) }
    var hasError by remember(session) { mutableStateOf(false) }
    var retry by remember(session) { mutableIntStateOf(0) }
    var refreshedRetry by remember(session) { mutableIntStateOf(0) }
    var handledExternalRetry by remember(session) { mutableIntStateOf(externalRetryTrigger) }

    LaunchedEffect(externalRetryTrigger, session) {
        if (externalRetryTrigger != handledExternalRetry) {
            handledExternalRetry = externalRetryTrigger
            retry++
        }
    }

    LaunchedEffect(hasError) {
        reportError(hasError)
    }

    DisposableEffect(Unit) {
        onDispose { reportError(false) }
    }

    val exoPlayer = player as? ExoPlayer
    var isPlayerPlaying by remember(mediaId, player) { mutableStateOf(false) }

    LaunchedEffect(player, mediaId, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (exoPlayer != null) {
                fun syncFromExoPlayer() {
                    if (exoPlayer.currentMediaItem?.mediaId == mediaId) {
                        positionMillis = exoPlayer.currentPosition.coerceAtLeast(0L)
                        durationMillis = exoPlayer.duration.coerceAtLeast(0L)
                        isPlayerPlaying = exoPlayer.isPlaying
                    } else {
                        isPlayerPlaying = false
                    }
                }
                val listener = object : Player.Listener {
                    override fun onEvents(player: Player, events: Player.Events) {
                        syncFromExoPlayer()
                    }
                }
                syncFromExoPlayer()
                exoPlayer.addListener(listener)
                try {
                    snapshotFlow { isPlayerPlaying to comments.isNotEmpty() }
                        .collectLatest { (playing, hasComments) ->
                            if (!playing) return@collectLatest
                            if (hasComments) {
                                while (isActive) {
                                    withFrameNanos {
                                        syncFromExoPlayer()
                                    }
                                }
                            } else {
                                while (isActive) {
                                    syncFromExoPlayer()
                                    delay(EMPTY_COMMENTS_POLL_MILLIS)
                                }
                            }
                        }
                } finally {
                    exoPlayer.removeListener(listener)
                }
            } else {
                while (isActive) {
                    withFrameNanos {
                        if (player.currentMediaItem?.mediaId == mediaId) {
                            positionMillis = player.currentPosition.coerceAtLeast(0L)
                            durationMillis = player.duration.coerceAtLeast(0L)
                        }
                    }
                }
            }
        }
    }

    val window by remember(mediaId) { derivedStateOf { DanmakuPlaybackSession.windowStart(positionMillis) } }
    // Quantize duration into minute buckets so minor HLS/MP4 duration jitter never cancels in-flight window fetches.
    val durationBucket by remember(mediaId) {
        derivedStateOf {
            if (durationMillis <= 0L) {
                0L
            } else {
                (durationMillis + DanmakuPlaybackSession.WINDOW_MILLIS - 1L) / DanmakuPlaybackSession.WINDOW_MILLIS
            }
        }
    }

    LaunchedEffect(session, window, durationBucket, retry, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            hasError = false
            try {
                if (retry != refreshedRetry) {
                    session.refreshAccessToken()
                    refreshedRetry = retry
                }
                comments = session.load(window, durationMillis)
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: ApiException) {
                // A definite failure consumes this retry intent; changing minute windows must
                // not silently repeat a failed detail refresh. Cancellation can resume it.
                refreshedRetry = retry
                hasError = true
            }
        }
    }

    // Scale media-time traversal duration by playbackSpeed so real wall-clock flight time remains readable.
    val effectiveTraversalMillis = remember(settings.traversalDurationMillis, playbackSpeed) {
        (settings.traversalDurationMillis * playbackSpeed.coerceIn(0.5f, 3f))
            .roundToLong()
            .coerceIn(1_000L, 60_000L)
    }

    val fontPixels = with(density) { (16 * settings.fontSize.scale).sp.toPx() }
    val lineHeight = with(density) { (30 * settings.fontSize.scale).dp.toPx() }
    val topPadding = with(density) { 8.dp.toPx() }
    var viewport by remember { mutableStateOf(IntSize.Zero) }

    val useAsyncTimeline = comments.size > ASYNC_TIMELINE_THRESHOLD
    val spec = remember(comments, viewport, fontPixels, lineHeight, topPadding, settings.areaFraction, effectiveTraversalMillis) {
        TimelineSpec(
            comments = comments,
            viewport = viewport,
            fontPixels = fontPixels,
            lineHeight = lineHeight,
            topPadding = topPadding,
            areaFraction = settings.areaFraction,
            traversalDurationMillis = effectiveTraversalMillis,
        )
    }
    val retainedHolder = remember(session) { RetainedTimelineHolder() }
    var asyncTimeline by remember(session) { mutableStateOf<Pair<TimelineSpec, DanmakuTimeline>?>(null) }

    LaunchedEffect(spec, useAsyncTimeline, settings.isEnabled, settings.opacity) {
        if (!useAsyncTimeline || !settings.isEnabled || settings.opacity <= 0f ||
            spec.viewport.width <= 0 || spec.viewport.height <= 0
        ) {
            return@LaunchedEffect
        }
        if (asyncTimeline?.first == spec) return@LaunchedEffect
        val previous = retainedHolder.value
        val built = withContext(Dispatchers.Default) {
            val measurePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = spec.fontPixels }
            val areaHeight = (spec.viewport.height * spec.areaFraction - spec.topPadding).coerceAtLeast(0f)
            DanmakuTimeline.create(
                comments = spec.comments,
                viewportWidth = spec.viewport.width.toFloat(),
                areaHeight = areaHeight,
                lineHeight = spec.lineHeight,
                durationMillis = spec.traversalDurationMillis,
                measureText = measurePaint::measureText,
                previous = previous,
            )
        }
        retainedHolder.value = built
        asyncTimeline = spec to built
    }

    val readyPrecomputed = if (useAsyncTimeline) {
        asyncTimeline?.takeIf { it.first == spec }?.second
    } else {
        null
    }

    DanmakuOverlay(
        comments = comments,
        positionMillis = { positionMillis },
        settings = settings,
        modifier = Modifier.fillMaxSize(),
        traversalDurationMillis = effectiveTraversalMillis,
        precomputedTimeline = readyPrecomputed,
        usePrecomputedTimeline = useAsyncTimeline,
        onViewportChanged = { viewport = it },
    )

    if (hasError) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomEnd) {
            TextButton(onClick = { retry++ }, modifier = Modifier.padding(16.dp)) {
                Text("弹幕加载失败，点击重试", color = Color.White)
            }
        }
    }
}

/** Non-focusable drawing layer. The supplied position is the media clock, including pause and seek. */
@Composable
internal fun DanmakuOverlay(
    comments: List<DanmakuComment>,
    positionMillis: () -> Long,
    settings: DanmakuSettings,
    modifier: Modifier = Modifier,
    traversalDurationMillis: Long = settings.traversalDurationMillis,
    precomputedTimeline: DanmakuTimeline? = null,
    usePrecomputedTimeline: Boolean = false,
    onViewportChanged: (IntSize) -> Unit = {},
) {
    if (!settings.isEnabled || settings.opacity <= 0f) return
    val density = LocalDensity.current
    val fontPixels = with(density) { (16 * settings.fontSize.scale).sp.toPx() }
    val lineHeight = with(density) { (30 * settings.fontSize.scale).dp.toPx() }
    val topPadding = with(density) { 8.dp.toPx() }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val paint = remember(fontPixels, settings.opacity) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = fontPixels
            color = android.graphics.Color.WHITE
            alpha = (settings.opacity * 255).toInt()
            setShadowLayer(2f, 1f, 1f, android.graphics.Color.BLACK)
        }
    }
    val timeline = if (usePrecomputedTimeline) {
        precomputedTimeline
    } else {
        remember(comments, viewport, lineHeight, topPadding, settings.areaFraction, traversalDurationMillis, paint) {
            DanmakuTimeline.create(
                comments = comments,
                viewportWidth = viewport.width.toFloat(),
                areaHeight = (viewport.height * settings.areaFraction - topPadding).coerceAtLeast(0f),
                lineHeight = lineHeight,
                durationMillis = traversalDurationMillis,
                measureText = paint::measureText,
            )
        }
    }
    val baselineOffset = remember(paint, topPadding) { topPadding - paint.fontMetrics.ascent }
    Canvas(
        modifier
            .clipToBounds()
            .onSizeChanged {
                viewport = it
                onViewportChanged(it)
            },
    ) {
        timeline?.forEachVisibleAt(positionMillis()) { comment, left, top ->
            drawContext.canvas.nativeCanvas.drawText(comment.text, left, baselineOffset + top, paint)
        }
    }
}
