package com.github.mytv.dv.app

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import com.github.mytv.dv.BuildConfig
import com.github.mytv.dv.domain.settings.BrowseMode
import com.github.mytv.dv.playback.DecoderCapabilityChecker
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.util.UnstableApi
import com.github.mytv.dv.feature.about.AboutDialog
import com.github.mytv.dv.feature.about.AboutViewModel
import com.github.mytv.dv.feature.auth.CookieLoginDialog
import com.github.mytv.dv.feature.auth.CookiePairingDialog
import com.github.mytv.dv.feature.auth.CookiePairingViewModel
import com.github.mytv.dv.feature.auth.WebQrLoginDialog
import com.github.mytv.dv.feature.browser.BrowserContent
import com.github.mytv.dv.feature.browser.BrowserViewModel
import com.github.mytv.dv.feature.browser.SearchDialog
import com.github.mytv.dv.feature.common.TvActionButton
import com.github.mytv.dv.feature.common.TvCinemaTokens
import com.github.mytv.dv.feature.common.TvErrorBanner
import com.github.mytv.dv.feature.player.VideoDetailDialog
import com.github.mytv.dv.feature.settings.AppearanceSettingsStore
import com.github.mytv.dv.feature.settings.ApplicationTheme
import com.github.mytv.dv.feature.settings.PlaybackSettingsDialog
import com.github.mytv.dv.feature.settings.PlaybackSettingsStore

