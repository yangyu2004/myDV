package com.github.mytv.dv.feature.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.mytv.dv.domain.model.LiveRoom
import com.github.mytv.dv.domain.model.VideoItem
import com.github.mytv.dv.feature.common.TvCinemaTokens
import com.github.mytv.dv.feature.common.TvUserAvatar
import com.github.mytv.dv.feature.common.formatCount
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.DateTimeException
import java.time.Instant
import java.time.ZoneId
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.cos
import kotlin.math.sin

internal object DouyinWebColors {
    val TopicGold = Color(0xFFFACE15)
    val CollectGold = Color(0xFFFFB800)
    val LikeRed = Color(0xFFFE2C55)
    val TextPrimary = Color(0xFFFFFFFF)
    val TextSecondary = Color(0xCCFFFFFF)
}

private val DOUYIN_TOPIC_REGEX = Regex("#[^#\\s@]+#?")
private const val SHANGHAI_ZONE_ID = "Asia/Shanghai"
private val VIDEO_VIGNETTE_COLORS = listOf(
    Color.Transparent,
    Color(0x66000000),
    Color(0xCC06080D),
)
private val LIVE_VIGNETTE_COLORS = listOf(
    Color.Transparent,
    Color(0x9905070C),
    Color(0xE6080B12),
)

internal fun formatDouyinPublishDate(
    createdAtSeconds: Long,
    nowEpochMillis: Long = System.currentTimeMillis(),
): String? {
    if (createdAtSeconds <= 0L) return null
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        formatDouyinPublishDateJavaTime(createdAtSeconds, Instant.ofEpochMilli(nowEpochMillis))
    } else {
        formatDouyinPublishDateCalendar(createdAtSeconds, nowEpochMillis)
    }
}

@RequiresApi(Build.VERSION_CODES.O)
internal fun formatDouyinPublishDateJavaTime(
    createdAtSeconds: Long,
    nowInstant: Instant = Instant.now(),
): String? {
    if (createdAtSeconds <= 0L) return null
    return try {
        val shanghaiZone = ZoneId.of(SHANGHAI_ZONE_ID)
        val publishDate = Instant.ofEpochSecond(createdAtSeconds).atZone(shanghaiZone).toLocalDate()
        val currentYear = nowInstant.atZone(shanghaiZone).year
        if (publishDate.year == currentYear) {
            "${publishDate.monthValue}月${publishDate.dayOfMonth}日"
        } else {
            "${publishDate.year}年${publishDate.monthValue}月${publishDate.dayOfMonth}日"
        }
    } catch (_: DateTimeException) {
        null
    }
}

internal fun formatDouyinPublishDateCalendar(
    createdAtSeconds: Long,
    nowEpochMillis: Long = System.currentTimeMillis(),
): String? {
    if (createdAtSeconds <= 0L) return null
    if (createdAtSeconds > Long.MAX_VALUE / 1_000L) return null
    val publishMillis = createdAtSeconds * 1_000L
    val shanghaiZone = TimeZone.getTimeZone(SHANGHAI_ZONE_ID)
    val publishCalendar = Calendar.getInstance(shanghaiZone, Locale.CHINA).apply {
        timeInMillis = publishMillis
    }
    val nowCalendar = Calendar.getInstance(shanghaiZone, Locale.CHINA).apply {
        timeInMillis = nowEpochMillis
    }
    val publishYear = publishCalendar.get(Calendar.YEAR)
    val currentYear = nowCalendar.get(Calendar.YEAR)
    val month = publishCalendar.get(Calendar.MONTH) + 1
    val day = publishCalendar.get(Calendar.DAY_OF_MONTH)
    return if (publishYear == currentYear) {
        "${month}月${day}日"
    } else {
        "${publishYear}年${month}月${day}日"
    }
}

internal fun formatPlayerClockTime(nowEpochMillis: Long = System.currentTimeMillis()): String =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        formatPlayerClockTimeJavaTime(Instant.ofEpochMilli(nowEpochMillis))
    } else {
        formatPlayerClockTimeCalendar(nowEpochMillis)
    }

@RequiresApi(Build.VERSION_CODES.O)
internal fun formatPlayerClockTimeJavaTime(nowInstant: Instant = Instant.now()): String {
    val shanghaiTime = nowInstant.atZone(ZoneId.of(SHANGHAI_ZONE_ID))
    return String.format(Locale.US, "%02d:%02d", shanghaiTime.hour, shanghaiTime.minute)
}

