package com.github.mytv.dv.feature.player

import android.view.KeyEvent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.github.mytv.dv.domain.model.UserProfile
import com.github.mytv.dv.domain.model.VideoItem
import com.github.mytv.dv.feature.common.TvActionButton
import com.github.mytv.dv.feature.common.TvCinemaTokens
import com.github.mytv.dv.feature.common.TvErrorBanner
import com.github.mytv.dv.feature.common.TvModalDialog
import com.github.mytv.dv.feature.common.TvUserAvatar
import com.github.mytv.dv.feature.common.formatCount
import com.github.mytv.dv.feature.common.formatDurationMillis
import com.github.mytv.dv.feature.input.RemoteKeyBindings

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VideoDetailDialog(
    video: VideoItem?,
    isLoading: Boolean,
    error: String?,
    onRetry: () -> Unit,
    onAuthor: (UserProfile) -> Unit,
    onDismiss: () -> Unit,
    currentUserId: String? = null,
    onToggleLike: ((VideoItem) -> Unit)? = null,
    onToggleCollect: ((VideoItem) -> Unit)? = null,
    onToggleFollow: ((UserProfile) -> Unit)? = null,
    onOpenNavigation: (() -> Unit)? = null,
    onSettings: (() -> Unit)? = null,
    hasDanmakuError: Boolean = false,
    onRetryDanmaku: (() -> Unit)? = null,
) {
    val primaryFocus = remember { FocusRequester() }
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    var menuKeyPressed by remember { mutableStateOf(false) }

    val canShowDanmakuRetry = hasDanmakuError && onRetryDanmaku != null
    val videoAuthor = video?.author
    val hasVideoSpecificQuickActions = video != null && (
        onToggleLike != null ||
            onToggleCollect != null ||
            (videoAuthor != null && onToggleFollow != null && videoAuthor.userId.isNotBlank() && videoAuthor.userId != currentUserId) ||
            videoAuthor != null
        )
    val hasQuickActionBar = hasVideoSpecificQuickActions ||
        canShowDanmakuRetry ||
        onOpenNavigation != null ||
        onSettings != null

    LaunchedEffect(video?.videoId, video?.author?.userId, error, hasQuickActionBar, canShowDanmakuRetry) {
        withFrameNanos { runCatching { primaryFocus.requestFocus() } }
    }

    TvModalDialog(
        title = "视频详情",
        maxWidth = 680.dp,
        onDismissRequest = onDismiss,
        modifier = Modifier.onPreviewKeyEvent { keyEvent ->
            val native = keyEvent.nativeKeyEvent
            if (RemoteKeyBindings.isMenu(native.keyCode)) {
                when (native.action) {
                    KeyEvent.ACTION_DOWN -> {
                        if (native.repeatCount == 0) menuKeyPressed = true
                        true
                    }
                    KeyEvent.ACTION_UP -> {
                        val shouldDismiss = menuKeyPressed && !native.isCanceled
                        menuKeyPressed = false
                        if (shouldDismiss) onDismiss()
                        true
                    }
                    else -> false
                }
            } else {
                false
            }
        },
        confirmButton = {
            TvActionButton(
                text = "关闭",
                onClick = onDismiss,
                modifier = if (!hasQuickActionBar && error == null) {
                    Modifier.focusRequester(primaryFocus)
                } else {
                    Modifier
                },
            )
        },
        dismissButton = if (error != null) {
            {
                TvActionButton(
                    text = "重试",
                    isPrimary = true,
                    onClick = onRetry,
                    modifier = if (!hasQuickActionBar) {
                        Modifier.focusRequester(primaryFocus)
                    } else {
                        Modifier
                    },
                )
            }
        } else {
            null
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 420.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (isLoading && video == null) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(24.dp),
                        strokeWidth = 2.5.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = "正在加载视频详情…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                }
            }

            error?.let { TvErrorBanner(it) }

            if (hasQuickActionBar) {
                var assignedPrimaryFocus = false
                fun nextFocusModifier(): Modifier {
                    return if (!assignedPrimaryFocus) {
                        assignedPrimaryFocus = true
                        Modifier.focusRequester(primaryFocus)
                    } else {
                        Modifier
                    }
                }

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (video != null) {
                        if (onToggleLike != null) {
                            val likeCountText = formatCount(video.statistics.likeCount)
                            TvActionButton(
                                text = if (video.isLiked) "已点赞 ($likeCountText)" else "点赞 ($likeCountText)",
                                leadingGlyph = "♥",
                                isPrimary = video.isLiked,
                                onClick = { onToggleLike(video) },
                                modifier = nextFocusModifier(),
                            )
                        }
                        if (onToggleCollect != null) {
                            val collectCountText = formatCount(video.statistics.collectionCount)
                            TvActionButton(
                                text = if (video.isCollected) "已收藏 ($collectCountText)" else "收藏 ($collectCountText)",
                                leadingGlyph = "★",
                                isPrimary = video.isCollected,
                                onClick = { onToggleCollect(video) },
                                modifier = nextFocusModifier(),
                            )
                        }
                        val author = video.author
                        if (
                            author != null &&
                            onToggleFollow != null &&
                            author.userId.isNotBlank() &&
                            author.userId != currentUserId
                        ) {
                            TvActionButton(
                                text = if (author.isFollowed) "已关注" else "关注作者",
                                leadingGlyph = if (author.isFollowed) "✓" else "+",
                                isPrimary = !author.isFollowed,
                                onClick = { onToggleFollow(author) },
                                modifier = nextFocusModifier(),
                            )
                        }
                        if (author != null) {
                            TvActionButton(
                                text = "查看作者作品",
                                onClick = { onAuthor(author) },
                                modifier = nextFocusModifier(),
                            )
                        }
                    }
                    if (canShowDanmakuRetry) {
                        TvActionButton(
                            text = "重试弹幕",
                            isPrimary = true,
                            onClick = {
                                onRetryDanmaku?.invoke()
                                onDismiss()
                            },
                            modifier = nextFocusModifier(),
                        )
                    }
                    if (onOpenNavigation != null) {
                        TvActionButton(
                            text = "导航菜单",
                            leadingGlyph = "☰",
                            onClick = {
                                onDismiss()
                                onOpenNavigation()
                            },
                            modifier = nextFocusModifier(),
                        )
                    }
                    if (onSettings != null) {
                        TvActionButton(
                            text = "播放设置",
                            leadingGlyph = "⚙",
                            onClick = {
                                onDismiss()
                                onSettings()
                            },
                            modifier = nextFocusModifier(),
                        )
                    }
                }
            }

            video?.let { item ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = if (isDark) TvCinemaTokens.DarkElevated else MaterialTheme.colorScheme.surfaceVariant,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (item.description.isNotBlank()) {
                            val highlighted = remember(item.description) {
                                buildDouyinDescriptionAnnotatedString(item.description)
                            }
                            Text(
                                text = highlighted,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        } else {
                            Text(
                                text = "暂无视频文案描述",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.clearAndSetSemantics {},
                            )
                        }

                        val media = item.video
                        val publishDateLabel = remember(item.createdAtSeconds) {
                            formatDouyinPublishDate(item.createdAtSeconds)
                        }
                        val durationLabel = formatDurationMillis(media?.durationMillis ?: 0L)
                        val resolutionLabel = if ((media?.width ?: 0) > 0 && (media?.height ?: 0) > 0) {
                            "${media!!.width}×${media.height}"
                        } else {
                            null
                        }
                        if (publishDateLabel != null || durationLabel != null || resolutionLabel != null) {
                            FlowRow(
                                modifier = Modifier.clearAndSetSemantics {},
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                publishDateLabel?.let { MetaTag("发布 $it") }
                                durationLabel?.let { MetaTag("时长 $it") }
                                resolutionLabel?.let { MetaTag("分辨率 $it") }
                            }
                        }
                    }
                }

                item.author?.let { author ->
                    val authorDisplay = author.nickname.ifBlank { "创作者" }
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = if (isDark) TvCinemaTokens.DarkElevated else MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)),
                    ) {
                        BoxWithConstraints(Modifier.fillMaxWidth()) {
                            val isCompact = maxWidth < 500.dp
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clearAndSetSemantics {},
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    TvUserAvatar(
                                        avatarUrls = author.avatarUrls,
                                        nickname = author.nickname,
                                        size = 44.dp,
                                    )
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = authorDisplay,
                                                style = MaterialTheme.typography.titleMedium,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f),
                                            )
                                            if (author.isFollowed) {
                                                MetaTag("已关注")
                                            }
                                        }
                                        Text(
                                            text = "点击右侧按钮浏览全部作品",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                TvActionButton(
                                    text = if (isCompact) "查看作品" else "查看 ${author.nickname} 的作品",
                                    isPrimary = !hasQuickActionBar,
                                    onClick = { onAuthor(author) },
                                    modifier = (if (!hasQuickActionBar && error == null) {
                                        Modifier.focusRequester(primaryFocus)
                                    } else {
                                        Modifier
                                    }).semantics {
                                        contentDescription = "查看 $authorDisplay 的作品"
                                    },
                                )
                            }
                        }
                    }
                }

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    VideoStatChip("点赞", formatCount(item.statistics.likeCount), isDark)
                    VideoStatChip("评论", formatCount(item.statistics.commentCount), isDark)
                    VideoStatChip("收藏", formatCount(item.statistics.collectionCount), isDark)
                    VideoStatChip("分享", formatCount(item.statistics.shareCount), isDark)
                }

                Text(
                    text = "提示：确认键暂停/继续 · 长按确认键或菜单键看详情与设置 · 上下键切作品",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .clearAndSetSemantics {},
                )
            }
        }
    }
}

@Composable
private fun MetaTag(label: String) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primaryContainer,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun VideoStatChip(label: String, value: String, isDark: Boolean) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (isDark) TvCinemaTokens.DarkElevated else MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
