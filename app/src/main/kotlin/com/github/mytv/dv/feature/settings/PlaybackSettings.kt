package com.github.mytv.dv.feature.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.github.mytv.dv.BuildConfig
import com.github.mytv.dv.domain.danmaku.DanmakuFontSize
import com.github.mytv.dv.domain.danmaku.DanmakuSettings
import com.github.mytv.dv.domain.danmaku.DanmakuSpeed
import com.github.mytv.dv.domain.playback.DecoderStrategy
import com.github.mytv.dv.domain.playback.VideoQuality
import com.github.mytv.dv.domain.settings.BrowseMode

data class PlaybackSettings(
    val quality: VideoQuality = DEFAULT_VIDEO_QUALITY,
    val preloadCount: Int = DEFAULT_PRELOAD_COUNT,
    val playbackSpeed: Float = 1f,
    val shouldHidePortraitVideos: Boolean = false,
    val danmaku: DanmakuSettings = DanmakuSettings(),
    val decoderStrategy: DecoderStrategy = DEFAULT_DECODER_STRATEGY,
    val browseMode: BrowseMode = DEFAULT_BROWSE_MODE,
    val showPlayerClock: Boolean = DEFAULT_SHOW_PLAYER_CLOCK,
) {
    init {
        require(preloadCount in SUPPORTED_PRELOAD_COUNTS)
        require(playbackSpeed in SUPPORTED_SPEEDS)
    }

    companion object {
        val SUPPORTED_PRELOAD_COUNTS = listOf(1, 3, 5, 10)
        val SUPPORTED_SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f)

        val DEFAULT_VIDEO_QUALITY: VideoQuality = resolveEnumDefault(
            BuildConfig.DEFAULT_VIDEO_QUALITY,
            VideoQuality.entries,
            VideoQuality.AUTO,
        )
        val DEFAULT_PRELOAD_COUNT: Int = BuildConfig.DEFAULT_PRELOAD_COUNT
            .takeIf { it in SUPPORTED_PRELOAD_COUNTS } ?: 5
        val DEFAULT_DECODER_STRATEGY: DecoderStrategy = resolveEnumDefault(
            BuildConfig.DEFAULT_DECODER_STRATEGY,
            DecoderStrategy.entries,
            DecoderStrategy.H264_FIRST,
        )
        val DEFAULT_BROWSE_MODE: BrowseMode = resolveEnumDefault(
            BuildConfig.DEFAULT_BROWSE_MODE,
            BrowseMode.entries,
            BrowseMode.DIRECT_FEED,
        )
        val DEFAULT_SHOW_PLAYER_CLOCK: Boolean = BuildConfig.DEFAULT_SHOW_PLAYER_CLOCK

        internal fun <T : Enum<T>> resolveEnumDefault(raw: String, entries: Iterable<T>, fallback: T): T =
            entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: fallback
    }
}

class PlaybackSettingsStore internal constructor(
    private val preferencesProvider: () -> SharedPreferences,
) {
    constructor(context: Context) : this(
        preferencesProvider = {
            val appContext = context.applicationContext ?: context
            appContext.getSharedPreferences("playback", Context.MODE_PRIVATE)
        },
    )

    private val preferences by lazy(preferencesProvider)

    fun read(): PlaybackSettings = runCatching {
        val prefs = preferences
        PlaybackSettings(
            danmaku = DanmakuSettings(
                isEnabled = runCatching { prefs.getBoolean("danmakuEnabled", true) }.getOrDefault(true),
                opacity = runCatching { prefs.getFloat("danmakuOpacity", 1f) }.getOrDefault(1f)
                    .takeIf { it in DanmakuSettings.OPACITIES } ?: 1f,
                areaFraction = runCatching { prefs.getFloat("danmakuArea", 1f) }.getOrDefault(1f)
                    .takeIf { it in DanmakuSettings.AREAS } ?: 1f,
                fontSize = runCatching { prefs.getString("danmakuFont", "MEDIUM") }.getOrNull()
                    ?.let { name -> DanmakuFontSize.entries.firstOrNull { it.name == name } } ?: DanmakuFontSize.MEDIUM,
                speed = runCatching { prefs.getString("danmakuSpeed", "NORMAL") }.getOrNull()
                    ?.let { name -> DanmakuSpeed.entries.firstOrNull { it.name == name } } ?: DanmakuSpeed.NORMAL,
            ),
            quality = runCatching { prefs.getString("quality", PlaybackSettings.DEFAULT_VIDEO_QUALITY.name) }.getOrNull()
                ?.let { name -> VideoQuality.entries.firstOrNull { it.name == name } }
                ?: PlaybackSettings.DEFAULT_VIDEO_QUALITY,
            preloadCount = runCatching { prefs.getInt("preloadCount", PlaybackSettings.DEFAULT_PRELOAD_COUNT) }
                .getOrDefault(PlaybackSettings.DEFAULT_PRELOAD_COUNT)
                .takeIf { it in PlaybackSettings.SUPPORTED_PRELOAD_COUNTS } ?: PlaybackSettings.DEFAULT_PRELOAD_COUNT,
            shouldHidePortraitVideos = runCatching { prefs.getBoolean("hidePortraitVideos", false) }.getOrDefault(false),
            playbackSpeed = runCatching { prefs.getFloat("playbackSpeed", 1f) }.getOrDefault(1f)
                .takeIf { it in PlaybackSettings.SUPPORTED_SPEEDS } ?: 1f,
            decoderStrategy = runCatching { prefs.getString("decoderStrategy", PlaybackSettings.DEFAULT_DECODER_STRATEGY.name) }.getOrNull()
                ?.let { name -> DecoderStrategy.entries.firstOrNull { it.name == name } }
                ?: PlaybackSettings.DEFAULT_DECODER_STRATEGY,
            browseMode = runCatching { prefs.getString("browseMode", PlaybackSettings.DEFAULT_BROWSE_MODE.name) }.getOrNull()
                ?.let { name -> BrowseMode.entries.firstOrNull { it.name == name } }
                ?: PlaybackSettings.DEFAULT_BROWSE_MODE,
            showPlayerClock = runCatching { prefs.getBoolean("showPlayerClock", PlaybackSettings.DEFAULT_SHOW_PLAYER_CLOCK) }
                .getOrDefault(PlaybackSettings.DEFAULT_SHOW_PLAYER_CLOCK),
        )
    }.getOrElse { PlaybackSettings() }

    fun save(settings: PlaybackSettings) {
        require(settings.preloadCount in PlaybackSettings.SUPPORTED_PRELOAD_COUNTS)
        runCatching {
            preferences.edit {
                putBoolean("danmakuEnabled", settings.danmaku.isEnabled)
                putFloat("danmakuOpacity", settings.danmaku.opacity)
                putFloat("danmakuArea", settings.danmaku.areaFraction)
                putString("danmakuFont", settings.danmaku.fontSize.name)
                putString("danmakuSpeed", settings.danmaku.speed.name)
                putString("quality", settings.quality.name)
                putInt("preloadCount", settings.preloadCount)
                putFloat("playbackSpeed", settings.playbackSpeed)
                putBoolean("hidePortraitVideos", settings.shouldHidePortraitVideos)
                putString("decoderStrategy", settings.decoderStrategy.name)
                putString("browseMode", settings.browseMode.name)
                putBoolean("showPlayerClock", settings.showPlayerClock)
            }
        }
    }
}
