package com.github.mytv.dv

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.semantics.SemanticsActions
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.mytv.dv.domain.model.*
import com.github.mytv.dv.domain.pagination.PaginatedListState
import com.github.mytv.dv.feature.browser.*
import com.github.mytv.dv.feature.player.VideoDetailDialog
import com.github.mytv.dv.feature.settings.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class DiscoveryScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun searchSuggestionSubmitsItsKeyword() {
        var keyword: String? = null
        compose.setContent { MaterialTheme {
            SearchDialog("test", listOf("测试建议"), {}, { keyword = it }, {})
        } }
        compose.onNodeWithText("测试建议").performClick()
        assertEquals("测试建议", keyword)
    }

    @Test fun recommendedCardAcceptsRemoteConfirmationAndLoadsMore() {
        var selected: String? = null
        var pages = 0
        val item = VideoItem(videoId = "recommendation", description = "推荐测试视频")
        compose.setContent { MaterialTheme {
            DiscoveryScreen(BrowserUiState(videos = PaginatedListState(items = listOf(item))), {}, {},
                { selected = it.videoId }, {}, { pages++ }, {})
        } }
        val card = compose.onNodeWithText("推荐测试视频")
        card.performSemanticsAction(SemanticsActions.RequestFocus)
        card.performKeyInput { keyDown(Key.DirectionCenter); keyUp(Key.DirectionCenter) }
        compose.runOnIdle { assertEquals("recommendation", selected) }
        compose.onNodeWithText("加载更多").performScrollTo().performClick()
        assertEquals(1, pages)
    }

    @Test fun liveCardOpensTheSelectedRoom() {
        var roomId: String? = null
        val room = LiveRoom("live1", "测试直播", emptyList(), "123", null, emptyMap(), emptyMap(), 2)
        compose.setContent { MaterialTheme {
            DiscoveryScreen(BrowserUiState(section = BrowserSection.LIVE, liveRooms = listOf(room)), {}, {}, {},
                { roomId = it.roomId }, {}, {})
        } }
        compose.onNodeWithText("直播中").assertIsDisplayed()
        compose.onNodeWithText("123 在线").assertIsDisplayed()
        compose.onNodeWithText("测试直播").performClick()
        assertEquals("live1", roomId)
        compose.onNodeWithText("加载更多").assertDoesNotExist()
    }

    @Test fun playbackSpeedIsSavedOnlyAfterConfirmation() {
        var saved: PlaybackSettings? = null
        compose.setContent { MaterialTheme { PlaybackSettingsDialog(PlaybackSettings(), { saved = it }, {}) } }
        compose.onNodeWithText("1.5×").performScrollTo().performClick()
        compose.onNodeWithText("10 条").performScrollTo().performClick()
        assertNull(saved)
        compose.onNodeWithText("保存").performClick()
        assertEquals(1.5f, saved!!.playbackSpeed)
        assertEquals(10, saved!!.preloadCount)
    }

    @Test fun sparseViewportAutoPaginatesOncePerWatermarkWithoutInfiniteLoop() {
        var autoLoadCalls = 0
        var uiState by mutableStateOf(
            BrowserUiState(
                pageEntryId = 1L,
                videos = PaginatedListState(
                    items = listOf(
                        VideoItem(videoId = "v1", description = "首屏视频 1"),
                        VideoItem(videoId = "v2", description = "首屏视频 2"),
                    ),
                    nextCursor = 1L,
                    hasMore = true,
                ),
            ),
        )
        compose.setContent {
            MaterialTheme {
                DiscoveryScreen(uiState, {}, {}, {}, {}, { autoLoadCalls++ }, {})
            }
        }
        compose.waitUntil(3_000) { autoLoadCalls == 1 }
        compose.runOnIdle {
            // Identical watermark (pageEntryId=1, count=2, nextCursor=1) must not re-trigger.
            assertEquals(1, autoLoadCalls)
            uiState = uiState.copy(
                videos = PaginatedListState(
                    items = (1..4).map { VideoItem(videoId = "v$it", description = "首屏视频 $it") },
                    nextCursor = 2L,
                    hasMore = true,
                ),
            )
        }
        compose.waitUntil(3_000) { autoLoadCalls == 2 }
        compose.runOnIdle { assertEquals(2, autoLoadCalls) }
    }

    @Test fun detailDialogOpensTheAuthorProfile() {
        var userId: String? = null
        val author = UserProfile("author1", "secure1", "测试作者")
        compose.setContent { MaterialTheme {
            VideoDetailDialog(VideoItem(videoId = "v1", description = "视频描述", author = author), false, null,
                {}, { userId = it.userId }, {})
        } }
        compose.onNodeWithText("查看 测试作者 的作品").performClick()
        assertEquals("author1", userId)
    }
}
