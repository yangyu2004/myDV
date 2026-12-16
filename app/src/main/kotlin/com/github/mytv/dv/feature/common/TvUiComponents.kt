package com.github.mytv.dv.feature.common

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import com.github.mytv.dv.BuildConfig
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Precision
import coil.transform.CircleCropTransformation
import com.github.mytv.dv.domain.model.LiveRoom
import com.github.mytv.dv.domain.model.UserProfile
import com.github.mytv.dv.domain.model.VideoItem
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter

internal object TvCinemaTokens {
    val CoralRed = Color(0xFFFE2C55)
    val CoralRedBright = Color(0xFFFF476B)
    val IceCyan = Color(0xFF25F4EE)
    val AmberRank2 = Color(0xFFFF8A00)
    val GoldRank3 = Color(0xFFFFC83D)
    val DarkCard = Color(0xFF151922)
    val DarkElevated = Color(0xFF1D2230)
    val DarkFocused = Color(0xFF262E42)
    val DarkBorder = Color(0xFF2A3142)
}

internal fun formatCount(count: Long): String {
    if (count <= 0L) return "0"
    if (count < 10_000L) return count.toString()
    if (count < 100_000_000L) {
        val tenths = count / 1_000L
        val whole = tenths / 10L
        val decimal = tenths % 10L
        return if (decimal == 0L) "${whole}万" else "${whole}.${decimal}万"
    }
    val tenths = count / 10_000_000L
    val whole = tenths / 10L
    val decimal = tenths % 10L
    return if (decimal == 0L) "${whole}亿" else "${whole}.${decimal}亿"
}

internal fun formatDurationMillis(durationMillis: Long): String? {
    if (durationMillis <= 0L) return null
    val totalSeconds = (durationMillis / 1_000L).coerceAtLeast(1L)
    val hours = totalSeconds / 3_600L
    val minutes = (totalSeconds % 3_600L) / 60L
    val seconds = totalSeconds % 60L
    val mm = minutes.toString().padStart(2, '0')
    val ss = seconds.toString().padStart(2, '0')
    return if (hours > 0L) {
        "${hours.toString().padStart(2, '0')}:$mm:$ss"
    } else {
        "$mm:$ss"
    }
}

@Composable
internal fun TvBrandBadge(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .clearAndSetSemantics {}
            .clip(CircleShape)
            .background(
                Brush.horizontalGradient(
                    listOf(
                        TvCinemaTokens.CoralRed.copy(alpha = 0.2f),
                        TvCinemaTokens.IceCyan.copy(alpha = 0.16f),
                    ),
                ),
            )
            .border(1.dp, TvCinemaTokens.CoralRed.copy(alpha = 0.55f), CircleShape)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(TvCinemaTokens.CoralRed),
        )
        Text(
            text = BuildConfig.APP_LABEL,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.ExtraBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
internal fun TvActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isPrimary: Boolean = false,
    isDanger: Boolean = false,
    leadingGlyph: String? = null,
) {
    var isFocused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (isFocused && enabled) 1.04f else 1f,
        animationSpec = tween(durationMillis = 140),
        label = "tvActionButtonScale",
    )
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f

    val containerColor = when {
        !enabled -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        isPrimary && isFocused -> TvCinemaTokens.CoralRedBright
        isPrimary -> MaterialTheme.colorScheme.primary
        isDanger && isFocused -> Color(0xFFD92648)
        isDanger -> if (isDark) Color(0xFF2B141D) else Color(0xFFFFE5EA)
        isFocused -> if (isDark) TvCinemaTokens.DarkFocused else MaterialTheme.colorScheme.primaryContainer
        else -> if (isDark) TvCinemaTokens.DarkElevated else MaterialTheme.colorScheme.surfaceVariant
    }

    val contentColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
        isPrimary -> Color.White
        isDanger && isFocused -> Color.White
        isDanger -> MaterialTheme.colorScheme.error
        isFocused -> MaterialTheme.colorScheme.onSurface
        else -> MaterialTheme.colorScheme.onSurface
    }

    val borderStroke = when {
        !enabled -> BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
        isFocused && (isPrimary || isDanger) -> BorderStroke(2.5.dp, Color.White)
        isFocused -> BorderStroke(2.5.dp, MaterialTheme.colorScheme.primary)
        isPrimary -> null
        isDanger -> BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f))
        else -> BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    }

    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .onFocusChanged { isFocused = it.isFocused }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            },
        shape = CircleShape,
        color = containerColor,
        contentColor = contentColor,
        border = borderStroke,
        shadowElevation = if (isFocused && enabled) 8.dp else 0.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leadingGlyph != null) {
                Text(
                    text = leadingGlyph,
                    style = MaterialTheme.typography.labelLarge,
                    color = contentColor,
                    softWrap = false,
                    modifier = Modifier
                        .padding(end = 6.dp)
                        .clearAndSetSemantics {},
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                color = contentColor,
                softWrap = false,
            )
        }
    }
}

