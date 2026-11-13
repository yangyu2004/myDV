package com.github.mytv.dv

import com.github.mytv.dv.feature.browser.BrowserUiState

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.mytv.dv.auth.EncryptedSessionStore
import com.github.mytv.dv.auth.SessionCookie
import com.github.mytv.dv.domain.model.UserProfile
import com.github.mytv.dv.domain.model.VideoItem
import com.github.mytv.dv.domain.pagination.PaginatedListState
import com.github.mytv.dv.feature.auth.CookieLoginDialog
import com.github.mytv.dv.feature.library.*
import com.github.mytv.dv.network.LegacyRequestSigner
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class RebuildSmokeTest {
    @get:Rule val compose = createComposeRule()

    @Test fun loginButtonIsDisabledUntilCookieIsProvided() {
        var submitted: String? = null
        compose.setContent { MaterialTheme { CookieLoginDialog(false, null, { submitted = it }, {}) } }
        compose.onNodeWithText("登录").assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performTextInput("sessionid=synthetic-test")
        compose.onNodeWithText("登录").performClick()
        assertEquals("sessionid=synthetic-test", submitted)
    }

    @Test fun tvEnterActivatesFocusedVideoAndTabsHaveBusinessLabels() {
        val user = UserProfile("test-user", "test-sec", "测试账号")
        val video = VideoItem(videoId = "test-video", description = "测试视频")
        var playedId: String? = null
        compose.setContent { MaterialTheme {
            LibraryScreen(BrowserUiState(currentUser = user, viewedUser = user,
                videos = PaginatedListState(items = listOf(video), hasMore = false)),
                onSelectTab = {}, onPlay = { playedId = it.videoId }, onUser = {}, onReturn = {},
                onNext = {}, onRefresh = {}, onSettings = {}, onSignOut = {})
        } }
        listOf("作品", "喜欢", "收藏", "关注", "历史").forEach { compose.onNodeWithText(it).assertIsDisplayed() }
        val card = compose.onNodeWithText("测试视频")
        card.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus)
        card.performKeyInput { keyDown(Key.DirectionCenter); keyUp(Key.DirectionCenter) }
        compose.runOnIdle { assertEquals("test-video", playedId) }
    }

    @Test fun keystorePersistsCiphertextAndClearsSession() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = EncryptedSessionStore(context)
        store.clearCookie()
        try {
            store.writeCookie(SessionCookie.parse("sessionid=synthetic-storage-check"))
            assertEquals("synthetic-storage-check", store.readCookie()!!.getValue("sessionid"))
            val persisted = context.getSharedPreferences("session", android.content.Context.MODE_PRIVATE).getString("cookie", "")!!
            assertFalse(persisted.contains("synthetic-storage-check"))
        } finally { store.clearCookie() }
        assertNull(store.readCookie())
    }

    @Test fun requestSignatureRunsOnAndroidRuntime() {
        val signer = LegacyRequestSigner({ 1700000000000L }, { 1234 }, { 5 })
        assertEquals("E7mhBm0fDDVp6D6g56KLfY3q6XmVYmQI0SVkMD2fMaDOqL39HMYh9exoIBGvXY8jwG/-IeEjy4hbT3ohrQ2y0Hwf9W0L/25ksDSkKl5Q5xSSs1X9eghgJ04qmkt5SMx2RvB-rOXmqhZHKRbp09oHmhK4b1dzFgf3qJLzRD==",
            signer.sign("GET", linkedMapOf("keyword" to "中文 A+B", "msToken" to "")))
    }
}
