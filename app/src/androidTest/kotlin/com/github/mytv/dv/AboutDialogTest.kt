package com.github.mytv.dv

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.mytv.dv.domain.update.ProjectLinks
import com.github.mytv.dv.domain.update.RepositoryRelease
import com.github.mytv.dv.feature.about.AboutDialog
import com.github.mytv.dv.feature.about.AboutUiState
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AboutDialogTest {
    @get:Rule val compose = createComposeRule()

    @Test fun versionAndProjectLinkAreShownBeforeAnyExplicitReleaseCheck() {
        var checks = 0
        var opened: String? = null
        var closed = false
        compose.setContent { MaterialTheme {
            AboutDialog("2.4.0", 240, AboutUiState(), { checks++ }, { opened = it }, { closed = true })
        } }
        compose.onNodeWithText("版本 2.4.0 (240)").assertIsDisplayed()
        compose.onNodeWithContentDescription("项目地址二维码").assertIsDisplayed()
        compose.onNodeWithText("打开项目主页").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(ProjectLinks.PROJECT_URL, opened); assertEquals(0, checks) }
        compose.onNodeWithText("检查发布").performClick()
        compose.runOnIdle { assertEquals(1, checks) }
        compose.onNodeWithText("关闭").performClick()
        compose.runOnIdle { assertTrue(closed) }
    }

    @Test fun checkingErrorEmptyAndReleaseStatesRemainDistinct() {
        var state by mutableStateOf(AboutUiState(isChecking = true))
        var opened: String? = null
        val releaseUrl = "https://github.com/yangyu2004/myDV/releases/tag/v1.0.5-mod2"
        compose.setContent { MaterialTheme { AboutDialog("2.4.0", 240, state, {}, { opened = it }, {}) } }
        compose.onNodeWithText("检查发布").assertIsNotEnabled()
        compose.runOnIdle { state = AboutUiState(error = "无法读取发布信息，请重试") }
        compose.onNodeWithText("无法读取发布信息，请重试").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("检查发布").assertIsEnabled()
        compose.runOnIdle { state = AboutUiState(hasChecked = true) }
        compose.onNodeWithText("仓库暂无正式发布").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { state = AboutUiState(hasChecked = true, release = RepositoryRelease("v1.0.5-mod2", "历史发布", "说明", releaseUrl)) }
        compose.onNodeWithText("仓库最新发布：v1.0.5-mod2").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("发布页二维码").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("查看发布与下载").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(releaseUrl, opened) }
        compose.onNodeWithText("当前已是最新版本").assertDoesNotExist()
    }
}