@Composable
internal fun TvFilterPill(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    var isFocused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (isFocused && enabled) 1.04f else 1f,
        animationSpec = tween(durationMillis = 140),
        label = "tvFilterPillScale",
    )
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f

    val containerColor = when {
        !enabled -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
        selected && isFocused -> TvCinemaTokens.CoralRedBright
        selected -> MaterialTheme.colorScheme.primary
        isFocused -> if (isDark) TvCinemaTokens.DarkFocused else MaterialTheme.colorScheme.primaryContainer
        else -> if (isDark) TvCinemaTokens.DarkElevated else MaterialTheme.colorScheme.surfaceVariant
    }

    val contentColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
        selected -> Color.White
        isFocused -> MaterialTheme.colorScheme.onSurface
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val borderStroke = when {
        !enabled -> BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
        isFocused && selected -> BorderStroke(2.5.dp, Color.White)
        isFocused -> BorderStroke(2.5.dp, MaterialTheme.colorScheme.primary)
        selected -> BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
        else -> BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    }

    Box(
        modifier = modifier
            .onFocusChanged { isFocused = it.isFocused }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .background(containerColor, CircleShape)
            .border(borderStroke, CircleShape)
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.Tab,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = contentColor,
            softWrap = false,
        )
    }
}

@Composable
internal fun FallbackAsyncImage(
    urls: List<String>,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    circleCrop: Boolean = false,
    targetSizePx: Pair<Int, Int>? = null,
    disableCrossfade: Boolean = false,
    onAllFailed: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val candidates = remember(urls) { urls.map { it.trim() }.filter { it.isNotEmpty() }.distinct() }
    if (candidates.isEmpty()) return
    var candidateIndex by remember(candidates) { mutableIntStateOf(0) }
    val activeUrl = candidates.getOrNull(candidateIndex) ?: return
    val request = remember(context, activeUrl, circleCrop, targetSizePx, disableCrossfade) {
        ImageRequest.Builder(context)
            .data(activeUrl)
            .apply {
                if (circleCrop) {
                    transformations(CircleCropTransformation())
                }
                if (targetSizePx != null) {
                    size(targetSizePx.first, targetSizePx.second)
                    precision(Precision.INEXACT)
                }
                if (disableCrossfade) {
                    crossfade(false)
                }
            }
            .build()
    }
    AsyncImage(
        model = request,
        contentDescription = null,
        contentScale = contentScale,
        modifier = modifier,
        onError = {
            if (candidateIndex + 1 < candidates.size) {
                candidateIndex += 1
            } else {
                onAllFailed?.invoke()
            }
        },
    )
}

@Composable
internal fun TvUserAvatar(
    avatarUrls: List<String>,
    nickname: String,
    size: Dp,
    modifier: Modifier = Modifier,
    isHighlighted: Boolean = false,
    disableCrossfade: Boolean = false,
) {
    val initial = nickname.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "D"
    val density = androidx.compose.ui.platform.LocalDensity.current
    val targetPx = remember(size, density) {
        with(density) { size.roundToPx().coerceIn(48, 256) }
    }
    val borderColor = if (isHighlighted) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.outline
    }
    Surface(
        modifier = modifier
            .size(size)
            .clearAndSetSemantics {},
        shape = CircleShape,
        color = Color.Transparent,
        border = BorderStroke(if (isHighlighted) 2.dp else 1.5.dp, borderColor),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.linearGradient(
                        listOf(
                            TvCinemaTokens.CoralRed.copy(alpha = 0.35f),
                            TvCinemaTokens.IceCyan.copy(alpha = 0.25f),
                        ),
                    ),
                    CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = initial,
                style = if (size >= 64.dp) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
            // Bound decode resolution to actual avatar pixel size and rely on GPU CircleShape clip
            // instead of software CircleCropTransformation (which forces full-res ARGB_8888 copies).
            FallbackAsyncImage(
                urls = avatarUrls,
                circleCrop = false,
                targetSizePx = targetPx to targetPx,
                disableCrossfade = disableCrossfade,
                modifier = Modifier
                    .fillMaxSize()
                    .clip(CircleShape),
            )
        }
    }
}

