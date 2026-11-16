package com.github.mytv.dv.testing

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Process
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.github.mytv.dv.auth.SessionCookie
import com.github.mytv.dv.auth.SessionRepository
import com.github.mytv.dv.auth.SessionStorageException
import com.github.mytv.dv.auth.SessionStore
import com.github.mytv.dv.data.VideoRepository
import com.github.mytv.dv.domain.danmaku.DanmakuSettings
import com.github.mytv.dv.domain.settings.BrowseMode
import com.github.mytv.dv.feature.browser.BrowserContent
import com.github.mytv.dv.feature.browser.BrowserViewModel
import com.github.mytv.dv.feature.player.VideoDetailDialog
import com.github.mytv.dv.feature.settings.PlaybackSettings
import com.github.mytv.dv.network.DouyinApiClient
import com.github.mytv.dv.network.DouyinRequestFactory
import com.github.mytv.dv.network.RequestSigner
import com.github.mytv.dv.network.SignedRequestExecutor
import com.github.mytv.dv.playback.MediaCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.json.JSONObject
import java.io.File

/**
 * Debug-only, non-exported synthetic local server host.
 * Completely isolated from production [com.github.mytv.dv.auth.EncryptedSessionStore]
 * and production `video-media` cache directory.
 */
@UnstableApi
class ProcessRestorationActivity : ComponentActivity() {
    private lateinit var model: BrowserViewModel
    private lateinit var client: OkHttpClient
    private lateinit var cache: MediaCache
    private var receivedSavedState = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        receivedSavedState = savedInstanceState != null
        val endpoint = requireNotNull(intent.getStringExtra("endpoint")).toHttpUrl()
        require(endpoint.scheme == "http" && endpoint.host == "127.0.0.1")
        client = OkHttpClient()
        cache = MediaCache(this, File(cacheDir, TEST_CACHE_DIR_NAME))
        val videos = VideoRepository(
            DouyinApiClient(
                DouyinRequestFactory(RequestSigner { _, _ -> "synthetic" }, endpoint),
                SignedRequestExecutor(client),
            ),
        )
        val sessions = SessionRepository(SyntheticTestSessionStore(applicationContext), fetchCurrentUser = videos::fetchCurrentUser)
        setContent {
            model = viewModel(factory = object : ViewModelProvider.Factory {
                override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                    require(modelClass.isAssignableFrom(BrowserViewModel::class.java))
                    @Suppress("UNCHECKED_CAST")
                    return BrowserViewModel(sessions, videos, savedState = extras.createSavedStateHandle()) as T
                }
            })
            val state by model.state.collectAsStateWithLifecycle()
            MaterialTheme {
                // Match MainActivity: do not mount account content before authentication.
                if (state.currentUser != null) {
                    BrowserContent(
                        model,
                        state,
                        PlaybackSettings(
                            preloadCount = 1,
                            danmaku = DanmakuSettings(isEnabled = false),
                            browseMode = BrowseMode.GRID_LIST,
                        ),
                        cache,
                        {},
                        {},
                        onExit = ::finish,
                    )
                    if (state.isDetailVisible) {
                        VideoDetailDialog(
                            state.videoDetail,
                            state.isLoadingDetail,
                            state.detailError,
                            model::showVideoDetail,
                            model::openUser,
                            model::closeVideoDetail,
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (!::model.isInitialized) return
        when (intent.getStringExtra("command")) {
            "login" -> model.signIn(SYNTHETIC_COOKIE)
            "search" -> model.search("process restoration")
            "pause" -> findPlayer(window.decorView)?.apply { pause(); seekTo(4_000) }
            "author" -> model.state.value.videos.items.firstOrNull { it.videoId == model.state.value.playingVideoId }?.author?.let(model::openUser)
            "retry" -> model.retryPageRestoration()
            "observe" -> writeObservation()
        }
    }

    private fun writeObservation() {
        val state = model.state.value
        val player = findPlayer(window.decorView)
        val observation = JSONObject().apply {
            put("pid", Process.myPid())
            put("savedState", receivedSavedState)
            put("touchMode", window.decorView.isInTouchMode)
            put("account", state.currentUser?.userId ?: "")
            put("section", state.section.name)
            put("query", state.searchQuery)
            put("pageId", state.pageEntryId)
            put("author", state.viewedUser?.userId ?: "")
            put("previous", state.hasPreviousPage)
            put("restoring", state.isRestoringPage)
            put("restoreError", state.restorationError ?: "")
            put("video", state.playingVideoId ?: "")
            put("items", state.videos.items.size)
            put("position", player?.currentPosition ?: -1)
            put("shouldPlay", player?.playWhenReady ?: false)
            put("playerState", player?.playbackState ?: -1)
            put("decodedFrames", player?.videoDecoderCounters?.renderedOutputBufferCount ?: 0)
        }
        File(filesDir, "process-restoration-observation.json").writeText(observation.toString())
    }

    private fun findPlayer(view: View): ExoPlayer? {
        if (view is PlayerView) return view.player as? ExoPlayer
        if (view is ViewGroup) for (index in 0 until view.childCount) findPlayer(view.getChildAt(index))?.let { return it }
        return null
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::client.isInitialized) {
            client.dispatcher.cancelAll()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
        if (::cache.isInitialized) cache.close()
    }

    /**
     * Stores only a synthetic boolean marker in an isolated test preference file;
     * never reads or touches real credentials.
     */
    @SuppressLint("UseKtx")
    private class SyntheticTestSessionStore(context: Context) : SessionStore {
        private val preferences by lazy {
            context.applicationContext.getSharedPreferences("process_restoration_synthetic_only", Context.MODE_PRIVATE)
        }

        override suspend fun readCookie(): SessionCookie? = withContext(Dispatchers.IO) {
            if (preferences.getBoolean("active", false)) SessionCookie.parse(SYNTHETIC_COOKIE) else null
        }

        override suspend fun writeCookie(cookie: SessionCookie) = withContext(Dispatchers.IO) {
            if (!preferences.edit().putBoolean("active", true).commit()) throw SessionStorageException()
        }

        override suspend fun clearCookie() = withContext(Dispatchers.IO) {
            if (!preferences.edit().remove("active").commit()) throw SessionStorageException()
        }
    }

    private companion object {
        const val TEST_CACHE_DIR_NAME = "process-restoration-test-cache"
        const val SYNTHETIC_COOKIE = "sessionid=synthetic-process-restoration"
    }
}