@UnstableApi
class MainActivity : ComponentActivity() {
    override fun onStop() {
        super.onStop()
        (application as? MyDvApplication)?.flushPendingRecommendationHistoryAsync()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val application = application as MyDvApplication
        val settingsStore = PlaybackSettingsStore(this)
        val appearanceStore = AppearanceSettingsStore(this)
        setContent {
            val model: BrowserViewModel = viewModel(factory = object : ViewModelProvider.Factory {
                override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                    require(modelClass.isAssignableFrom(BrowserViewModel::class.java))
                    @Suppress("UNCHECKED_CAST")
                    return BrowserViewModel(
                        application.sessions,
                        application.services.videos,
                        application.searchHistory,
                        extras.createSavedStateHandle(),
                        onSignOutCleanup = { application.clearUserFootprints() },
                        interactionStore = application.interactionState,
                        enableWriteInteractions = false,
                        recommendationHistory = application.recommendationHistory,
                        allowGuestMode = true,
                    ) as T
                }
            })
            val state by model.state.collectAsStateWithLifecycle()
            val about: AboutViewModel = viewModel(factory = object : ViewModelProvider.Factory {
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    require(modelClass.isAssignableFrom(AboutViewModel::class.java))
                    @Suppress("UNCHECKED_CAST")
                    return AboutViewModel(application.services.releases::fetchLatestRelease) as T
                }
            })
            val aboutState by about.state.collectAsStateWithLifecycle()
            var isAboutVisible by rememberSaveable { mutableStateOf(false) }
            val pairing: CookiePairingViewModel = viewModel()
            val pairingState by pairing.state.collectAsStateWithLifecycle()
            val lifecycle = LocalLifecycleOwner.current.lifecycle
            DisposableEffect(lifecycle, pairing) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_STOP && !isChangingConfigurations) {
                        pairing.close()
                    }
                }
                lifecycle.addObserver(observer)
                onDispose {
                    lifecycle.removeObserver(observer)
                    if (!isChangingConfigurations) {
                        pairing.close()
                    }
                }
            }
            // Keep unsubmitted manual Cookie dialog non-saveable across recreation so partial credentials are never retained.
            var isLoginVisible by remember { mutableStateOf(false) }
            var isWebQrVisible by remember { mutableStateOf(false) }
            var isSearchVisible by rememberSaveable { mutableStateOf(false) }
            var isSettingsVisible by rememberSaveable { mutableStateOf(false) }
            val packageInfo = remember { packageManager.getPackageInfo(packageName, 0) }
            val installedVersionCode = if (android.os.Build.VERSION.SDK_INT >= 28) packageInfo.longVersionCode else {
                @Suppress("DEPRECATION")
                packageInfo.versionCode.toLong()
            }
            var settings by remember { mutableStateOf(settingsStore.read()) }
            var appearance by remember { mutableStateOf(appearanceStore.read()) }
            var shouldOpenNavigationDrawer by remember { mutableStateOf(false) }
            var hasDanmakuError by remember(state.playingVideoId) { mutableStateOf(false) }
            var danmakuRetryTrigger by remember(state.playingVideoId) { mutableIntStateOf(0) }
            LaunchedEffect(settings.shouldHidePortraitVideos) { model.setHidePortraitVideos(settings.shouldHidePortraitVideos) }
            LaunchedEffect(settings.quality, settings.decoderStrategy) {
                model.setPreferredQuality(settings.quality)
                model.setDecoderPreferences(
                    settings.decoderStrategy,
                    DecoderCapabilityChecker.supportsHardwareHevc(),
                    DecoderCapabilityChecker.inspectHardwareVideoLimits(),
                )
            }
            LaunchedEffect(state.currentUser?.userId, state.isGuest) {
                if (state.currentUser != null && !state.isGuest) {
                    isLoginVisible = false
                    isWebQrVisible = false
                    pairing.close()
                }
            }
            LaunchedEffect(state.interactionError, state.playingVideoId, state.isDetailVisible) {
                val message = state.interactionError?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
                if (state.playingVideoId == null || state.isDetailVisible) {
                    Toast.makeText(this@MainActivity, message, Toast.LENGTH_SHORT).show()
                    model.dismissInteractionError()
                }
            }
            LaunchedEffect(state.noticeMessage) {
                val notice = state.noticeMessage?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
                Toast.makeText(this@MainActivity, notice, Toast.LENGTH_SHORT).show()
                model.dismissNotice()
            }
            LaunchedEffect(state.authenticationError, isLoginVisible, state.currentUser) {
                if (state.currentUser != null && !isLoginVisible) {
                    val errorMessage = state.authenticationError?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
                    Toast.makeText(this@MainActivity, errorMessage, Toast.LENGTH_SHORT).show()
                    model.dismissAuthenticationError()
                }
            }
            val openLoginDialog = {
                model.dismissAuthenticationError()
                isLoginVisible = true
            }
            ApplicationTheme(appearance) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    when {
                        state.currentUser == null -> {
                            if (state.isAuthenticating && state.authenticationError == null) {
                                GuestLaunchLoadingContent()
                            } else {
                                val loginButtonFocus = remember { FocusRequester() }
                                val shouldFocusWelcomeLogin =
                                    !state.isAuthenticating && !isLoginVisible && !isWebQrVisible && !pairingState.isVisible && !isAboutVisible
                                LaunchedEffect(shouldFocusWelcomeLogin) {
                                    if (shouldFocusWelcomeLogin) {
                                        withFrameNanos { runCatching { loginButtonFocus.requestFocus() } }
                                    }
                                }
                                WelcomeHeroContent(
                                    isAuthenticating = state.isAuthenticating,
                                    authenticationError = state.authenticationError,
                                    loginButtonFocus = loginButtonFocus,
                                    onOpenLogin = openLoginDialog,
                                    onStartPairing = { pairing.start { model.signIn(it.toRequestHeader()) } },
                                    onOpenWebQr = { isWebQrVisible = true },
                                    onRetrySaved = model::restoreSession,
                                    onClearSaved = model::signOut,
                                    onOpenAbout = { isAboutVisible = true },
                                )
                            }
                        }
                        else -> BrowserContent(
                            model,
                            state,
                            settings,
                            application.mediaCache,
                            onSettings = { isSettingsVisible = true },
                            onSearch = { isSearchVisible = true },
                            isExternalDialogVisible = isSettingsVisible || isSearchVisible || isLoginVisible || isWebQrVisible || pairingState.isVisible || isAboutVisible,
                            onExit = ::finish,
                            onAbout = { isAboutVisible = true },
                            onToggleBrowseMode = {
                                val nextMode = when (settings.browseMode) {
                                    BrowseMode.DIRECT_FEED -> BrowseMode.GRID_LIST
                                    BrowseMode.GRID_LIST -> BrowseMode.DIRECT_FEED
                                }
                                val updated = settings.copy(browseMode = nextMode)
                                settingsStore.save(updated)
                                settings = updated
                                Toast.makeText(
                                    this@MainActivity,
                                    when (nextMode) {
                                        BrowseMode.DIRECT_FEED -> "已切换为直刷模式（打开即播）"
                                        BrowseMode.GRID_LIST -> "已切换为多列片库模式"
                                    },
                                    Toast.LENGTH_SHORT,
                                ).show()
                            },
                            shouldOpenNavigationDrawer = shouldOpenNavigationDrawer,
                            onConsumeOpenNavigationDrawer = { shouldOpenNavigationDrawer = false },
                            onOpenLogin = openLoginDialog,
                            onStartPairing = { pairing.start { model.signIn(it.toRequestHeader()) } },
                            onOpenWebQr = { isWebQrVisible = true },
                            onRetrySavedSession = model::restoreSession,
                            externalDanmakuRetryTrigger = danmakuRetryTrigger,
                            onDanmakuErrorChanged = { hasDanmakuError = it },
                        )
                    }
                    if (isAboutVisible) AboutDialog(
                        packageInfo.versionName.orEmpty(),
                        installedVersionCode,
                        aboutState,
                        onCheck = about::checkForRelease,
                        onOpenLink = { url ->
                            try {
                                startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
                            } catch (_: ActivityNotFoundException) {
                                Toast.makeText(this, "没有可用浏览器，请使用手机扫描二维码", Toast.LENGTH_LONG).show()
                            }
                        },
                        onDismiss = { isAboutVisible = false; about.dismiss() },
                    )
                    if (pairingState.isVisible) CookiePairingDialog(
                        pairingState,
                        onRetry = { pairing.start { model.signIn(it.toRequestHeader()) } },
                        onDismiss = pairing::close,
                        onSwitchToWebQr = {
                            pairing.close()
                            isWebQrVisible = true
                        },
                    )
                    if (isLoginVisible) CookieLoginDialog(
                        state.isAuthenticating,
                        state.authenticationError,
                        model::signIn,
                        onDismiss = { isLoginVisible = false },
                        onSwitchToWebQr = {
                            isLoginVisible = false
                            isWebQrVisible = true
                        },
                        onSwitchToPairing = {
                            isLoginVisible = false
                            pairing.start { model.signIn(it.toRequestHeader()) }
                        },
                    )
                    if (isWebQrVisible) WebQrLoginDialog(
                        onCookie = { cookie -> model.signIn(cookie.toRequestHeader()) },
                        onSwitchToLanPairing = {
                            isWebQrVisible = false
                            pairing.start { model.signIn(it.toRequestHeader()) }
                        },
                        onDismiss = { isWebQrVisible = false },
                    )
                    if (state.isDetailVisible) {
                        val fallbackPlayingVideo = state.videos.items.firstOrNull { it.videoId == state.playingVideoId }
                        VideoDetailDialog(
                            video = state.videoDetail ?: fallbackPlayingVideo,
                            isLoading = state.isLoadingDetail,
                            error = state.detailError,
                            onRetry = model::showVideoDetail,
                            onAuthor = model::openUser,
                            onDismiss = model::closeVideoDetail,
                            currentUserId = state.currentUser?.userId,
                            onOpenNavigation = { shouldOpenNavigationDrawer = true },
                            onSettings = { isSettingsVisible = true },
                            hasDanmakuError = hasDanmakuError,
                            onRetryDanmaku = { danmakuRetryTrigger++ },
                        )
                    }
                    if (isSearchVisible) SearchDialog(
                        state.searchQuery,
                        state.suggestions,
                        model::updateSearchSuggestions,
                        onSearch = { model.dismissSearchSuggestions(); model.search(it); isSearchVisible = false },
                        onDismiss = { model.dismissSearchSuggestions(); isSearchVisible = false },
                        history = state.searchHistory,
                        historyError = state.searchHistoryError,
                        onRemoveHistory = model::removeSearchHistory,
                        onClearHistory = model::clearSearchHistory,
                    )
                    if (isSettingsVisible) PlaybackSettingsDialog(
                        settings,
                        onSave = {
                            settingsStore.save(it)
                            settings = it
                            isSettingsVisible = false
                        },
                        onDismiss = { isSettingsVisible = false },
                        appearance = appearance,
                        onAppearanceSave = {
                            appearanceStore.save(it)
                            appearance = it
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun GuestLaunchLoadingContent() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(34.dp),
                color = TvCinemaTokens.CoralRed,
                strokeWidth = 3.dp,
            )
            Text(
                text = "正在进入影院模式…",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WelcomeHeroContent(
    isAuthenticating: Boolean,
    authenticationError: String?,
    loginButtonFocus: FocusRequester,
    onOpenLogin: () -> Unit,
    onStartPairing: () -> Unit,
    onOpenWebQr: () -> Unit,
    onRetrySaved: () -> Unit,
    onClearSaved: () -> Unit,
    onOpenAbout: () -> Unit,
) {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.linearGradient(
                    listOf(
                        TvCinemaTokens.CoralRed.copy(alpha = if (isDark) 0.08f else 0.04f),
                        MaterialTheme.colorScheme.background,
                        TvCinemaTokens.IceCyan.copy(alpha = if (isDark) 0.06f else 0.03f),
                    ),
                ),
            )
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .widthIn(max = 580.dp),
            shape = RoundedCornerShape(28.dp),
            color = if (isDark) TvCinemaTokens.DarkCard else MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            shadowElevation = 18.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .background(
                            Brush.horizontalGradient(
                                listOf(TvCinemaTokens.CoralRed, TvCinemaTokens.IceCyan),
                            ),
                        ),
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 32.dp, vertical = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = BuildConfig.APP_LABEL,
                                style = MaterialTheme.typography.displaySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.primaryContainer,
                                modifier = Modifier.clearAndSetSemantics {},
                            ) {
                                Text(
                                    text = "大屏影院版",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                )
                            }
                        }
                        TvActionButton(
                            text = "关于",
                            onClick = onOpenAbout,
                        )
                    }

                    Text(
                        text = "登录后查看作品、喜欢、收藏、关注与观看历史",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    FlowRow(
                        modifier = Modifier.clearAndSetSemantics {},
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf("大屏高清视界", "弹幕与关注直播", "本机 Keystore 加密会话").forEach { tag ->
                            Surface(
                                shape = CircleShape,
                                color = if (isDark) TvCinemaTokens.DarkElevated else MaterialTheme.colorScheme.surfaceVariant,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)),
                            ) {
                                Text(
                                    text = tag,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                                )
                            }
                        }
                    }

                    if (isAuthenticating) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(22.dp),
                                strokeWidth = 2.5.dp,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = "正在验证会话…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.clearAndSetSemantics {},
                            )
                        }
                    }

                    authenticationError?.let { TvErrorBanner(it) }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        TvActionButton(
                            text = "登录",
                            isPrimary = true,
                            enabled = !isAuthenticating,
                            onClick = onOpenLogin,
                            modifier = Modifier.focusRequester(loginButtonFocus),
                        )
                        TvActionButton(
                            text = "手机扫码登录",
                            enabled = !isAuthenticating,
                            onClick = onStartPairing,
                        )
                        TvActionButton(
                            text = "网页直扫登录",
                            enabled = !isAuthenticating,
                            onClick = onOpenWebQr,
                        )
                    }

                    if (authenticationError != null) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            TvActionButton(
                                text = "重试已保存的登录",
                                enabled = !isAuthenticating,
                                onClick = onRetrySaved,
                            )
                            TvActionButton(
                                text = "清除本机登录信息",
                                isDanger = true,
                                enabled = !isAuthenticating,
                                onClick = onClearSaved,
                            )
                        }
                    }
                }
            }
        }
    }
}
