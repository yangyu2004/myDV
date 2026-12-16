package com.github.mytv.dv.feature.auth

import android.view.KeyEvent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.github.mytv.dv.feature.common.TvActionButton
import com.github.mytv.dv.feature.common.TvErrorBanner
import com.github.mytv.dv.feature.common.TvModalDialog

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CookieLoginDialog(
    isLoading: Boolean,
    error: String?,
    onSubmit: (String) -> Unit,
    onDismiss: () -> Unit,
    onSwitchToWebQr: (() -> Unit)? = null,
    onSwitchToPairing: (() -> Unit)? = null,
) {
    // Credentials are deliberately not saved through rememberSaveable or saved instance state.
    var cookieHeader by remember { mutableStateOf("") }
    val inputFocus = remember { FocusRequester() }
    val inputDownFocus = remember { FocusRequester() }
    val hasAlternativeActions = onSwitchToWebQr != null || onSwitchToPairing != null
    val submitCookie = { if (!isLoading && cookieHeader.isNotBlank()) onSubmit(cookieHeader) }

    TvModalDialog(
        title = "登录抖音账号",
        onDismissRequest = { if (!isLoading) onDismiss() },
        confirmButton = {
            TvActionButton(
                text = if (isLoading) "验证中…" else "登录",
                isPrimary = true,
                enabled = !isLoading && cookieHeader.isNotBlank(),
                onClick = submitCookie,
            )
        },
        dismissButton = {
            TvActionButton(
                text = "取消",
                modifier = if (hasAlternativeActions) Modifier else Modifier.focusRequester(inputDownFocus),
                enabled = !isLoading,
                onClick = onDismiss,
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "粘贴你从抖音网页版取得的 Cookie。验证成功后加密保存在本机。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = cookieHeader,
                onValueChange = { value -> cookieHeader = clampCookieInput(value) },
                enabled = !isLoading,
                label = { Text("登录 Cookie") },
                shape = RoundedCornerShape(14.dp),
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submitCookie() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(inputFocus)
                    .onPreviewKeyEvent { event ->
                        val native = event.nativeKeyEvent
                        if (native.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                            when (native.action) {
                                KeyEvent.ACTION_DOWN -> {
                                    if (!isLoading) runCatching { inputDownFocus.requestFocus() }
                                    true
                                }
                                KeyEvent.ACTION_UP -> true
                                else -> false
                            }
                        } else {
                            false
                        }
                    },
                maxLines = 4,
                isError = error != null,
            )
            LaunchedEffect(isLoading) {
                if (!isLoading) {
                    withFrameNanos { runCatching { inputFocus.requestFocus() } }
                }
            }
            error?.let { TvErrorBanner(it) }
            if (onSwitchToWebQr != null || onSwitchToPairing != null) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (onSwitchToWebQr != null) {
                        TvActionButton(
                            text = "切换网页直扫登录",
                            modifier = Modifier.focusRequester(inputDownFocus),
                            enabled = !isLoading,
                            onClick = onSwitchToWebQr,
                        )
                    }
                    if (onSwitchToPairing != null) {
                        TvActionButton(
                            text = "手机扫码登录",
                            modifier = if (onSwitchToWebQr == null) Modifier.focusRequester(inputDownFocus) else Modifier,
                            enabled = !isLoading,
                            onClick = onSwitchToPairing,
                        )
                    }
                }
            }
        }
    }
}

internal const val MAX_COOKIE_INPUT_LENGTH = 16_384

internal fun clampCookieInput(value: String): String =
    if (value.length <= MAX_COOKIE_INPUT_LENGTH) value else value.take(MAX_COOKIE_INPUT_LENGTH)