@Composable
internal fun VideoMediaCard(
    video: VideoItem,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var isFocused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (isFocused) 1.03f else 1f,
        animationSpec = tween(durationMillis = 150),
        label = "videoCardScale",
    )
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val cardShape = RoundedCornerShape(16.dp)
    val containerColor = when {
        isFocused -> if (isDark) TvCinemaTokens.DarkFocused else MaterialTheme.colorScheme.surfaceVariant
        else -> if (isDark) TvCinemaTokens.DarkCard else MaterialTheme.colorScheme.surface
    }
    val borderStroke = if (isFocused) {
        BorderStroke(2.5.dp, MaterialTheme.colorScheme.primary)
    } else {
        BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.65f))
    }

    val durationText = formatDurationMillis(video.video?.durationMillis ?: 0L)
    val authorName = video.author?.nickname?.trim().orEmpty()

    Surface(
        onClick = onClick,
        modifier = modifier
            .onFocusChanged { isFocused = it.isFocused }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            },
        shape = cardShape,
        color = containerColor,
        border = borderStroke,
        shadowElevation = if (isFocused) 12.dp else 2.dp,
    ) {
        Column(Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(
                        Brush.linearGradient(
                            listOf(Color(0xFF1D2334), Color(0xFF0F131D)),
                        ),
                    ),
            ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.08f))
                        .clearAndSetSemantics {},
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "▶",
                        style = MaterialTheme.typography.titleSmall,
                        color = Color.White.copy(alpha = 0.45f),
                    )
                }

                FallbackAsyncImage(
                    urls = video.video?.coverUrls.orEmpty(),
                    modifier = Modifier.fillMaxSize(),
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color(0xD907090E)),
                            ),
                        ),
                )

                Text(
                    text = "♥ ${formatCount(video.statistics.likeCount)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color(0xFFF3F5FA),
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                        .clearAndSetSemantics {},
                )

                if (durationText != null) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                            .clip(CircleShape)
                            .background(Color(0xBF0B0D12))
                            .border(0.5.dp, Color.White.copy(alpha = 0.2f), CircleShape)
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                            .clearAndSetSemantics {},
                    ) {
                        Text(
                            text = durationText,
                            style = MaterialTheme.typography.labelMedium,
                            color = Color(0xFFF3F5FA),
                        )
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = video.description.ifBlank { "视频" },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (authorName.isNotEmpty()) "@$authorName" else "精选视界",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isFocused) {
                        MaterialTheme.colorScheme.secondary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = if (authorName.isEmpty()) Modifier.clearAndSetSemantics {} else Modifier,
                )
            }
        }
    }
}

@Composable
internal fun LiveRoomCard(
    room: LiveRoom,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var isFocused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (isFocused) 1.03f else 1f,
        animationSpec = tween(durationMillis = 150),
        label = "liveCardScale",
    )
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val cardShape = RoundedCornerShape(16.dp)
    val containerColor = when {
        isFocused -> if (isDark) TvCinemaTokens.DarkFocused else MaterialTheme.colorScheme.surfaceVariant
        else -> if (isDark) TvCinemaTokens.DarkCard else MaterialTheme.colorScheme.surface
    }
    val borderStroke = if (isFocused) {
        BorderStroke(2.5.dp, MaterialTheme.colorScheme.primary)
    } else {
        BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.65f))
    }

    val ownerName = room.owner?.nickname?.trim().orEmpty()

    Surface(
        onClick = onClick,
        modifier = modifier
            .onFocusChanged { isFocused = it.isFocused }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            },
        shape = cardShape,
        color = containerColor,
        border = borderStroke,
        shadowElevation = if (isFocused) 12.dp else 2.dp,
    ) {
        Column(Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(
                        Brush.linearGradient(
                            listOf(Color(0xFF281524), Color(0xFF101522)),
                        ),
                    ),
            ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.08f))
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                        .clearAndSetSemantics {},
                ) {
                    Text(
                        text = "LIVE",
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White.copy(alpha = 0.45f),
                    )
                }

                FallbackAsyncImage(
                    urls = room.coverUrls,
                    modifier = Modifier.fillMaxSize(),
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color(0xD907090E)),
                            ),
                        ),
                )

                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp)
                        .clip(CircleShape)
                        .background(TvCinemaTokens.CoralRed)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(Color.White),
                    )
                    Text(
                        text = "直播中",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                }

                if (room.viewerCountText.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(10.dp)
                            .clip(CircleShape)
                            .background(Color(0xBF0B0D12))
                            .border(0.5.dp, Color.White.copy(alpha = 0.2f), CircleShape)
                            .padding(horizontal = 9.dp, vertical = 3.dp),
                    ) {
                        Text(
                            text = "${room.viewerCountText} 在线",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color(0xFFF3F5FA),
                        )
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = room.title.ifBlank { "直播间" },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (ownerName.isNotEmpty()) "@$ownerName" else "正在直播互动",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isFocused) {
                        MaterialTheme.colorScheme.secondary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = if (ownerName.isEmpty()) Modifier.clearAndSetSemantics {} else Modifier,
                )
            }
        }
    }
}

