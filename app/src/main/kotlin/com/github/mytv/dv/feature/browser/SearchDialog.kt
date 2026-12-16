package com.github.mytv.dv.feature.browser

import android.view.KeyEvent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.github.mytv.dv.feature.common.TvActionButton
import com.github.mytv.dv.feature.common.TvCinemaTokens
import com.github.mytv.dv.feature.common.TvErrorBanner
import com.github.mytv.dv.feature.common.TvModalDialog

@Composable
fun SearchDialog(
    initialQuery: String,
    suggestions: List<String>,
    onQueryChanged: (String) -> Unit,
    onSearch: (String) -> Unit,
    onDismiss: () -> Unit,
    history: List<String> = emptyList(),
    historyError: String? = null,
    onRemoveHistory: (String) -> Unit = {},
    onClearHistory: () -> Unit = {},
) {
    var query by remember { mutableStateOf(initialQuery) }
    val inputFocus = remember { FocusRequester() }
    val inputDownFocus = remember { FocusRequester() }
    val submitQuery = { if (query.isNotBlank()) onSearch(query) }

    TvModalDialog(
        title = "搜索视频",
        maxWidth = 580.dp,
        onDismissRequest = onDismiss,
        confirmButton = {
            TvActionButton(
                text = "搜索",
                isPrimary = true,
                enabled = query.isNotBlank(),
                onClick = submitQuery,
            )
        },
        dismissButton = {
            TvActionButton(
                text = "取消",
                modifier = if (history.isEmpty() && historyError == null && suggestions.isEmpty()) {
                    Modifier.focusRequester(inputDownFocus)
                } else {
                    Modifier
                },
                onClick = onDismiss,
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 340.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { value ->
                    if (value.length <= 200) {
                        query = value
                        onQueryChanged(value)
                    }
                },
                label = { Text("关键词") },
                shape = RoundedCornerShape(14.dp),
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { submitQuery() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(inputFocus)
                    .onPreviewKeyEvent { event ->
                        val native = event.nativeKeyEvent
                        if (native.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                            when (native.action) {
                                KeyEvent.ACTION_DOWN -> {
                                    runCatching { inputDownFocus.requestFocus() }
                                    true
                                }
                                KeyEvent.ACTION_UP -> true
                                else -> false
                            }
                        } else {
                            false
                        }
                    },
            )
            LaunchedEffect(Unit) {
                withFrameNanos { runCatching { inputFocus.requestFocus() } }
            }

            historyError?.let { TvErrorBanner(it) }

            if (history.isNotEmpty() || historyError != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "搜索历史",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    TvActionButton(
                        text = "清空历史",
                        modifier = if (history.isEmpty()) Modifier.focusRequester(inputDownFocus) else Modifier,
                        isDanger = true,
                        onClick = onClearHistory,
                    )
                }
                history.forEachIndexed { index, previous ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SearchListRowButton(
                            text = previous,
                            leadingSymbol = "↺",
                            onClick = { onSearch(previous) },
                            modifier = Modifier
                                .weight(1f)
                                .then(if (index == 0) Modifier.focusRequester(inputDownFocus) else Modifier),
                        )
                        val deleteLabel = "删除 $previous"
                        HistoryDeletePill(
                            semanticsLabel = deleteLabel,
                            onClick = { onRemoveHistory(previous) },
                        )
                    }
                }
            }

            if (suggestions.isNotEmpty()) {
                Text(
                    text = "搜索联想",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.clearAndSetSemantics {},
                )
            }
            suggestions.take(8).forEachIndexed { index, suggestion ->
                SearchListRowButton(
                    text = suggestion,
                    leadingSymbol = "⌕",
                    onClick = { onSearch(suggestion) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (index == 0 && history.isEmpty() && historyError == null) {
                                Modifier.focusRequester(inputDownFocus)
                            } else {
                                Modifier
                            },
                        ),
                )
            }
        }
    }
}

@Composable
private fun SearchListRowButton(
    text: String,
    leadingSymbol: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var isFocused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (isFocused) 1.02f else 1f,
        animationSpec = tween(durationMillis = 130),
        label = "searchRowScale",
    )
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f

    Surface(
        onClick = onClick,
        modifier = modifier
            .onFocusChanged { isFocused = it.isFocused }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            },
        shape = RoundedCornerShape(12.dp),
        color = when {
            isFocused -> if (isDark) TvCinemaTokens.DarkFocused else MaterialTheme.colorScheme.primaryContainer
            else -> if (isDark) TvCinemaTokens.DarkElevated else MaterialTheme.colorScheme.surfaceVariant
        },
        border = if (isFocused) {
            BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
        } else {
            BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = leadingSymbol,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.clearAndSetSemantics {},
            )
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun HistoryDeletePill(
    semanticsLabel: String,
    onClick: () -> Unit,
) {
    var isFocused by remember { mutableStateOf(false) }
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    Surface(
        onClick = onClick,
        modifier = Modifier
            .widthIn(max = 96.dp)
            .onFocusChanged { isFocused = it.isFocused }
            .semantics {
                contentDescription = semanticsLabel
                set(SemanticsProperties.Text, listOf(AnnotatedString(semanticsLabel)))
            },
        shape = CircleShape,
        color = when {
            isFocused -> Color(0xFFD92648)
            isDark -> Color(0xFF281620)
            else -> MaterialTheme.colorScheme.surfaceVariant
        },
        border = if (isFocused) {
            BorderStroke(2.dp, Color.White)
        } else {
            BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f))
        },
    ) {
        Text(
            text = "删除",
            style = MaterialTheme.typography.labelMedium,
            color = if (isFocused) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier
                .padding(horizontal = 14.dp, vertical = 9.dp)
                .clearAndSetSemantics {},
        )
    }
}
