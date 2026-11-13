package com.github.mytv.dv.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import com.github.mytv.dv.domain.danmaku.DanmakuFontSize
import com.github.mytv.dv.domain.danmaku.DanmakuSettings
import com.github.mytv.dv.domain.danmaku.DanmakuSpeed
import com.github.mytv.dv.feature.common.TvFilterPill

@Composable
internal fun DanmakuSettingsSection(settings: DanmakuSettings, onChange: (DanmakuSettings) -> Unit) {
    SettingsSwitchRow(
        label = "显示弹幕",
        checked = settings.isEnabled,
        onCheckedChange = { onChange(settings.copy(isEnabled = it)) },
    )
    SettingsGroupTitle("弹幕字号")
    DanmakuOptions(DanmakuFontSize.entries, settings.fontSize, { onChange(settings.copy(fontSize = it)) }) {
        when (it) {
            DanmakuFontSize.EXTRA_SMALL -> "极小"
            DanmakuFontSize.SMALL -> "小"
            DanmakuFontSize.MEDIUM -> "中"
            DanmakuFontSize.LARGE -> "大"
            DanmakuFontSize.EXTRA_LARGE -> "极大"
        }
    }
    SettingsGroupTitle("弹幕移动速度")
    DanmakuOptions(DanmakuSpeed.entries, settings.speed, { onChange(settings.copy(speed = it)) }) {
        when (it) {
            DanmakuSpeed.SLOW -> "慢"
            DanmakuSpeed.NORMAL -> "正常"
            DanmakuSpeed.FAST -> "快"
        }
    }
    SettingsGroupTitle("弹幕显示区域")
    DanmakuOptions(DanmakuSettings.AREAS, settings.areaFraction, { onChange(settings.copy(areaFraction = it)) }) {
        "区域 ${(it * 100).toInt()}%"
    }
    SettingsGroupTitle("弹幕不透明度")
    DanmakuOptions(DanmakuSettings.OPACITIES, settings.opacity, { onChange(settings.copy(opacity = it)) }) {
        "不透明度 ${(it * 100).toInt()}%"
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> DanmakuOptions(
    values: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    label: (T) -> String,
) {
    values.chunked(3).forEach { row ->
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            row.forEach { value ->
                TvFilterPill(
                    text = label(value),
                    selected = selected == value,
                    onClick = { onSelect(value) },
                )
            }
        }
    }
}