@Composable
internal fun FollowingUserCard(
    user: UserProfile,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var isFocused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (isFocused) 1.03f else 1f,
        animationSpec = tween(durationMillis = 150),
        label = "followingUserCardScale",
    )
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val cardShape = RoundedCornerShape(16.dp)
    val containerColor = when {
        isFocused -> if (isDark) TvCinemaTokens.DarkFocused else MaterialTheme.colorScheme.surfaceVariant
        else -> if (isDark) TvCinemaTokens.DarkCard else MaterialTheme.colorScheme.surface
    }
    val borderStroke = if (isFocused) {
        BorderStroke(2.5.dp, MaterialTheme.colorScheme.primary)
    } else {
        BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.7f))
    }

    val statsLine = remember(user.followerCount, user.receivedLikeCount, user.publishedVideoCount) {
        val parts = buildList {
            if (user.followerCount > 0L) add("粉丝 ${formatCount(user.followerCount)}")
            if (user.receivedLikeCount > 0L) add("获赞 ${formatCount(user.receivedLikeCount)}")
            if (user.publishedVideoCount > 0L) add("作品 ${formatCount(user.publishedVideoCount)}")
        }
        if (parts.isNotEmpty()) parts.joinToString(" · ") else "已关注创作者"
    }

    Surface(
        onClick = onClick,
        modifier = modifier
            .onFocusChanged { isFocused = it.isFocused }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            },
        shape = cardShape,
        color = containerColor,
        border = borderStroke,
        shadowElevation = if (isFocused) 10.dp else 2.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TvUserAvatar(
                avatarUrls = user.avatarUrls,
                nickname = user.nickname,
                size = 56.dp,
                isHighlighted = isFocused,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = user.nickname.ifBlank { "抖音用户" },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = statsLine,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isFocused) {
                        MaterialTheme.colorScheme.secondary
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clearAndSetSemantics {},
                )
                if (user.biography.isNotBlank()) {
                    Text(
                        text = user.biography,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    Text(
                        text = "进入主页浏览最新作品",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                }
            }
        }
    }
}

@Composable
internal fun TvStatusCard(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    action: (@Composable () -> Unit)? = null,
) {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = if (isDark) TvCinemaTokens.DarkCard else MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 28.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.clearAndSetSemantics {},
                )
            }
            if (action != null) {
                Spacer(Modifier.height(4.dp))
                action()
            }
        }
    }
}

@Composable
internal fun TvErrorBanner(message: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.85f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.6f)),
    ) {
        Text(
            text = message,
            color = MaterialTheme.colorScheme.onErrorContainer,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        )
    }
}