internal fun formatPlayerClockTimeCalendar(nowEpochMillis: Long = System.currentTimeMillis()): String {
    val calendar = Calendar.getInstance(TimeZone.getTimeZone(SHANGHAI_ZONE_ID), Locale.CHINA).apply {
        timeInMillis = nowEpochMillis
    }
    return String.format(
        Locale.US,
        "%02d:%02d",
        calendar.get(Calendar.HOUR_OF_DAY),
        calendar.get(Calendar.MINUTE),
    )
}

@Composable
internal fun BoxScope.DouyinPlayerClockBadge(
    visible: Boolean,
    nowMillisProvider: () -> Long = System::currentTimeMillis,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latestNowMillisProvider by rememberUpdatedState(nowMillisProvider)
    var nowEpochMillis by remember { mutableLongStateOf(nowMillisProvider()) }

    DisposableEffect(context, visible) {
        if (!visible) return@DisposableEffect onDispose {}
        nowEpochMillis = latestNowMillisProvider()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                nowEpochMillis = latestNowMillisProvider()
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        val registered = runCatching {
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            true
        }.getOrDefault(false)
        onDispose {
            if (registered) {
                runCatching { context.unregisterReceiver(receiver) }
            }
        }
    }

    LaunchedEffect(visible, lifecycle) {
        if (!visible) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val current = latestNowMillisProvider()
                nowEpochMillis = current
                val delayMs = (60_000L - (current % 60_000L)).coerceIn(250L, 60_000L)
                delay(delayMs)
            }
        }
    }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(animationSpec = tween(durationMillis = 150)),
        exit = fadeOut(animationSpec = tween(durationMillis = 200)),
        modifier = Modifier
            .align(Alignment.TopEnd)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.End))
            .padding(top = 24.dp, end = 28.dp)
            .clearAndSetSemantics {},
    ) {
        val formattedTime = remember(nowEpochMillis) { formatPlayerClockTime(nowEpochMillis) }
        Surface(
            shape = CircleShape,
            color = Color(0x6B070A10),
            border = BorderStroke(0.8.dp, Color.White.copy(alpha = 0.16f)),
        ) {
            Text(
                text = formattedTime,
                color = Color(0xEBFFFFFF),
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
            )
        }
    }
}

internal fun buildDouyinDescriptionAnnotatedString(
    description: String,
    topicColor: Color = DouyinWebColors.TopicGold,
): AnnotatedString {
    if (description.isEmpty() || !description.contains('#')) {
        return AnnotatedString(description)
    }
    return buildAnnotatedString {
        append(description)
        for (match in DOUYIN_TOPIC_REGEX.findAll(description)) {
            addStyle(
                style = SpanStyle(
                    color = topicColor,
                    fontWeight = FontWeight.SemiBold,
                ),
                start = match.range.first,
                end = match.range.last + 1,
            )
        }
    }
}

/** Douyin Web style rounded-corner translucent play triangle shown at center while paused. */
@Composable
internal fun BoxScope.DouyinCenterPlayTriangle(
    visible: Boolean,
    size: Dp = 68.dp,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(animationSpec = tween(durationMillis = 150)),
        exit = fadeOut(animationSpec = tween(durationMillis = 200)),
        modifier = Modifier
            .align(Alignment.Center)
            .clearAndSetSemantics {},
    ) {
        Box(
            modifier = Modifier
                .size(size)
                .drawWithCache {
                    val w = this.size.width
                    val h = this.size.height
                    val cornerPx = w * 0.14f
                    val triangle = Path().apply {
                        moveTo(w * 0.22f, h * 0.12f)
                        lineTo(w * 0.88f, h * 0.50f)
                        lineTo(w * 0.22f, h * 0.88f)
                        close()
                    }
                    val cornerEffect = PathEffect.cornerPathEffect(cornerPx)
                    val outerStroke = Stroke(width = w * 0.08f, pathEffect = cornerEffect)
                    val innerStroke = Stroke(width = w * 0.10f, pathEffect = cornerEffect)
                    val shadowColor = Color.Black.copy(alpha = 0.28f)
                    val fillColor = Color.White.copy(alpha = 0.80f)
                    onDrawBehind {
                        drawPath(path = triangle, color = shadowColor, style = outerStroke)
                        drawPath(path = triangle, color = fillColor, style = Fill)
                        drawPath(path = triangle, color = fillColor, style = innerStroke)
                    }
                },
        )
    }
}

