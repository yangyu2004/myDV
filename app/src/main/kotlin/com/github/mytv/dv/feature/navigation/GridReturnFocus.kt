package com.github.mytv.dv.feature.navigation

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.onGloballyPositioned

/** Stores the activated item's key alongside the screen's saveable grid position. */
internal class GridReturnFocus(private val savedItemKey: MutableState<String?>) {
    private var pendingItemKey: String? = savedItemKey.value

    val hasTarget: Boolean
        get() = pendingItemKey != null || savedItemKey.value != null

    val pendingTargetKey: String?
        get() = pendingItemKey

    fun recordActivation(itemKey: String) {
        savedItemKey.value = itemKey
    }

    fun updateTarget(itemKey: String) {
        savedItemKey.value = itemKey
        pendingItemKey = itemKey
    }

    fun restorePendingFocus(itemKey: String, requester: FocusRequester) {
        if (pendingItemKey == itemKey && runCatching { requester.requestFocus() }.getOrDefault(false)) {
            pendingItemKey = null
        }
    }
}

@Composable
internal fun Modifier.restoreGridReturnFocus(returnFocus: GridReturnFocus, itemKey: String): Modifier {
    val requester = remember(itemKey) { FocusRequester() }
    return focusRequester(requester).onGloballyPositioned {
        returnFocus.restorePendingFocus(itemKey, requester)
    }
}

@Composable
internal fun rememberGridReturnFocus(
    overrideKey: String? = null,
    onOverrideConsumed: () -> Unit = {},
): GridReturnFocus {
    val savedKey = rememberSaveable { mutableStateOf<String?>(null) }
    if (overrideKey != null && savedKey.value != overrideKey) {
        savedKey.value = overrideKey
    }
    val returnFocus = remember { GridReturnFocus(savedKey) }
    var lastAppliedOverride by remember { mutableStateOf(overrideKey) }
    if (overrideKey != null && lastAppliedOverride != overrideKey) {
        lastAppliedOverride = overrideKey
        returnFocus.updateTarget(overrideKey)
    } else if (overrideKey == null && lastAppliedOverride != null) {
        lastAppliedOverride = null
    }
    LaunchedEffect(overrideKey) {
        if (overrideKey != null) {
            onOverrideConsumed()
        }
    }
    return returnFocus
}

@Composable
internal fun SyncGridReturnFocus(
    returnFocus: GridReturnFocus,
    gridState: LazyGridState,
    itemKeys: List<String>,
) {
    val targetKey = returnFocus.pendingTargetKey ?: return
    LaunchedEffect(targetKey, itemKeys) {
        val currentTarget = returnFocus.pendingTargetKey ?: return@LaunchedEffect
        if (itemKeys.isEmpty()) return@LaunchedEffect
        val index = itemKeys.indexOf(currentTarget)
        if (index >= 0) {
            withFrameNanos { }
            if (returnFocus.pendingTargetKey == currentTarget &&
                gridState.layoutInfo.visibleItemsInfo.none { it.key == currentTarget }
            ) {
                gridState.scrollToItem(index)
            }
        } else {
            val fallbackKey = itemKeys.first()
            returnFocus.updateTarget(fallbackKey)
            if (gridState.layoutInfo.visibleItemsInfo.none { it.key == fallbackKey }) {
                gridState.scrollToItem(0)
            }
        }
    }
}
