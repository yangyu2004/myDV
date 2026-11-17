package com.github.mytv.dv

import android.content.Context
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.mytv.dv.domain.search.SearchHistoryRepository
import com.github.mytv.dv.domain.settings.ThemeMode
import com.github.mytv.dv.feature.browser.SearchDialog
import com.github.mytv.dv.feature.search.PreferencesSearchHistoryStore
import com.github.mytv.dv.feature.settings.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsAndHistoryTest {
    @get:Rule val compose = createComposeRule()

    @Test fun appearanceDraftIsDiscardedOnCancel() {
        var saves = 0
        var visible by mutableStateOf(true)
        compose.setContent { MaterialTheme {
            if (visible) PlaybackSettingsDialog(PlaybackSettings(), { saves++ }, { visible = false },
                AppearanceSettings(themeMode = ThemeMode.SYSTEM), { saves++ })
        } }
        compose.onNodeWithText("暗色").performScrollTo().performClick()
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithText("主题模式").assertDoesNotExist()
        assertEquals(0, saves)
    }

    @Test fun settingsSaveCommitsAppearanceAndPortraitFilterTogether() {
        var playback: PlaybackSettings? = null
        var appearance: AppearanceSettings? = null
        compose.setContent { MaterialTheme {
            PlaybackSettingsDialog(PlaybackSettings(), { playback = it }, {},
                AppearanceSettings(themeMode = ThemeMode.SYSTEM), { appearance = it })
        } }
        compose.onNodeWithContentDescription("推荐流过滤竖屏视频")
            .performScrollTo().performClick()
        compose.onNodeWithText("播放页相关设置").performScrollTo().assertExists()
        compose.onNodeWithContentDescription("播放页右上角显示当前时间")
            .performScrollTo().performClick()
        compose.onNodeWithText("暗色").performScrollTo().performClick()
        assertNull(playback)
        assertNull(appearance)
        compose.onNodeWithText("保存").performClick()
        assertTrue(playback!!.shouldHidePortraitVideos)
        assertFalse(playback!!.showPlayerClock)
        assertEquals(ThemeMode.DARK, appearance!!.themeMode)
    }

    @Test fun explicitThemeChangesTheMaterialPalette() {
        var settings by mutableStateOf(AppearanceSettings())
        var background: Color? = null
        compose.setContent { ApplicationTheme(settings) {
            val color = MaterialTheme.colorScheme.background
            SideEffect { background = color }
        } }
        compose.runOnIdle {
            assertEquals(CinemaDarkColorScheme.background, background)
            settings = settings.copy(themeMode = ThemeMode.LIGHT, isDynamicColorEnabled = false)
        }
        compose.runOnIdle {
            assertEquals(CinemaLightColorScheme.background, background)
            assertNotEquals(CinemaDarkColorScheme.background, background)
            settings = settings.copy(themeMode = ThemeMode.DARK)
        }
        compose.runOnIdle { assertEquals(CinemaDarkColorScheme.background, background) }
    }

    @Test fun historyRowsSupportSearchDeleteAndClear() {
        var history by mutableStateOf(listOf("旅行", "科技"))
        var searched: String? = null
        compose.setContent { MaterialTheme {
            SearchDialog("", emptyList(), {}, { searched = it }, {}, history = history,
                onRemoveHistory = { query -> history = history.filterNot { it == query } },
                onClearHistory = { history = emptyList() })
        } }
        compose.onNodeWithText("旅行").performScrollTo().performClick()
        assertEquals("旅行", searched)
        compose.onNodeWithText("删除 旅行").performScrollTo().performClick()
        compose.onNodeWithText("旅行").assertDoesNotExist()
        compose.onNodeWithText("科技").assertExists()
        compose.onNodeWithText("清空历史").performScrollTo().performClick()
        compose.onNodeWithText("科技").assertDoesNotExist()
    }

    @Test fun preferencesRestoreSettingsAndHistoryThroughNewStoreInstances() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appearanceStore = AppearanceSettingsStore(context)
        val playbackStore = PlaybackSettingsStore(context)
        val historyStore = PreferencesSearchHistoryStore(context)
        val oldAppearance = appearanceStore.read()
        val oldPlayback = playbackStore.read()
        val oldHistory = historyStore.readQueries()
        try {
            val appearance = AppearanceSettings(ThemeMode.DARK, false)
            val playback = PlaybackSettings(shouldHidePortraitVideos = true)
            appearanceStore.save(appearance)
            playbackStore.save(playback)
            historyStore.writeQueries(emptyList())
            SearchHistoryRepository(historyStore).recordSearch("本机历史测试")
            assertEquals(appearance, AppearanceSettingsStore(context).read())
            assertEquals(playback, PlaybackSettingsStore(context).read())
            val restored = SearchHistoryRepository(PreferencesSearchHistoryStore(context))
            restored.load()
            assertEquals(listOf("本机历史测试"), restored.queries.value)
        } finally {
            appearanceStore.save(oldAppearance)
            playbackStore.save(oldPlayback)
            historyStore.writeQueries(oldHistory)
        }
    }
}
