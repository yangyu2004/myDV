package com.github.mytv.dv.feature.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.github.mytv.dv.feature.common.TvActionButton
import com.github.mytv.dv.feature.common.TvModalDialog

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlaybackErrorAndMenuDialog(
    error: String?,
    isMenuVisible: Boolean,
    title: String,
    canRetryError: Boolean,
    hasDanmakuError: Boolean,
    onRetry: () -> Unit,
    onResumePlay: () -> Unit,
    onClosePlayer: () -> Unit,
    onOpenNavigation: (() -> Unit)?,
    onDetails: (() -> Unit)?,
    onSettings: (() -> Unit)?,
    onRetryDanmaku: () -> Unit,
    allowClosePlayer: Boolean = true,
    onExitApp: (() -> Unit)? = null,
    onSkipNext: (() -> Unit)? = null,
) {
    val defaultDialogFocus = remember { FocusRequester() }
    val dismissAction = if (allowClosePlayer) onClosePlayer else (onExitApp ?: onClosePlayer)
    val dismissLabel = if (allowClosePlayer) "返回列表" else "退出应用"
    LaunchedEffect(error != null, isMenuVisible) {
        withFrameNanos { runCatching { defaultDialogFocus.requestFocus() } }
    }
    // A separate dialog window owns focus so menu keys cannot reach PlayerView.
    TvModalDialog(
        title = if (error != null) "播放提示" else "播放菜单",
        maxWidth = 620.dp,
        onDismissRequest = { if (error != null) dismissAction() else onResumePlay() },
        confirmButton = when {
            canRetryError -> ({
                TvActionButton(
                    text = "重试",
                    isPrimary = true,
                    modifier = Modifier.focusRequester(defaultDialogFocus),
                    onClick = onRetry,
                )
            })
            isMenuVisible -> ({
                TvActionButton(
                    text = "继续播放",
                    isPrimary = true,
                    modifier = Modifier.focusRequester(defaultDialogFocus),
                    onClick = onResumePlay,
                )
            })
            else -> null
        },
        dismissButton = {
            TvActionButton(
                text = dismissLabel,
                modifier = if (!canRetryError && !isMenuVisible) {
                    Modifier.focusRequester(defaultDialogFocus)
                } else {
                    Modifier
                },
                onClick = dismissAction,
            )
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            val summaryText = error ?: title
            if (summaryText.isNotBlank()) {
                Text(
                    text = summaryText,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val showNavigation = onOpenNavigation != null && (isMenuVisible || !allowClosePlayer)
            val showSkipNext = error != null && onSkipNext != null
            val hasSecondaryActions =
                showNavigation ||
                    showSkipNext ||
                    onDetails != null ||
                    onSettings != null ||
                    (isMenuVisible && hasDanmakuError)
            if (hasSecondaryActions) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (showSkipNext) {
                        TvActionButton(
                            text = "跳过此视频",
                            leadingGlyph = "↓",
                            onClick = { onResumePlay(); onSkipNext?.invoke() },
                        )
                    }
                    if (showNavigation) {
                        TvActionButton(
                            text = "打开导航",
                            leadingGlyph = "☰",
                            onClick = { onResumePlay(); onOpenNavigation?.invoke() },
                        )
                    }
                    if (onDetails != null) {
                        TvActionButton(
                            text = "视频详情",
                            onClick = { onResumePlay(); onDetails() },
                        )
                    }
                    if (onSettings != null) {
                        TvActionButton(
                            text = "播放设置",
                            leadingGlyph = "⚙",
                            onClick = { onResumePlay(); onSettings() },
                        )
                    }
                    if (isMenuVisible && hasDanmakuError) {
                        TvActionButton(
                            text = "重试弹幕",
                            leadingGlyph = "↻",
                            onClick = { onResumePlay(); onRetryDanmaku() },
                        )
                    }
                }
            }
        }
    }
}
