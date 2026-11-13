package com.github.mytv.dv

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.mytv.dv.domain.model.*
import com.github.mytv.dv.domain.pagination.PaginatedListState
import com.github.mytv.dv.feature.browser.*
import com.github.mytv.dv.feature.library.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GridReturnFocusTest {
    @get:Rule val compose = createComposeRule()

    @Test fun discoveryRestoresScrolledCardAfterPlayerCloses() = verifyReturnFocus(false)
    @Test fun libraryRestoresScrolledCardAfterPlayerCloses() = verifyReturnFocus(true)

    private fun verifyReturnFocus(isLibrary: Boolean) {
        var isPlaying by mutableStateOf(false)
        val user = UserProfile("u", "s", "测试")
        val state = BrowserUiState(currentUser = user, viewedUser = user,
            videos = PaginatedListState(items = (0..39).map { VideoItem(videoId = "v$it", description = "视频 $it") }, hasMore = false))
        compose.setContent { MaterialTheme {
            val savedScreens = rememberSaveableStateHolder()
            if (isPlaying) Button(onClick = { isPlaying = false }) { Text("返回列表") }
            else savedScreens.SaveableStateProvider("list") {
                if (isLibrary) LibraryScreen(state, {}, { isPlaying = true }, {}, {}, {}, {}, {}, {})
                else DiscoveryScreen(state, {}, {}, { isPlaying = true }, {}, {}, {})
            }
        } }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(30)
        compose.onNodeWithText("视频 30").performClick()
        compose.onNodeWithText("返回列表").performClick()
        compose.onNodeWithText("视频 30").assertIsDisplayed().assertIsFocused()
    }
}
