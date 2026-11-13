package com.github.mytv.dv.testing

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.view.View
import android.view.ViewGroup
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.github.mytv.dv.app.MainActivity
import com.github.mytv.dv.app.MyDvApplication
import com.github.mytv.dv.data.ApplicationServices
import com.github.mytv.dv.feature.browser.BrowserViewModel
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference

/** Opt-in host verification only. Private run-as files; no exported command or release counterpart. */
@UnstableApi
class ProcessEntryApplication : MyDvApplication() {
    private var activityReference = WeakReference<MainActivity>(null)
    private var receivedSavedState = false
    private var observer: FileObserver? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val configuration by lazy { File(filesDir, "formal-entry-endpoint.txt").takeIf { it.exists() }?.readText()?.trim() }

    override fun onCreate() {
        super.onCreate()
        if (configuration == null) return
        registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, state: Bundle?) {
                if (activity is MainActivity) {
                    activityReference = WeakReference(activity)
                    receivedSavedState = state != null
                }
            }
            override fun onActivityDestroyed(activity: Activity) {
                if (activityReference.get() === activity) activityReference.clear()
            }
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
        })
        @Suppress("DEPRECATION")
        observer = object : FileObserver(filesDir.path, CLOSE_WRITE) {
            override fun onEvent(event: Int, path: String?) {
                if (path == "formal-entry-observe.request") mainHandler.post { writeObservation() }
            }
        }.also { it.startWatching() }
    }

    override fun createServices(): ApplicationServices {
        val configuredEndpoint = configuration ?: return super.createServices()
        val endpoint = configuredEndpoint.toHttpUrl()
        require(endpoint.scheme == "http" && endpoint.host == "127.0.0.1" &&
            endpoint.encodedPath == "/" && endpoint.query == null && endpoint.fragment == null &&
            endpoint.username.isEmpty() && endpoint.password.isEmpty())
        val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .addInterceptor { chain ->
                val original = chain.request()
                if (original.url.scheme != "https" || original.url.host !in setOf("www.douyin.com", "ttwid.bytedance.com")) {
                    throw IOException("Unexpected synthetic request destination")
                }
                val local = endpoint.newBuilder().encodedPath(original.url.encodedPath).encodedQuery(original.url.encodedQuery).build()
                // Preserve the authoritative response URL for normal Cookie path/domain processing.
                chain.proceed(original.newBuilder().url(local).build()).newBuilder().request(original).build()
            }
            .addNetworkInterceptor { chain ->
                if (chain.request().url.host != "127.0.0.1" || chain.request().url.port != endpoint.port) {
                    throw IOException("Synthetic transport cannot access external services")
                }
                chain.proceed(chain.request())
            }.build()
        return ApplicationServices(client)
    }

    private fun writeObservation() {
        val activity = activityReference.get() ?: return
        val model = try {
            ViewModelProvider(activity, object : ViewModelProvider.Factory {
                override fun <T : ViewModel> create(modelClass: Class<T>): T = throw ModelNotReadyException()
            })[BrowserViewModel::class.java]
        } catch (_: ModelNotReadyException) {
            return // Observation must never create or replace the production ViewModel.
        }
        val state = model.state.value
        val player = findPlayer(activity.window.decorView)
        val observation = JSONObject().apply {
            put("observationId", File(filesDir, "formal-entry-observe.request").readText().trim())
            put("pid", Process.myPid())
            put("savedState", receivedSavedState)
            put("touchMode", activity.window.decorView.isInTouchMode)
            put("activityWindowFocused", activity.window.decorView.hasWindowFocus())
            put("account", state.currentUser?.userId.orEmpty())
            put("section", state.section.name)
            put("pageId", state.pageEntryId)
            put("author", state.viewedUser?.userId.orEmpty())
            put("previous", state.hasPreviousPage)
            put("restoreError", state.restorationError.orEmpty())
            put("detailVisible", state.isDetailVisible)
            put("video", state.playingVideoId.orEmpty())
            put("items", state.videos.items.size)
            put("position", player?.currentPosition ?: -1)
            put("shouldPlay", player?.playWhenReady ?: false)
            put("playerState", player?.playbackState ?: -1)
            put("decodedFrames", player?.videoDecoderCounters?.renderedOutputBufferCount ?: 0)
        }
        val temporary = File(filesDir, "formal-entry-observation.tmp")
        temporary.writeText(observation.toString())
        check(temporary.renameTo(File(filesDir, "formal-entry-observation.json")))
    }

    private fun findPlayer(view: View): ExoPlayer? {
        if (view is PlayerView) return view.player as? ExoPlayer
        if (view is ViewGroup) for (index in 0 until view.childCount) findPlayer(view.getChildAt(index))?.let { return it }
        return null
    }

    private class ModelNotReadyException : Exception()
}