@Composable
internal fun TvModalDialog(
    title: String,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    maxWidth: Dp = 580.dp,
    confirmButton: (@Composable () -> Unit)? = null,
    dismissButton: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing),
            contentAlignment = Alignment.Center,
        ) {
            val dialogMaxHeight = this.maxHeight * 0.94f
            Surface(
                modifier = modifier
                    .fillMaxWidth(0.92f)
                    .widthIn(max = maxWidth)
                    .heightIn(max = dialogMaxHeight),
                shape = RoundedCornerShape(24.dp),
                color = if (isDark) Color(0xFF161B26) else MaterialTheme.colorScheme.surface,
                border = BorderStroke(
                    1.dp,
                    if (isDark) Color(0xFF2E364A) else MaterialTheme.colorScheme.outline,
                ),
                shadowElevation = 18.dp,
            ) {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = dialogMaxHeight),
                ) {
                    val isCompactHeight = maxHeight < 400.dp
                    val horizontalPadding = if (isCompactHeight) 16.dp else 24.dp
                    val verticalPadding = if (isCompactHeight) 8.dp else 20.dp
                    val sectionSpacing = if (isCompactHeight) 8.dp else 16.dp
                    Column(Modifier.fillMaxWidth().heightIn(max = maxHeight)) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(3.dp)
                                .background(
                                    Brush.horizontalGradient(
                                        listOf(TvCinemaTokens.CoralRed, TvCinemaTokens.IceCyan),
                                    ),
                                ),
                        )
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = horizontalPadding, vertical = verticalPadding),
                            verticalArrangement = Arrangement.spacedBy(sectionSpacing),
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(if (isCompactHeight) 2.dp else 4.dp)) {
                                Text(
                                    text = title,
                                    style = if (isCompactHeight) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                if (!subtitle.isNullOrBlank()) {
                                    Text(
                                        text = subtitle,
                                        style = if (isCompactHeight) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
                            Box(
                                modifier = Modifier
                                    .weight(1f, fill = false)
                                    .fillMaxWidth(),
                            ) {
                                content()
                            }
                            if (dismissButton != null || confirmButton != null) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    dismissButton?.invoke()
                                    confirmButton?.invoke()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class AutoPaginationWatermark(
    val pageEntryId: Long,
    val sourceKey: String,
    val itemCount: Int,
    val nextCursor: Long,
    val firstItemKey: String?,
)

@Composable
internal fun ObserveGridAutoPagination(
    gridState: LazyGridState,
    pageEntryId: Long,
    sourceKey: String,
    itemCount: Int,
    nextCursor: Long,
    hasMore: Boolean,
    isLoading: Boolean,
    hasError: Boolean,
    firstItemKey: String?,
    onLoadMore: () -> Unit,
) {
    val currentOnLoadMore by rememberUpdatedState(onLoadMore)
    var lastWatermark by remember(pageEntryId, sourceKey) { mutableStateOf<AutoPaginationWatermark?>(null) }
    var lastTriggeredCount by remember(pageEntryId, sourceKey) { mutableIntStateOf(-1) }
    var stagnantAutoLoads by remember(pageEntryId, sourceKey) { mutableIntStateOf(0) }

    LaunchedEffect(itemCount) {
        if (itemCount == 0) {
            lastWatermark = null
            lastTriggeredCount = -1
            stagnantAutoLoads = 0
        }
    }

    LaunchedEffect(
        gridState,
        pageEntryId,
        sourceKey,
        itemCount,
        nextCursor,
        hasMore,
        isLoading,
        hasError,
        firstItemKey,
    ) {
        if (pageEntryId <= 0L || !hasMore || isLoading || hasError || itemCount <= 0) return@LaunchedEffect
        val watermark = AutoPaginationWatermark(pageEntryId, sourceKey, itemCount, nextCursor, firstItemKey)
        if (lastWatermark == watermark) return@LaunchedEffect

        snapshotFlow {
            val visibleItems = gridState.layoutInfo.visibleItemsInfo
            if (visibleItems.isEmpty()) {
                false
            } else {
                val lastVisibleContentIndex = visibleItems
                    .asSequence()
                    .map { it.index }
                    .filter { it < itemCount }
                    .maxOrNull() ?: -1
                val nearBottom = lastVisibleContentIndex >= (itemCount - 6).coerceAtLeast(0)
                val viewportUnfilled = !gridState.canScrollForward && itemCount < 12
                nearBottom || viewportUnfilled
            }
        }
            .distinctUntilChanged()
            .filter { it }
            .collect {
                if (lastWatermark != watermark) {
                    if (lastTriggeredCount >= 0 && itemCount <= lastTriggeredCount) {
                        if (stagnantAutoLoads >= 2) return@collect
                        stagnantAutoLoads += 1
                    } else {
                        stagnantAutoLoads = 0
                    }
                    lastWatermark = watermark
                    lastTriggeredCount = itemCount
                    currentOnLoadMore()
                }
            }
    }
}

@Composable
internal fun TvPaginationLoadingBar(
    modifier: Modifier = Modifier,
    text: String = "正在加载更多精彩内容…",
) {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val transition = rememberInfiniteTransition(label = "paginationPulse")
    val pulseAlpha by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 0.95f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "paginationPulseAlpha",
    )
    Surface(
        modifier = modifier
            .padding(vertical = 4.dp)
            .clearAndSetSemantics {},
        shape = CircleShape,
        color = if (isDark) TvCinemaTokens.DarkCard.copy(alpha = pulseAlpha) else MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, TvCinemaTokens.CoralRed.copy(alpha = 0.35f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                color = MaterialTheme.colorScheme.primary,
                strokeWidth = 2.dp,
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                softWrap = false,
            )
        }
    }
}
