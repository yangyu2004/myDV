package com.github.mytv.dv.feature.navigation

import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.github.mytv.dv.domain.navigation.ExitConfirmation

/** Only the root destination consumes Back to confirm exiting the application. */
@Composable
internal fun ConfirmExitBackHandler(isEnabled: Boolean, onExit: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val confirmation = remember { ExitConfirmation() }
    DisposableEffect(lifecycle, isEnabled) {
        confirmation.reset()
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) confirmation.reset()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            confirmation.reset()
        }
    }
    BackHandler(isEnabled) {
        if (confirmation.shouldExit(SystemClock.elapsedRealtime())) onExit()
        else Toast.makeText(context, "再按一次退出", Toast.LENGTH_SHORT).show()
    }
}
