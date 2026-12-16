package com.github.mytv.dv

import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.material3.*
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.mytv.dv.feature.auth.CookieLoginDialog
import com.github.mytv.dv.feature.browser.SearchDialog
import com.github.mytv.dv.feature.common.TvActionButton
import com.github.mytv.dv.feature.common.TvModalDialog
import com.github.mytv.dv.feature.settings.PlaybackSettings
import com.github.mytv.dv.feature.settings.PlaybackSettingsDialog
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class DialogRemoteInputTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun searchOpensWithInputFocusAndImeSearchSubmitsTheQuery() {
        var searched: String? = null
        compose.setContent { MaterialTheme {
            val mode = LocalInputModeManager.current
            LaunchedEffect(Unit) { mode.requestInputMode(InputMode.Keyboard) }
            SearchDialog("", emptyList(), {}, { searched = it }, {})
        } }
        compose.onNode(hasSetTextAction()).assertIsFocused().performTextInput("遥控搜索")
        compose.onNode(hasSetTextAction()).performImeAction()
        compose.runOnIdle { assertEquals("遥控搜索", searched) }
    }

    @Test fun searchDpadDownMovesFocusFromInputToFirstHistoryResult() {
        compose.setContent { MaterialTheme {
            SearchDialog("", emptyList(), {}, {}, {}, history = listOf("123"))
        } }
        compose.onNode(hasSetTextAction()).assertIsFocused().performKeyInput {
            keyDown(Key.DirectionDown)
            keyUp(Key.DirectionDown)
        }
        compose.onNodeWithText("123").assertIsFocused()
    }

    @Test fun searchDpadDownMovesFocusToFirstSuggestionWhenHistoryIsEmpty() {
        compose.setContent { MaterialTheme {
            SearchDialog("cat", listOf("cat video"), {}, {}, {}, history = emptyList())
        } }
        compose.onNode(hasSetTextAction()).assertIsFocused().performKeyInput {
            keyDown(Key.DirectionDown)
            keyUp(Key.DirectionDown)
        }
        compose.onNodeWithText("cat video").assertIsFocused()
    }

    @Test fun searchBlankImeActionDoesNotSubmitAndHardwareBackReturnsToItsOpener() {
        var visible by mutableStateOf(false)
        var submissions = 0
        compose.setContent { MaterialTheme {
            val opener = remember { FocusRequester() }
            val mode = LocalInputModeManager.current
            Button(onClick = { visible = true }, modifier = Modifier.focusRequester(opener)) { Text("打开搜索") }
            LaunchedEffect(Unit) { mode.requestInputMode(InputMode.Keyboard); opener.requestFocus() }
            if (visible) SearchDialog("   ", emptyList(), {}, { submissions++ }, { visible = false })
        } }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNode(hasSetTextAction()).assertIsFocused().performImeAction()
        compose.runOnIdle { assertEquals(0, submissions) }
        // First BACK may dismiss the software keyboard; the next closes the dialog.
        key(KeyEvent.KEYCODE_BACK)
        if (compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()) key(KeyEvent.KEYCODE_BACK)
        compose.onNodeWithText("打开搜索").assertIsFocused()
        compose.onNodeWithText("搜索视频").assertDoesNotExist()
    }

    @Test fun loginFocusAndImeSubmissionRespectLoadingAndDoNotResubmit() {
        var loading by mutableStateOf(false)
        val submissions = mutableListOf<String>()
        compose.setContent { MaterialTheme {
            val mode = LocalInputModeManager.current
            LaunchedEffect(Unit) { mode.requestInputMode(InputMode.Keyboard) }
            CookieLoginDialog(loading, null, { submissions += it; loading = true }, {})
        } }
        compose.onNode(hasSetTextAction()).assertIsFocused().performTextInput("sessionid=synthetic-remote")
        compose.onNode(hasSetTextAction()).performImeAction()
        compose.runOnIdle { assertEquals(listOf("sessionid=synthetic-remote"), submissions) }
        compose.onNodeWithText("验证中…").assertIsNotEnabled()
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(1, submissions.size) }
    }

    @Test fun cookieLoginDpadDownMovesFocusFromInputToLoginAlternatives() {
        compose.setContent { MaterialTheme {
            CookieLoginDialog(
                isLoading = false,
                error = null,
                onSubmit = {},
                onDismiss = {},
                onSwitchToWebQr = {},
                onSwitchToPairing = {},
            )
        } }
        compose.onNode(hasSetTextAction()).assertIsFocused().performKeyInput {
            keyDown(Key.DirectionDown)
            keyUp(Key.DirectionDown)
        }
        compose.onNodeWithText("切换网页直扫登录").assertIsFocused()
    }

    @Test fun modalKeepsActionsVisibleWhenShortOnHeight() {
        compose.setContent { MaterialTheme {
            TvModalDialog(
                title = "播放设置",
                onDismissRequest = {},
                modifier = Modifier.heightIn(max = 220.dp),
                dismissButton = { TvActionButton("取消", onClick = {}) },
                confirmButton = { TvActionButton("保存", onClick = {}) },
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 400.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    repeat(12) { Text("设置项 $it") }
                }
            }
        } }
        compose.onNodeWithText("取消").assertIsDisplayed()
        compose.onNodeWithText("保存").assertIsDisplayed()
    }

    @Test fun settingsOpenOnSelectedQualityAndRemoteChangeRemainsDraftUntilSave() {
        var saved: PlaybackSettings? = null
        compose.setContent { MaterialTheme {
            val mode = LocalInputModeManager.current
            LaunchedEffect(Unit) { mode.requestInputMode(InputMode.Keyboard) }
            PlaybackSettingsDialog(PlaybackSettings(quality = com.github.mytv.dv.domain.playback.VideoQuality.P720), { saved = it }, {})
        } }
        compose.onNodeWithText("720P").assertIsFocused()
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithText("1080P").assertIsFocused()
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithText("1080P").assertIsSelected()
        compose.runOnIdle { assertNull(saved) }
        // Walk the right edge down through the scrollable form to the action row.
        repeat(35) {
            if (compose.onAllNodes((hasText("保存") or hasText("取消")) and isFocused()).fetchSemanticsNodes().isEmpty()) key(KeyEvent.KEYCODE_DPAD_DOWN)
        }
        if (compose.onAllNodes(hasText("取消") and isFocused()).fetchSemanticsNodes().isNotEmpty()) key(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithText("保存").assertIsFocused()
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(com.github.mytv.dv.domain.playback.VideoQuality.P1080, saved?.quality) }
    }

    @Test fun allSettingsLabelsRemainUnclippedAtConfiguredFontScale() {
        val expectedScale = InstrumentationRegistry.getArguments().getString("expectedFontScale")?.toFloat() ?: 1f
        compose.setContent { MaterialTheme {
            PlaybackSettingsDialog(PlaybackSettings(), {}, {})
        } }
        for (label in listOf("自动", "480P", "720P", "1080P", "0.5×", "0.75×", "1.0×", "1.25×", "不透明度 100%")) {
            val node = compose.onNodeWithText(label).performScrollTo()
            node.assertIsDisplayed()
            val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            node.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertTrue("$label must have a measured label", layouts.isNotEmpty())
            layouts.forEach { layout ->
                assertEquals("System font scale must reach the dialog label", expectedScale, layout.layoutInput.density.fontScale, 0.01f)
                for (line in 0 until layout.lineCount) {
                    assertFalse("$label ellipsized", layout.isLineEllipsized(line))
                    assertTrue("$label right=${layout.getLineRight(line)} width=${layout.size.width}", layout.getLineRight(line) <= layout.size.width + 1f)
                    assertTrue("$label bottom=${layout.getLineBottom(line)} height=${layout.size.height}", layout.getLineBottom(line) <= layout.size.height + 1f)
                }
            }
        }
    }

    private fun key(code: Int) {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(code)
        compose.waitForIdle()
    }
}