/** Coral-red scaling & fading heart burst triggered by double-pressing OK. */
@Composable
internal fun BoxScope.DouyinDoubleTapHeartBurst(burstTick: Int) {
    if (burstTick <= 0) return
    val scale = remember(burstTick) { Animatable(0.35f) }
    val alpha = remember(burstTick) { Animatable(0.96f) }

    LaunchedEffect(burstTick) {
        coroutineScope {
            launch {
                scale.animateTo(
                    targetValue = 1.28f,
                    animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
                )
                scale.animateTo(
                    targetValue = 1.12f,
                    animationSpec = tween(durationMillis = 140),
                )
                scale.animateTo(
                    targetValue = 1.45f,
                    animationSpec = tween(durationMillis = 320),
                )
            }
            launch {
                alpha.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = 180),
                )
                alpha.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(durationMillis = 520),
                )
            }
        }
    }

    if (alpha.value > 0.01f) {
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .graphicsLayer {
                    scaleX = scale.value
                    scaleY = scale.value
                    this.alpha = alpha.value
                }
                .clearAndSetSemantics {},
        ) {
            DouyinHeartIcon(
                color = DouyinWebColors.LikeRed,
                size = 96.dp,
            )
        }
    }
}

internal data class PlayerActionBanner(
    val text: String,
    val accentColor: Color,
    val glyph: String? = null,
)

@Composable
internal fun BoxScope.DouyinActionToastPill(banner: PlayerActionBanner?) {
    AnimatedVisibility(
        visible = banner != null,
        enter = fadeIn(animationSpec = tween(durationMillis = 140)),
        exit = fadeOut(animationSpec = tween(durationMillis = 240)),
        modifier = Modifier
            .align(Alignment.TopCenter)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .padding(top = 32.dp)
            .clearAndSetSemantics {},
    ) {
        val active = banner ?: return@AnimatedVisibility
        Surface(
            shape = CircleShape,
            color = Color(0xD912151E),
            border = BorderStroke(1.dp, active.accentColor.copy(alpha = 0.65f)),
            shadowElevation = 10.dp,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (active.glyph != null) {
                    Text(
                        text = active.glyph,
                        color = active.accentColor,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Text(
                    text = active.text,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                )
            }
        }
    }
}

private const val OVERLAY_PROGRESS_POLL_MILLIS = 250L

internal fun formatOverlayTimeBadge(positionMillis: Long, durationMillis: Long): String? {
    if (durationMillis <= 0L) return null
    val clampedPosition = positionMillis.coerceIn(0L, durationMillis)
    return "${RemoteSeekMath.formatClock(clampedPosition)} / ${RemoteSeekMath.formatClock(durationMillis)}"
}

/**
 * Lightweight edge-hugging progress bar and paused time badge. Only polls when visible and playing,
 * keeping steady-state playback at zero recomposition overhead.
 */
@Composable
internal fun BoxScope.DouyinImmersiveProgressBar(
    mediaId: String,
    visible: Boolean,
    isPaused: Boolean,
    readProgressSnapshot: () -> OverlayProgressSnapshot,
) {
    val latestReadSnapshot by rememberUpdatedState(readProgressSnapshot)
    var snapshot by remember(mediaId) { mutableStateOf(OverlayProgressSnapshot.EMPTY) }

    LaunchedEffect(mediaId, visible, isPaused) {
        if (!visible) return@LaunchedEffect
        snapshot = latestReadSnapshot()
        if (isPaused) return@LaunchedEffect
        while (true) {
            delay(OVERLAY_PROGRESS_POLL_MILLIS)
            snapshot = latestReadSnapshot()
        }
    }

    val duration = snapshot.durationMillis
    val hasDuration = duration > 0L
    AnimatedVisibility(
        visible = visible && hasDuration,
        enter = fadeIn(animationSpec = tween(durationMillis = 120)),
        exit = fadeOut(animationSpec = tween(durationMillis = 180)),
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .clearAndSetSemantics {},
    ) {
        val currentDuration = snapshot.durationMillis.coerceAtLeast(1L)
        val playedFraction = (snapshot.positionMillis.toFloat() / currentDuration.toFloat()).coerceIn(0f, 1f)
        val bufferedFraction = (snapshot.bufferedMillis.toFloat() / currentDuration.toFloat()).coerceIn(0f, 1f)
        val trackHeight = if (isPaused) 4.5.dp else 3.dp
        val timeBadge = if (isPaused) {
            formatOverlayTimeBadge(snapshot.positionMillis, snapshot.durationMillis)
        } else {
            null
        }

        Column(modifier = Modifier.fillMaxWidth()) {
            if (timeBadge != null) {
                Surface(
                    shape = CircleShape,
                    color = Color(0xB3070A10),
                    border = BorderStroke(0.8.dp, Color.White.copy(alpha = 0.16f)),
                    modifier = Modifier.padding(start = 28.dp, bottom = 10.dp),
                ) {
                    Text(
                        text = timeBadge,
                        color = Color(0xF2FFFFFF),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                }
            }
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(trackHeight),
            ) {
                drawRect(
                    color = Color.White.copy(alpha = 0.20f),
                    size = size,
                )
                if (bufferedFraction > 0f) {
                    drawRect(
                        color = Color.White.copy(alpha = 0.38f),
                        size = Size(size.width * bufferedFraction, size.height),
                    )
                }
                if (playedFraction > 0f) {
                    drawRect(
                        color = DouyinWebColors.LikeRed,
                        size = Size(size.width * playedFraction, size.height),
                    )
                }
            }
        }
    }
}

/** Non-focusable breathing pill shown only after playback stays in buffering past the debounce window. */
@Composable
internal fun BoxScope.DouyinBufferingPill(visible: Boolean) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(animationSpec = tween(durationMillis = 150)),
        exit = fadeOut(animationSpec = tween(durationMillis = 180)),
        modifier = Modifier
            .align(Alignment.Center)
            .clearAndSetSemantics {},
    ) {
        val transition = rememberInfiniteTransition(label = "bufferingDot")
        val dotAlpha by transition.animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 650),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "bufferingDotAlpha",
        )
        Surface(
            shape = CircleShape,
            color = Color(0xCC10141F),
            border = BorderStroke(0.9.dp, Color.White.copy(alpha = 0.16f)),
            shadowElevation = 6.dp,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .graphicsLayer { alpha = dotAlpha }
                        .clip(CircleShape)
                        .background(TvCinemaTokens.IceCyan),
                )
                Text(
                    text = "正在缓冲…",
                    color = Color(0xF2FFFFFF),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}

