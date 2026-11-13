package com.github.mytv.dv.testing

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Debug-only host that reinstalls test content after a real Activity recreation. */
class RestorationTestActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { content?.invoke() }
    }

    override fun onDestroy() {
        if (discardViewModelsOnDestroy) viewModelStore.clear()
        super.onDestroy()
    }

    companion object {
        var discardViewModelsOnDestroy = false
        // Each test installs and clears this on the main thread. No release entry point.
        var content by mutableStateOf<(@Composable () -> Unit)?>(null)
    }
}
