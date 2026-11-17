package com.github.mytv.dv.feature.about

import android.view.KeyEvent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.github.mytv.dv.BuildConfig
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.github.mytv.dv.domain.update.ProjectLinks
import com.github.mytv.dv.feature.common.TvActionButton
import com.github.mytv.dv.feature.common.TvCinemaTokens
import com.github.mytv.dv.feature.common.TvErrorBanner
import com.github.mytv.dv.feature.common.TvModalDialog
import com.github.mytv.dv.feature.shared.QrCodeImage
import kotlinx.coroutines.launch

@Composable
internal fun AboutDialog(
    versionName: String,
    versionCode: Long,
    state: AboutUiState,
    onCheck: () -> Unit,
    onOpenLink: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val scrollState = rememberScrollState()
    val coroutineScope = rememberCoroutineScope()
    val initialFocus = remember { FocusRequester() }
    val scrollStepPx = with(LocalDensity.current) { 80.dp.toPx() }
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f

    LaunchedEffect(Unit) {
        withFrameNanos { runCatching { initialFocus.requestFocus() } }
    }

    TvModalDialog(
        title = "关于 ${BuildConfig.APP_LABEL}",
        subtitle = "版本 $versionName ($versionCode)",
        maxWidth = 640.dp,
        onDismissRequest = onDismiss,
        confirmButton = {
            TvActionButton(
                text = "检查发布",
                isPrimary = true,
                enabled = !state.isChecking,
                onClick = onCheck,
            )
        },
        dismissButton = {
            TvActionButton(
                text = "关闭",
                onClick = onDismiss,
            )
        },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color.White,
                    border = BorderStroke(1.5.dp, TvCinemaTokens.CoralRed.copy(alpha = 0.5f)),
                ) {
                    Box(Modifier.padding(10.dp)) {
                        QrCodeImage(
                            value = ProjectLinks.PROJECT_URL,
                            description = "项目地址二维码",
                            modifier = Modifier.size(132.dp),
                        )
                    }
                }
                Text(
                    text = "扫码访问项目主页",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(max = 300.dp)
                    .verticalScroll(scrollState),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Kotlin 重建开发版",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = ProjectLinks.PROJECT_URL,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TvActionButton(
                    text = "打开项目主页",
                    onClick = { onOpenLink(ProjectLinks.PROJECT_URL) },
                    modifier = Modifier.focusRequester(initialFocus),
                )
                Text(
                    text = "基于 mytv-android/myDV 的功能重建",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                TvActionButton(
                    text = "原项目",
                    onClick = { onOpenLink(ProjectLinks.UPSTREAM_URL) },
                )
                Text(
                    text = "当前开发版与旧版发布包独立安装，仓库发布信息不代表可覆盖更新。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (state.isChecking) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(RoundedCornerShape(2.dp)),
                        color = MaterialTheme.colorScheme.primary,
                    )
                }

                state.error?.let { TvErrorBanner(it) }

                if (state.hasChecked && state.release == null) {
                    Text(
                        text = "仓库暂无正式发布",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                state.release?.let { release ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = if (isDark) TvCinemaTokens.DarkElevated else MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "仓库最新发布：${release.tagName}",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = release.title,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (release.notes.isNotBlank()) {
                                var isNotesFocused by remember { mutableStateOf(false) }
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .onFocusChanged { isNotesFocused = it.isFocused }
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(
                                            if (isDark) TvCinemaTokens.DarkCard else MaterialTheme.colorScheme.surface,
                                        )
                                        .border(
                                            BorderStroke(
                                                if (isNotesFocused) 2.5.dp else 1.dp,
                                                if (isNotesFocused) {
                                                    MaterialTheme.colorScheme.primary
                                                } else {
                                                    MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
                                                },
                                            ),
                                            RoundedCornerShape(10.dp),
                                        )
                                        .onPreviewKeyEvent { keyEvent ->
                                            val native = keyEvent.nativeKeyEvent
                                            if (native.action != KeyEvent.ACTION_DOWN) return@onPreviewKeyEvent false
                                            when (native.keyCode) {
                                                KeyEvent.KEYCODE_DPAD_DOWN -> if (scrollState.value < scrollState.maxValue) {
                                                    coroutineScope.launch { scrollState.scrollBy(scrollStepPx) }
                                                    true
                                                } else {
                                                    false
                                                }
                                                KeyEvent.KEYCODE_DPAD_UP -> if (scrollState.value > 0) {
                                                    coroutineScope.launch { scrollState.scrollBy(-scrollStepPx) }
                                                    true
                                                } else {
                                                    false
                                                }
                                                else -> false
                                            }
                                        }
                                        .focusable()
                                        .padding(10.dp),
                                ) {
                                    Text(
                                        text = release.notes,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = Color.White,
                            ) {
                                Box(Modifier.padding(8.dp)) {
                                    QrCodeImage(
                                        value = release.pageUrl,
                                        description = "发布页二维码",
                                        modifier = Modifier.size(144.dp),
                                    )
                                }
                            }
                            TvActionButton(
                                text = "查看发布与下载",
                                onClick = { onOpenLink(release.pageUrl) },
                            )
                        }
                    }
                }
            }
        }
    }
}