@Composable
internal fun BoxScope.DouyinVideoImmersiveOverlay(
    video: VideoItem?,
    visible: Boolean,
) {
    AnimatedVisibility(
        visible = visible && video != null,
        enter = fadeIn(animationSpec = tween(durationMillis = 120)),
        exit = fadeOut(animationSpec = tween(durationMillis = 180)),
        modifier = Modifier
            .fillMaxSize()
            .clearAndSetSemantics {},
    ) {
        val item = video ?: return@AnimatedVisibility
        val author = item.author
        val nickname = author?.nickname?.trim()?.ifBlank { "精选创作者" } ?: "精选创作者"
        val publishDate = remember(item.createdAtSeconds) {
            formatDouyinPublishDate(item.createdAtSeconds)
        }
        val highlightedDesc = remember(item.description) {
            buildDouyinDescriptionAnnotatedString(item.description.trim())
        }
        val vignetteBrush = remember { Brush.verticalGradient(colors = VIDEO_VIGNETTE_COLORS) }

        Box(modifier = Modifier.fillMaxSize()) {
            // Soft bottom-left + right-edge vignette so bright scenes stay legible without boxing the video.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(220.dp)
                    .align(Alignment.BottomCenter)
                    .background(vignetteBrush),
            )

            // Bottom-left Douyin Web author + date + #topic highlighted caption
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 28.dp, bottom = 48.dp, end = 112.dp)
                    .widthIn(max = 680.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "@$nickname",
                        color = DouyinWebColors.TextPrimary,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (publishDate != null) {
                        Text(
                            text = "· $publishDate",
                            color = DouyinWebColors.TextSecondary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Normal,
                            maxLines = 1,
                        )
                    }
                    if (author?.isFollowed == true) {
                        Surface(
                            shape = CircleShape,
                            color = Color.White.copy(alpha = 0.18f),
                            border = BorderStroke(0.8.dp, Color.White.copy(alpha = 0.35f)),
                        ) {
                            Text(
                                text = "已关注",
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                }

                if (highlightedDesc.isNotEmpty()) {
                    Text(
                        text = highlightedDesc,
                        color = Color(0xF2FFFFFF),
                        fontSize = 15.sp,
                        lineHeight = 22.sp,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Right-side Douyin Web vertical action rail
            Column(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 22.dp, bottom = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // Circular Author Avatar with + / ✓ badge
                Box(
                    modifier = Modifier.size(width = 48.dp, height = 56.dp),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    TvUserAvatar(
                        avatarUrls = author?.avatarUrls.orEmpty(),
                        nickname = nickname,
                        size = 46.dp,
                        disableCrossfade = true,
                        modifier = Modifier.border(1.5.dp, Color.White, CircleShape),
                    )
                    val isFollowed = author?.isFollowed == true
                    if (isFollowed) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .size(19.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF28C76F))
                                .border(1.2.dp, Color.White, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "✓",
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.ExtraBold,
                                lineHeight = 11.sp,
                            )
                        }
                    }
                }

                // Like icon + count
                DouyinRailMetricItem(
                    label = formatCount(item.statistics.likeCount),
                ) {
                    DouyinHeartIcon(
                        color = if (item.isLiked) DouyinWebColors.LikeRed else Color.White,
                        size = 30.dp,
                    )
                }

                // Comment icon + count
                DouyinRailMetricItem(
                    label = formatCount(item.statistics.commentCount),
                ) {
                    DouyinCommentIcon(
                        color = Color.White,
                        size = 28.dp,
                    )
                }

                // Collect star + count
                DouyinRailMetricItem(
                    label = formatCount(item.statistics.collectionCount),
                ) {
                    DouyinStarIcon(
                        color = if (item.isCollected) DouyinWebColors.CollectGold else Color.White,
                        size = 30.dp,
                    )
                }

                // Details menu hint
                DouyinRailMetricItem(
                    label = "详情",
                ) {
                    DouyinDetailMenuIcon(
                        color = Color.White,
                        size = 26.dp,
                    )
                }
            }
        }
    }
}

