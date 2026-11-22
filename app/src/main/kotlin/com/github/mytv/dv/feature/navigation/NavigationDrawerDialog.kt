package com.github.mytv.dv.feature.navigation

import android.view.KeyEvent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.github.mytv.dv.domain.settings.BrowseMode
import com.github.mytv.dv.feature.browser.BrowserSection
import com.github.mytv.dv.feature.common.TvBrandBadge
import com.github.mytv.dv.feature.common.TvCinemaTokens
import com.github.mytv.dv.feature.input.RemoteKeyBindings

/** A separate dialog window confines TV focus and prevents keys reaching the page below. */
@Composable
internal fun NavigationDrawerDialog(
    selectedSection: BrowserSection,
    onSelect: (BrowserSection) -> Unit,
    onSettings: () -> Unit,
    onDismiss: () -> Unit,
    onAbout: () -> Unit = {},
    browseMode: BrowseMode? = null,
    onToggleBrowseMode: (() -> Unit)? = null,
    isGuest: Boolean = false,
    canRetrySavedSession: Boolean = false,
    onLogin: (() -> Unit)? = null,
    onRetrySavedSession: (() -> Unit)? = null,
) {
    val selectedRequester = remember { FocusRequester() }
    var menuDownSeen by remember { mutableStateOf(false) }
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(
            Modifier
                .fillMaxSize()
                .onPreviewKeyEvent {
                    val native = it.nativeKeyEvent
                    if (RemoteKeyBindings.isMenu(native.keyCode)) {
                        when (native.action) {
                            KeyEvent.ACTION_DOWN -> {
                                if (native.repeatCount == 0) menuDownSeen = true
                            }
                            KeyEvent.ACTION_UP -> {
                                val shouldDismiss = menuDownSeen && !native.isCanceled
                                menuDownSeen = false
                                if (shouldDismiss) onDismiss()
                            }
                            else -> menuDownSeen = false
                        }
                        true
                    } else {
                        false
                    }
                },
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(300.dp)
                    .align(Alignment.CenterStart),
                shape = RoundedCornerShape(topEnd = 24.dp, bottomEnd = 24.dp),
                color = if (isDark) Color(0xF5131722) else MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                shadowElevation = 20.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 18.dp, vertical = 22.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TvBrandBadge()
                        Text(
                            text = "导航菜单",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.clearAndSetSemantics {},
                        )
                    }
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp)
                            .height(1.dp)
                            .background(
                                Brush.horizontalGradient(
                                    listOf(
                                        TvCinemaTokens.CoralRed.copy(alpha = 0.6f),
                                        TvCinemaTokens.IceCyan.copy(alpha = 0.4f),
                                        Color.Transparent,
                                    ),
                                ),
                            ),
                    )
                    BrowserSection.entries.forEach { section ->
                        val glyph = when (section) {
                            BrowserSection.RECOMMENDED -> "✦"
                            BrowserSection.SEARCH -> "⌕"
                            BrowserSection.LIVE -> "◉"
                            BrowserSection.LIBRARY -> "★"
                        }
                        DrawerDestinationItem(
                            label = section.label,
                            glyph = glyph,
                            isSelected = section == selectedSection,
                            modifier = if (section == selectedSection) Modifier.focusRequester(selectedRequester) else Modifier,
                            onClick = { onSelect(section) },
                        )
                    }
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 8.dp),
                        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f),
                    )
                    if (isGuest && onLogin != null) {
                        DrawerDestinationItem(
                            label = "登录抖音账号",
                            glyph = "☺",
                            isSelected = false,
                            onClick = onLogin,
                        )
                    }
                    if (isGuest && canRetrySavedSession && onRetrySavedSession != null) {
                        DrawerDestinationItem(
                            label = "重试已保存的登录",
                            glyph = "↻",
                            isSelected = false,
                            onClick = onRetrySavedSession,
                        )
                    }
                    if (browseMode != null && onToggleBrowseMode != null) {
                        DrawerDestinationItem(
                            label = when (browseMode) {
                                BrowseMode.DIRECT_FEED -> "切换为多列片库"
                                BrowseMode.GRID_LIST -> "切换为直刷模式"
                            },
                            glyph = "⇄",
                            isSelected = false,
                            onClick = onToggleBrowseMode,
                        )
                    }
                    DrawerDestinationItem(
                        label = "设置",
                        glyph = "⚙",
                        isSelected = false,
                        onClick = onSettings,
                    )
                    DrawerDestinationItem(
                        label = "关于",
                        glyph = "ⓘ",
                        isSelected = false,
                        onClick = onAbout,
                    )
                    DrawerDestinationItem(
                        label = "关闭菜单",
                        glyph = "✕",
                        isSelected = false,
                        onClick = onDismiss,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = "遥控器提示：按菜单键可快速开关抽屉",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                            .clearAndSetSemantics {},
                    )
                }
            }
        }
        LaunchedEffect(Unit) { withFrameNanos { runCatching { selectedRequester.requestFocus() } } }
    }
}

@Composable
private fun DrawerDestinationItem(
    label: String,
    glyph: String,
    isSelected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var isFocused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (isFocused) 1.03f else 1f,
        animationSpec = tween(durationMillis = 140),
        label = "drawerItemScale",
    )
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f

    val containerColor = when {
        isSelected && isFocused -> TvCinemaTokens.CoralRedBright
        isSelected -> MaterialTheme.colorScheme.primaryContainer
        isFocused -> if (isDark) TvCinemaTokens.DarkFocused else MaterialTheme.colorScheme.surfaceVariant
        else -> Color.Transparent
    }
    val contentColor = when {
        isSelected && isFocused -> Color.White
        isSelected -> MaterialTheme.colorScheme.onPrimaryContainer
        isFocused -> MaterialTheme.colorScheme.onSurface
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val borderStroke = when {
        isFocused && isSelected -> BorderStroke(2.5.dp, Color.White)
        isFocused -> BorderStroke(2.5.dp, MaterialTheme.colorScheme.primary)
        isSelected -> BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f))
        else -> null
    }

    Surface(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .onFocusChanged { isFocused = it.isFocused }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            },
        shape = RoundedCornerShape(14.dp),
        color = containerColor,
        border = borderStroke,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isSelected) {
                Box(
                    Modifier
                        .width(4.dp)
                        .height(16.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(if (isFocused) Color.White else MaterialTheme.colorScheme.primary),
                )
            }
            Text(
                text = glyph,
                style = MaterialTheme.typography.titleMedium,
                color = contentColor,
                modifier = Modifier.clearAndSetSemantics {},
            )
            Text(
                text = label,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = if (isSelected || isFocused) FontWeight.Bold else FontWeight.Medium,
                color = contentColor,
            )
        }
    }
}
