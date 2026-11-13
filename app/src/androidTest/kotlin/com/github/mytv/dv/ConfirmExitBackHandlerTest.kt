package com.github.mytv.dv

import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.mytv.dv.feature.navigation.ConfirmExitBackHandler
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConfirmExitBackHandlerTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun hardwareBackConfirmsExitAndDisabledHandlerYieldsToDestination() {
        var isRoot by mutableStateOf(true)
        var exits = 0
        var destinationBacks = 0
        compose.setContent {
            BackHandler(!isRoot) { destinationBacks++ }
            ConfirmExitBackHandler(isRoot) { exits++ }
            Text("返回键测试")
        }
        pressBack()
        compose.runOnIdle { assertEquals(0, exits); isRoot = false }
        pressBack()
        compose.runOnIdle { assertEquals(1, destinationBacks); assertEquals(0, exits); isRoot = true }
        pressBack()
        compose.runOnIdle { assertEquals("Returning to root must require a fresh confirmation", 0, exits) }
        pressBack()
        compose.runOnIdle { assertEquals(1, exits) }
    }

    @Test fun backgroundingClearsPendingExitConfirmation() {
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        var exits = 0
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                ConfirmExitBackHandler(true) { exits++ }
                Text("后台返回测试")
            }
        }
        pressBack()
        compose.runOnIdle { assertEquals(0, exits); owner.registry.currentState = Lifecycle.State.CREATED }
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        pressBack()
        compose.runOnIdle { assertEquals("A foreground return must not reuse the old confirmation", 0, exits) }
        pressBack()
        compose.runOnIdle { assertEquals(1, exits) }
    }

    private fun pressBack() {
        compose.waitForIdle()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitForIdle()
    }
}