@Composable
private fun DouyinRailMetricItem(
    label: String,
    icon: @Composable () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        icon()
        Text(
            text = label,
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

/** Dedicated translucent dark bottom bar for live rooms (no VOD seek bar). */
@Composable
internal fun BoxScope.DouyinLiveBottomOverlay(
    room: LiveRoom,
    visible: Boolean,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(animationSpec = tween(durationMillis = 180)),
        exit = fadeOut(animationSpec = tween(durationMillis = 360)),
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .clearAndSetSemantics {},
    ) {
        val transition = rememberInfiniteTransition(label = "liveDotBreath")
        val dotAlpha by transition.animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 800),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "liveDotBreathAlpha",
        )
        val ownerName = room.owner?.nickname?.trim().orEmpty()
        val roomTitle = room.title.trim().ifBlank { "抖音直播间" }

        val liveVignetteBrush = remember { Brush.verticalGradient(colors = LIVE_VIGNETTE_COLORS) }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(liveVignetteBrush)
                .padding(horizontal = 28.dp, vertical = 22.dp),
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                color = Color(0xCC121622),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Coral-red breathing LIVE pill
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(TvCinemaTokens.CoralRed)
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .graphicsLayer { alpha = dotAlpha }
                                .clip(CircleShape)
                                .background(Color.White),
                        )
                        Text(
                            text = "直播中",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (ownerName.isNotEmpty()) {
                                Text(
                                    text = "@$ownerName",
                                    color = Color.White,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (room.viewerCountText.isNotBlank()) {
                                Text(
                                    text = "${room.viewerCountText} 在线",
                                    color = DouyinWebColors.TextSecondary,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                )
                            }
                        }
                        Text(
                            text = roomTitle,
                            color = Color(0xE6FFFFFF),
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Spacer(Modifier.size(8.dp))

                    Text(
                        text = "上下键切换直播间 · 菜单键播放设置",
                        color = DouyinWebColors.TextSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

@Composable
internal fun DouyinHeartIcon(
    color: Color,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(size)
            .drawWithCache {
                val w = this.size.width
                val h = this.size.height
                val path = Path().apply {
                    moveTo(w * 0.50f, h * 0.88f)
                    cubicTo(
                        w * 0.14f, h * 0.63f,
                        w * 0.04f, h * 0.35f,
                        w * 0.22f, h * 0.18f,
                    )
                    cubicTo(
                        w * 0.35f, h * 0.07f,
                        w * 0.46f, h * 0.15f,
                        w * 0.50f, h * 0.26f,
                    )
                    cubicTo(
                        w * 0.54f, h * 0.15f,
                        w * 0.65f, h * 0.07f,
                        w * 0.78f, h * 0.18f,
                    )
                    cubicTo(
                        w * 0.96f, h * 0.35f,
                        w * 0.86f, h * 0.63f,
                        w * 0.50f, h * 0.88f,
                    )
                    close()
                }
                onDrawBehind {
                    drawPath(path = path, color = color, style = Fill)
                }
            },
    )
}

@Composable
internal fun DouyinCommentIcon(
    color: Color,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(size)
            .drawWithCache {
                val w = this.size.width
                val h = this.size.height
                val topLeft = Offset(w * 0.10f, h * 0.14f)
                val rectSize = Size(w * 0.80f, h * 0.62f)
                val radius = CornerRadius(w * 0.28f, w * 0.28f)
                val tail = Path().apply {
                    moveTo(w * 0.28f, h * 0.70f)
                    lineTo(w * 0.20f, h * 0.90f)
                    lineTo(w * 0.46f, h * 0.74f)
                    close()
                }
                val dotRadius = w * 0.048f
                val dotColor = Color(0xFF1A1D26)
                val dot1 = Offset(w * 0.34f, h * 0.45f)
                val dot2 = Offset(w * 0.50f, h * 0.45f)
                val dot3 = Offset(w * 0.66f, h * 0.45f)
                onDrawBehind {
                    drawRoundRect(
                        color = color,
                        topLeft = topLeft,
                        size = rectSize,
                        cornerRadius = radius,
                    )
                    drawPath(tail, color = color, style = Fill)
                    drawCircle(dotColor, radius = dotRadius, center = dot1)
                    drawCircle(dotColor, radius = dotRadius, center = dot2)
                    drawCircle(dotColor, radius = dotRadius, center = dot3)
                }
            },
    )
}

@Composable
internal fun DouyinStarIcon(
    color: Color,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(size)
            .drawWithCache {
                val w = this.size.width
                val h = this.size.height
                val cx = w * 0.5f
                val cy = h * 0.52f
                val outerRadius = w * 0.44f
                val innerRadius = w * 0.21f
                val star = Path()
                for (i in 0 until 10) {
                    val angleDeg = -90.0 + i * 36.0
                    val rad = Math.toRadians(angleDeg)
                    val r = if (i % 2 == 0) outerRadius else innerRadius
                    val x = (cx + r * cos(rad)).toFloat()
                    val y = (cy + r * sin(rad)).toFloat()
                    if (i == 0) star.moveTo(x, y) else star.lineTo(x, y)
                }
                star.close()
                val strokeStyle = Stroke(
                    width = w * 0.06f,
                    pathEffect = PathEffect.cornerPathEffect(w * 0.06f),
                )
                onDrawBehind {
                    drawPath(path = star, color = color, style = Fill)
                    drawPath(path = star, color = color, style = strokeStyle)
                }
            },
    )
}

@Composable
internal fun DouyinDetailMenuIcon(
    color: Color,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(size)
            .drawWithCache {
                val w = this.size.width
                val h = this.size.height
                val stroke = h * 0.11f
                val x1 = w * 0.18f
                val x2 = w * 0.82f
                val y1 = h * 0.26f
                val y2 = h * 0.50f
                val y3 = h * 0.74f
                val s1 = Offset(x1, y1)
                val e1 = Offset(x2, y1)
                val s2 = Offset(x1, y2)
                val e2 = Offset(x2, y2)
                val s3 = Offset(x1, y3)
                val e3 = Offset(x2, y3)
                onDrawBehind {
                    drawLine(color = color, start = s1, end = e1, strokeWidth = stroke, cap = StrokeCap.Round)
                    drawLine(color = color, start = s2, end = e2, strokeWidth = stroke, cap = StrokeCap.Round)
                    drawLine(color = color, start = s3, end = e3, strokeWidth = stroke, cap = StrokeCap.Round)
                }
            },
    )
}
