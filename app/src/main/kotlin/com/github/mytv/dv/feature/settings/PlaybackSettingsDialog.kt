package com.github.mytv.dv.feature.settings

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.github.mytv.dv.domain.playback.DecoderStrategy
import com.github.mytv.dv.domain.playback.VideoQuality
import com.github.mytv.dv.domain.settings.BrowseMode
import com.github.mytv.dv.domain.settings.ThemeMode
import com.github.mytv.dv.feature.common.TvActionButton
import com.github.mytv.dv.feature.common.TvCinemaTokens
import com.github.mytv.dv.feature.common.TvFilterPill
import com.github.mytv.dv.feature.common.TvModalDialog
import com.github.mytv.dv.playback.DecoderCapabilityChecker

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlaybackSettingsDialog(
    settings: PlaybackSettings,
    onSave: (PlaybackSettings) -> Unit,
    onDismiss: () -> Unit,
    appearance: AppearanceSettings? = null,
    onAppearanceSave: (AppearanceSettings) -> Unit = {},
) {
    var appearanceDraft by remember(appearance) { mutableStateOf(appearance) }
    var draft by remember(settings) { mutableStateOf(settings) }
    val selectedQualityFocus = remember { FocusRequester() }
    val context = LocalContext.current
    val supportsHardwareHevc = remember(context) { DecoderCapabilityChecker.supportsHardwareHevc() }

    TvModalDialog(
        title = "播放设置",
        maxWidth = 620.dp,
        onDismissRequest = onDismiss,
        confirmButton = {
            TvActionButton(
                text = "保存",
                isPrimary = true,
                onClick = {
                    appearanceDraft?.let(onAppearanceSave)
                    onSave(draft)
                },
            )
        },
        dismissButton = {
            TvActionButton(
                text = "取消",
                onClick = onDismiss,
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 340.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SettingsGroupTitle("清晰度")
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VideoQuality.entries.forEach { quality ->
                    TvFilterPill(
                        text = if (quality == VideoQuality.AUTO) "自动" else quality.name.drop(1) + "P",
                        selected = draft.quality == quality,
                        onClick = { draft = draft.copy(quality = quality) },
                        modifier = if (quality == settings.quality) Modifier.focusRequester(selectedQualityFocus) else Modifier,
                    )
                }
            }
            LaunchedEffect(Unit) {
                withFrameNanos { runCatching { selectedQualityFocus.requestFocus() } }
            }

            SettingsGroupTitle("首页交互模式")
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BrowseMode.entries.forEach { mode ->
                    TvFilterPill(
                        text = when (mode) {
                            BrowseMode.DIRECT_FEED -> "直刷模式（打开即播）"
                            BrowseMode.GRID_LIST -> "多列片库（网格选片）"
                        },
                        selected = draft.browseMode == mode,
                        onClick = { draft = draft.copy(browseMode = mode) },
                    )
                }
            }
            Text(
                text = when (draft.browseMode) {
                    BrowseMode.DIRECT_FEED -> "打开推荐页直接全屏播放并上下切换视频，节省低配投影仪内存；按菜单键打开导航/切换其他板块"
                    BrowseMode.GRID_LIST -> "展示多列视频封面卡片列表，适合高配设备手动挑片后点播"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            SettingsGroupTitle("倍速播放")
            PlaybackSettings.SUPPORTED_SPEEDS.chunked(4).forEach { speeds ->
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    speeds.forEach { speed ->
                        TvFilterPill(
                            text = "${speed}×",
                            selected = draft.playbackSpeed == speed,
                            onClick = { draft = draft.copy(playbackSpeed = speed) },
                        )
                    }
                }
            }

            SettingsGroupTitle("解码策略")
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DecoderStrategy.entries.forEach { strategy ->
                    TvFilterPill(
                        text = when (strategy) {
                            DecoderStrategy.H264_FIRST -> "H.264 硬解优先（推荐）"
                            DecoderStrategy.SMART -> "智能选择（HEVC 优先）"
                            DecoderStrategy.HARDWARE_FIRST -> "硬解优先"
                            DecoderStrategy.SOFTWARE_FIRST -> "软解优先"
                            DecoderStrategy.FORCE_H264 -> "强制 H.264"
                            DecoderStrategy.FORCE_HEVC -> "强制 HEVC"
                        },
                        selected = draft.decoderStrategy == strategy,
                        onClick = { draft = draft.copy(decoderStrategy = strategy) },
                    )
                }
            }
            Text(
                text = when (draft.decoderStrategy) {
                    DecoderStrategy.H264_FIRST ->
                        "优先调用最稳的 H.264 硬件解码（避免 HEVC 高规格卡顿）；仅当视频无 H.264 时自动兼容 HEVC"
                    DecoderStrategy.SMART ->
                        if (supportsHardwareHevc) {
                            "本机支持 HEVC 硬解：优先 HEVC 省流量，首帧超时 8 秒自动降级 H.264/软解"
                        } else {
                            "本机暂不支持 1080P HEVC 硬解：自动选用 H.264 并保留超时兜底"
                        }
                    DecoderStrategy.HARDWARE_FIRST -> "优先调用系统硬件解码器，首帧超时 8 秒或解码失败自动切换软解"
                    DecoderStrategy.SOFTWARE_FIRST -> "优先使用内置系统软解（适合排查花屏/绿屏，CPU 占用较高）"
                    DecoderStrategy.FORCE_H264 -> "强制仅播 H.264 流，兼容性最佳"
                    DecoderStrategy.FORCE_HEVC -> "强制选用 HEVC 流；若解码异常将尝试软解兜底"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            SettingsGroupTitle("预加载后续视频数量")
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PlaybackSettings.SUPPORTED_PRELOAD_COUNTS.forEach { count ->
                    TvFilterPill(
                        text = "$count 条",
                        selected = draft.preloadCount == count,
                        onClick = { draft = draft.copy(preloadCount = count) },
                    )
                }
            }

            SettingsSwitchRow(
                label = "推荐流过滤竖屏视频",
                checked = draft.shouldHidePortraitVideos,
                onCheckedChange = { draft = draft.copy(shouldHidePortraitVideos = it) },
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))

            SettingsGroupTitle("播放页相关设置")
            SettingsSwitchRow(
                label = "右上角显示当前时间",
                description = "播放页右上角显示当前时间",
                checked = draft.showPlayerClock,
                onCheckedChange = { draft = draft.copy(showPlayerClock = it) },
            )
            Text(
                text = "开启后播放页右上角常驻浅半透明时钟；关闭后进入纯沉浸无遮挡观影",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))

            DanmakuSettingsSection(draft.danmaku) { draft = draft.copy(danmaku = it) }

            appearanceDraft?.let { current ->
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
                SettingsGroupTitle("主题模式")
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ThemeMode.entries.forEach { mode ->
                        TvFilterPill(
                            text = when (mode) {
                                ThemeMode.SYSTEM -> "跟随系统"
                                ThemeMode.LIGHT -> "浅色"
                                ThemeMode.DARK -> "暗色"
                            },
                            selected = current.themeMode == mode,
                            onClick = { appearanceDraft = current.copy(themeMode = mode) },
                        )
                    }
                }
                val supportsDynamicColor = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                SettingsSwitchRow(
                    label = if (supportsDynamicColor) "设备主题色" else "设备主题色（需要 Android 12+）",
                    description = "设备主题色",
                    checked = current.isDynamicColorEnabled,
                    enabled = supportsDynamicColor,
                    onCheckedChange = { appearanceDraft = current.copy(isDynamicColorEnabled = it) },
                )
            }
        }
    }
}

@Composable
internal fun SettingsGroupTitle(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun SettingsSwitchRow(
    label: String,
    description: String = label,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    var isFocused by remember { mutableStateOf(false) }
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val rowShape = RoundedCornerShape(14.dp)
    val bgColor = when {
        isFocused -> if (isDark) TvCinemaTokens.DarkFocused else MaterialTheme.colorScheme.primaryContainer
        else -> if (isDark) TvCinemaTokens.DarkElevated else MaterialTheme.colorScheme.surfaceVariant
    }
    val borderStroke = if (isFocused) {
        BorderStroke(2.5.dp, MaterialTheme.colorScheme.primary)
    } else {
        BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .onFocusChanged { isFocused = it.isFocused }
            .clip(rowShape)
            .background(bgColor, rowShape)
            .border(borderStroke, rowShape)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .semantics { contentDescription = description }
            .padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}
