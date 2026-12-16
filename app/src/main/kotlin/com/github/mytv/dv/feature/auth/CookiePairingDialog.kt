package com.github.mytv.dv.feature.auth

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.github.mytv.dv.feature.common.TvActionButton
import com.github.mytv.dv.feature.common.TvCinemaTokens
import com.github.mytv.dv.feature.common.TvErrorBanner
import com.github.mytv.dv.feature.common.TvModalDialog
import com.github.mytv.dv.feature.shared.QrCodeImage

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CookiePairingDialog(
    state: CookiePairingUiState,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onSwitchToWebQr: (() -> Unit)? = null,
) {
    val actionFocus = remember { FocusRequester() }
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f

    LaunchedEffect(state.error) {
        withFrameNanos { runCatching { actionFocus.requestFocus() } }
    }

    TvModalDialog(
        title = "手机扫码登录",
        subtitle = "无需遥控器逐字输入，手机局域网一键推送会话",
        maxWidth = 640.dp,
        onDismissRequest = onDismiss,
        modifier = modifier,
        confirmButton = if (state.error != null) {
            {
                TvActionButton(
                    text = "重新配对",
                    isPrimary = true,
                    onClick = onRetry,
                    modifier = Modifier.focusRequester(actionFocus),
                )
            }
        } else {
            null
        },
        dismissButton = {
            TvActionButton(
                text = "关闭",
                onClick = onDismiss,
                modifier = if (state.error == null) Modifier.focusRequester(actionFocus) else Modifier,
            )
        },
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val isCompactHeight = maxHeight < 250.dp
            val qrSize = if (isCompactHeight) 100.dp else 180.dp
            val qrPadding = if (isCompactHeight) 6.dp else 14.dp
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(if (isCompactHeight) 8.dp else 14.dp),
            ) {
                if (state.isStarting) {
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
                            text = "正在启动局域网安全配对服务…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.clearAndSetSemantics {},
                        )
                    }
                }

                state.address?.let { address ->
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = Color.White,
                            border = BorderStroke(2.dp, TvCinemaTokens.CoralRed.copy(alpha = 0.55f)),
                            shadowElevation = 8.dp,
                        ) {
                            Column(
                                modifier = Modifier.padding(qrPadding),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(if (isCompactHeight) 3.dp else 6.dp),
                            ) {
                                QrCodeImage(
                                    value = address.url,
                                    description = "登录配对二维码",
                                    modifier = Modifier.size(qrSize),
                                )
                                Text(
                                    text = address.displayAddress,
                                    style = if (isCompactHeight) MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelMedium,
                                    color = Color(0xFF232A38),
                                    modifier = Modifier.clearAndSetSemantics {},
                                )
                            }
                        }

                        Column(
                            modifier = Modifier.widthIn(min = 220.dp, max = 340.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(
                                modifier = Modifier.clearAndSetSemantics {},
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                PairingStepItem(step = "1", text = "将手机与电视连接至同一 Wi-Fi 局域网", isDark = isDark)
                                PairingStepItem(step = "2", text = "用手机相机或浏览器扫描左侧二维码", isDark = isDark)
                                PairingStepItem(step = "3", text = "在手机网页粘贴抖音 Cookie 并提交即可登录", isDark = isDark)
                            }
                            Text(
                                text = "手机与电视连接同一局域网，扫码后输入 Cookie。二维码五分钟有效。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }

                Text(
                    text = "仅在可信局域网使用；传输未加密，验证成功后加密保存在电视。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                state.error?.let { TvErrorBanner(it) }
                if (onSwitchToWebQr != null) {
                    TvActionButton(
                        text = "切换网页直扫登录",
                        onClick = onSwitchToWebQr,
                    )
                }
            }
        }
    }
}

@Composable
private fun PairingStepItem(step: String, text: String, isDark: Boolean) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (isDark) TvCinemaTokens.DarkElevated else MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primary,
            ) {
                Text(
                    text = step,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}
