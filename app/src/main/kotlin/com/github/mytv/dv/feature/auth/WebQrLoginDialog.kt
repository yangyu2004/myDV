package com.github.mytv.dv.feature.auth

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import com.github.mytv.dv.BuildConfig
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
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.github.mytv.dv.auth.SessionCookie
import com.github.mytv.dv.feature.common.TvActionButton
import com.github.mytv.dv.feature.common.TvCinemaTokens
import com.github.mytv.dv.feature.common.TvModalDialog
import com.github.mytv.dv.network.WebClientProfile
import kotlinx.coroutines.delay

private const val TAG = "WebQrLoginDialog"
private const val DOUYIN_SSO_URL = "https://sso.douyin.com/"
private const val DOUYIN_MAIN_URL = "https://www.douyin.com"
private const val COOKIE_POLL_INTERVAL_MS = 800L
internal const val MIN_RECOMMENDED_CHROMIUM_MAJOR = 80
private const val PAGE_LOAD_WATCHDOG_MS = 15_000L
private const val DOM_PROBE_DELAY_MS = 2_500L
private const val MIN_MEANINGFUL_TEXT_LENGTH = 8

internal const val GLOBAL_THIS_SHIM_JS = """
    (function() {
        try {
            if (typeof globalThis === 'undefined' || typeof window.globalThis === 'undefined') {
                window.globalThis = window;
                window.globalThis.globalThis = window;
            }
        } catch (e) {
            window.globalThis = window;
            window.globalThis.globalThis = window;
        }
    })();
"""

/**
 * Returns "<mediaElementCount>:<bodyTextLength>". A loaded SSO page that yields
 * "0:0" (or near-zero text) has not actually rendered anything — its modern JS
 * failed on an old kernel and the QR will never appear.
 */
private val SSO_DOM_PROBE_JS = """
    (function(){
        var b=document.body;
        if(!b)return'0:0';
        var media=b.querySelectorAll('img,svg,canvas,video,iframe').length;
        var text=(b.innerText||'').replace(/\s+/g,'').length;
        return media+':'+text;
    })()
""".trimIndent()

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WebQrLoginDialog(
    onCookie: (SessionCookie) -> Unit,
    onSwitchToLanPairing: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val primaryFocus = remember { FocusRequester() }
    val currentOnCookie by rememberUpdatedState(onCookie)
    val currentOnDismiss by rememberUpdatedState(onDismiss)

    val chromiumMajor = remember(context) { detectSystemWebViewMajorVersion(context) }
    // Douyin's SSO page is a heavy SPA: any kernel we cannot identify (very old
    // WebViews whose UA lacks a Chrome/ token) or below the recommended floor is
    // treated as legacy so the LAN-pairing fallback stays visible instead of a
    // permanent white box.
    val isLegacyWebView = isLegacyChromiumVersion(chromiumMajor)

    var isPageLoading by remember { mutableStateOf(true) }
    var hasLoadError by remember { mutableStateOf(false) }
    var forceCompatAttempt by remember { mutableStateOf(false) }
    var isCookieReady by remember { mutableStateOf(false) }
    var hasSubmitted by remember { mutableStateOf(false) }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var pageFinishedTick by remember { mutableIntStateOf(0) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var isWebViewMissing by remember { mutableStateOf(false) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    val shouldShowNativeFallback = shouldShowWebQrNativeFallback(
        isWebViewMissing = isWebViewMissing,
        isLegacyWebView = isLegacyWebView,
        hasLoadError = hasLoadError,
        forceCompatAttempt = forceCompatAttempt,
    )
    // Show the top warning strip only while attempting to render the live WebView on a
    // legacy kernel; once the centered native fallback card replaces the WebView, avoid
    // duplicating the warning text and "局域网扫码推 Cookie" button.
    val showCompatibilityBanner =
        (isLegacyWebView || hasLoadError || isWebViewMissing) && !shouldShowNativeFallback

    fun releaseActiveWebView() {
        webViewRef?.let { view ->
            runCatching {
                view.stopLoading()
                view.loadUrl("about:blank")
                view.clearCache(true)
                view.clearHistory()
                view.clearFormData()
                view.removeAllViews()
                view.destroy()
            }
        }
        webViewRef = null
    }

    LaunchedEffect(showCompatibilityBanner, shouldShowNativeFallback) {
        withFrameNanos { runCatching { primaryFocus.requestFocus() } }
        delay(50L)
        runCatching { primaryFocus.requestFocus() }
    }

    LaunchedEffect(shouldShowNativeFallback) {
        if (shouldShowNativeFallback) {
            releaseActiveWebView()
        }
    }

    LaunchedEffect(Unit) {
        val manager = runCatching { CookieManager.getInstance() }.getOrNull()
        if (manager != null) {
            manager.setAcceptCookie(true)
            manager.removeAllCookies {
                // CookieManager callbacks are not guaranteed to fire on the main
                // thread; Compose state must be updated there to recompose reliably.
                mainHandler.post { isCookieReady = true }
            }
        } else {
            isWebViewMissing = true
        }
    }

    LaunchedEffect(isCookieReady, reloadNonce) {
        if (!isCookieReady || hasSubmitted) return@LaunchedEffect
        val manager = runCatching { CookieManager.getInstance() }.getOrNull() ?: return@LaunchedEffect
        while (!hasSubmitted) {
            val mainCookies = runCatching { manager.getCookie(DOUYIN_MAIN_URL) }.getOrNull()
            val ssoCookies = runCatching { manager.getCookie(DOUYIN_SSO_URL) }.getOrNull()
            val parsed = extractAuthenticatedDouyinCookie(mainCookies, ssoCookies)
            if (parsed != null) {
                hasSubmitted = true
                clearDouyinWebViewSessionData()
                currentOnCookie(parsed)
                currentOnDismiss()
                return@LaunchedEffect
            }
            delay(COOKIE_POLL_INTERVAL_MS)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            releaseActiveWebView()
            clearDouyinWebViewSessionData()
        }
    }

    // Watchdog: ancient WebViews often neither finish nor fail the load, leaving
    // the spinner running forever. Surface the fallback card after a hard cap.
    LaunchedEffect(isCookieReady, reloadNonce, shouldShowNativeFallback) {
        if (!isCookieReady || shouldShowNativeFallback || hasSubmitted) return@LaunchedEffect
        delay(PAGE_LOAD_WATCHDOG_MS)
        if (isPageLoading) {
            hasLoadError = true
            forceCompatAttempt = false
            webViewRef?.runCatching { stopLoading() }
        }
    }

    // Blank-page probe: the SSO shell can finish loading while its JS fails on an
    // old kernel, painting nothing but white. A finished page with zero media
    // elements and (near) zero text means the QR will never appear.
    LaunchedEffect(pageFinishedTick, shouldShowNativeFallback) {
        if (pageFinishedTick == 0 || shouldShowNativeFallback || hasSubmitted || hasLoadError) {
            return@LaunchedEffect
        }
        delay(DOM_PROBE_DELAY_MS)
        val view = webViewRef ?: return@LaunchedEffect
        view.evaluateJavascript(SSO_DOM_PROBE_JS) { raw ->
            if (hasSubmitted || hasLoadError) return@evaluateJavascript
            val probe = raw?.trim()?.removeSurrounding("\"").orEmpty()
            val mediaCount = probe.substringBefore(':').toIntOrNull() ?: 0
            val textLength = probe.substringAfter(':', "0").toIntOrNull() ?: 0
            if (mediaCount == 0 && textLength <= MIN_MEANINGFUL_TEXT_LENGTH) {
                hasLoadError = true
                forceCompatAttempt = false
            }
        }
    }

    TvModalDialog(
        title = "抖音网页扫码登录",
        subtitle = if (shouldShowNativeFallback) {
            "当前设备系统 WebView 内核过旧或不可用，建议使用局域网扫码推送会话"
        } else {
            "打开手机抖音 App「扫一扫」扫描下方官方二维码，确认后自动读取会话完成登录"
        },
        maxWidth = 720.dp,
        onDismissRequest = onDismiss,
        confirmButton = {
            TvActionButton(
                text = "刷新二维码",
                enabled = !isWebViewMissing,
                onClick = {
                    hasLoadError = false
                    isPageLoading = true
                    pageFinishedTick = 0
                    reloadNonce++
                    if (isLegacyWebView) {
                        forceCompatAttempt = true
                    }
                    webViewRef?.loadUrl(DOUYIN_SSO_URL)
                },
            )
        },
        dismissButton = {
            TvActionButton(
                text = "关闭",
                onClick = onDismiss,
                modifier = if (!showCompatibilityBanner && !shouldShowNativeFallback) {
                    Modifier.focusRequester(primaryFocus)
                } else {
                    Modifier
                },
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (showCompatibilityBanner) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (isDark) Color(0xFF2D1F18) else Color(0xFFFFF3E0),
                    border = BorderStroke(1.dp, Color(0xFFFFB74D).copy(alpha = 0.7f)),
                ) {
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = resolveCompatibilityBannerText(
                                isWebViewMissing = isWebViewMissing,
                                isLegacyWebView = isLegacyWebView,
                                chromiumMajor = chromiumMajor,
                                hasLoadError = hasLoadError,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isDark) Color(0xFFFFE0B2) else Color(0xFF5D4037),
                            modifier = Modifier.fillMaxWidth(0.72f),
                        )
                        TvActionButton(
                            text = "局域网扫码推 Cookie",
                            isPrimary = true,
                            onClick = {
                                onDismiss()
                                onSwitchToLanPairing()
                            },
                            modifier = Modifier.focusRequester(primaryFocus),
                        )
                    }
                }
            } else if (!shouldShowNativeFallback) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "扫码确认后无需任何手动复制，电视会自动完成登录并加密保存会话。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TvActionButton(
                        text = "改用局域网推 Cookie",
                        onClick = {
                            onDismiss()
                            onSwitchToLanPairing()
                        },
                    )
                }
            }

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(360.dp)
                    .clip(RoundedCornerShape(16.dp)),
                shape = RoundedCornerShape(16.dp),
                color = when {
                    shouldShowNativeFallback ->
                        if (isDark) TvCinemaTokens.DarkElevated else MaterialTheme.colorScheme.surfaceVariant
                    else -> Color.White
                },
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.65f)),
            ) {
                Box(Modifier.fillMaxSize()) {
                    if (shouldShowNativeFallback) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 28.dp, vertical = 24.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = when {
                                    isWebViewMissing -> "当前设备未安装系统 WebView 组件"
                                    isLegacyWebView -> {
                                        val versionLabel = chromiumMajor?.let { "Chrome $it" } ?: "未知版本"
                                        "系统内置 WebView 内核过旧（$versionLabel）"
                                    }
                                    else -> "抖音网页扫码页加载失败或超时"
                                },
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "推荐使用「局域网扫码推 Cookie」，用手机浏览器扫码或粘贴会话一键推送至电视；旧版 WebView 无法执行抖音官方页的新版脚本。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                TvActionButton(
                                    text = "局域网扫码推 Cookie（推荐）",
                                    isPrimary = true,
                                    onClick = {
                                        onDismiss()
                                        onSwitchToLanPairing()
                                    },
                                    modifier = Modifier.focusRequester(primaryFocus),
                                )
                                if (!isWebViewMissing) {
                                    TvActionButton(
                                        text = "仍尝试兼容加载",
                                        onClick = {
                                            hasLoadError = false
                                            isPageLoading = true
                                            pageFinishedTick = 0
                                            forceCompatAttempt = true
                                            reloadNonce++
                                        },
                                    )
                                }
                            }
                        }
                    } else if (isCookieReady) {
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { ctx ->
                                createConfiguredDouyinSsoWebView(
                                    context = ctx,
                                    onPageStarted = {
                                        isPageLoading = true
                                    },
                                    onPageFinished = {
                                        isPageLoading = false
                                        pageFinishedTick++
                                    },
                                    onMainFrameError = {
                                        isPageLoading = false
                                        hasLoadError = true
                                        forceCompatAttempt = false
                                    },
                                    onUnavailable = {
                                        isWebViewMissing = true
                                        isPageLoading = false
                                    },
                                ).also { created ->
                                    webViewRef = created
                                    created?.loadUrl(DOUYIN_SSO_URL)
                                } ?: android.view.View(ctx)
                            },
                            onRelease = { view ->
                                val webView = view as? WebView ?: return@AndroidView
                                runCatching {
                                    webView.stopLoading()
                                    webView.loadUrl("about:blank")
                                    webView.clearCache(true)
                                    webView.clearHistory()
                                    webView.clearFormData()
                                    webView.removeAllViews()
                                    webView.destroy()
                                }
                                if (webViewRef === webView) {
                                    webViewRef = null
                                }
                            },
                        )
                    }

                    if (isPageLoading && !shouldShowNativeFallback) {
                        Row(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(top = 12.dp)
                                .background(
                                    color = Color(0xCC12151E),
                                    shape = RoundedCornerShape(999.dp),
                                )
                                .padding(horizontal = 14.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = TvCinemaTokens.CoralRed,
                            )
                            Text(
                                text = "正在加载抖音官方扫码页…",
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White,
                                modifier = Modifier.clearAndSetSemantics {},
                            )
                        }
                    }
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Suppress("DEPRECATION")
private fun createConfiguredDouyinSsoWebView(
    context: Context,
    onPageStarted: () -> Unit,
    onPageFinished: () -> Unit,
    onMainFrameError: () -> Unit,
    onUnavailable: () -> Unit,
): WebView? {
    val webView = runCatching { WebView(context) }.getOrElse {
        onUnavailable()
        return null
    }
    return webView.apply {
        isFocusable = true
        isFocusableInTouchMode = true
        settings.apply {
            userAgentString = WebClientProfile.USER_AGENT
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            allowFileAccess = false
            allowContentAccess = false
            allowFileAccessFromFileURLs = false
            allowUniversalAccessFromFileURLs = false
            setGeolocationEnabled(false)
            useWideViewPort = true
            loadWithOverviewMode = true
            mediaPlaybackRequiresUserGesture = true
        }
        runCatching {
            val cookieManager = CookieManager.getInstance()
            cookieManager.setAcceptCookie(true)
            cookieManager.setAcceptThirdPartyCookies(this, true)
        }
        webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                if (BuildConfig.DEBUG && consoleMessage != null) {
                    val level = consoleMessage.messageLevel()
                    val raw = consoleMessage.message().orEmpty()
                    val sanitized = sanitizeJsLogMessage(raw)
                    val source = sanitizeJsLogSourceUrl(consoleMessage.sourceId().orEmpty())
                    val line = consoleMessage.lineNumber()
                    val logLine = "[WebView Console] $sanitized ($source:$line)"
                    when (level) {
                        ConsoleMessage.MessageLevel.ERROR -> Log.e(TAG, logLine)
                        ConsoleMessage.MessageLevel.WARNING -> Log.w(TAG, logLine)
                        else -> Log.d(TAG, logLine)
                    }
                }
                return true
            }
        }
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?,
            ): Boolean {
                val targetUrl = request?.url?.toString()
                return !isAllowedDouyinSsoNavigationUrl(targetUrl)
            }

            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                return !isAllowedDouyinSsoNavigationUrl(url)
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (isAllowedDouyinSsoNavigationUrl(url)) {
                    injectGlobalThisShim(view)
                }
                onPageStarted()
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                super.onPageCommitVisible(view, url)
                if (isAllowedDouyinSsoNavigationUrl(url)) {
                    injectGlobalThisShim(view)
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (isAllowedDouyinSsoNavigationUrl(url)) {
                    injectGlobalThisShim(view)
                }
                onPageFinished()
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?,
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true && isAllowedDouyinSsoNavigationUrl(request.url?.toString())) {
                    onMainFrameError()
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?,
            ) {
                super.onReceivedHttpError(view, request, errorResponse)
                if (
                    request?.isForMainFrame == true &&
                    isAllowedDouyinSsoNavigationUrl(request.url?.toString()) &&
                    (errorResponse?.statusCode ?: 0) >= 400
                ) {
                    onMainFrameError()
                }
            }
        }
    }
}

internal fun clearDouyinWebViewSessionData() {
    runCatching {
        val manager = CookieManager.getInstance()
        manager.removeAllCookies {
            runCatching { manager.flush() }
        }
        manager.removeSessionCookies(null)
        manager.flush()
    }
    runCatching {
        WebStorage.getInstance().deleteAllData()
    }
}

private val ALLOWED_SSO_HOST_SUFFIXES = listOf(
    "douyin.com",
    "bytedance.com",
    "snssdk.com",
    "amemv.com",
    "zijieapi.com",
    "bytednsdoc.com",
    "bytescm.com",
    "byteimg.com",
    "bytedance.net",
    "toutiao.com",
)

internal fun isAllowedDouyinSsoNavigationUrl(rawUrl: String?): Boolean {
    val trimmed = rawUrl?.trim().orEmpty()
    if (trimmed.isEmpty()) return false
    val uri = runCatching { java.net.URI(trimmed) }.getOrNull() ?: return false
    if (!uri.scheme.equals("https", ignoreCase = true)) return false
    if (!uri.userInfo.isNullOrEmpty()) return false
    val host = uri.host?.trimEnd('.')?.lowercase().orEmpty()
    if (host.isEmpty()) return false
    return ALLOWED_SSO_HOST_SUFFIXES.any { suffix ->
        host == suffix || host.endsWith(".$suffix")
    }
}

internal fun sanitizeJsLogSourceUrl(sourceUrl: String): String {
    if (sourceUrl.isBlank()) return sourceUrl
    val uri = runCatching { java.net.URI(sourceUrl.trim()) }.getOrNull() ?: return "[redacted]"
    val scheme = uri.scheme?.lowercase() ?: return "[redacted]"
    val host = uri.host ?: return "$scheme://[redacted]"
    val path = uri.rawPath.orEmpty()
    return "$scheme://$host$path"
}

private fun injectGlobalThisShim(view: WebView?) {
    runCatching {
        view?.evaluateJavascript(GLOBAL_THIS_SHIM_JS, null)
    }
}

private val SENSITIVE_COOKIE_REGEX = Regex(
    "(?i)(?:\\b|\\\\?[\"'])(sessionid(?:_ss)?|passport_csrf_token(?:_default)?|sid_guard|sid_tt|uid_tt(?:_ss)?|odin_tt|sid_ucp_sso|ssid_ucp_sso|sid_ucp_v1|ssid_ucp_v1)(?:\\\\?[\"'])?\\s*([=:])\\s*(?:\\\\?\"([^\"]*?)\\\\?\"|\\\\?'([^']*?)\\\\?'|([^;\\s&\"'>},]+))"
)

internal fun sanitizeJsLogMessage(message: String): String {
    if (message.isBlank()) return message
    return message.replace(SENSITIVE_COOKIE_REGEX) { match ->
        val key = match.groupValues[1]
        val sep = match.groupValues[2]
        "$key$sep***"
    }
}

internal fun isLegacyChromiumVersion(major: Int?): Boolean {
    return major == null || major < MIN_RECOMMENDED_CHROMIUM_MAJOR
}

internal fun shouldShowWebQrNativeFallback(
    isWebViewMissing: Boolean,
    isLegacyWebView: Boolean,
    hasLoadError: Boolean,
    forceCompatAttempt: Boolean,
): Boolean = isWebViewMissing || (!forceCompatAttempt && (isLegacyWebView || hasLoadError))

internal fun resolveCompatibilityBannerText(
    isWebViewMissing: Boolean,
    isLegacyWebView: Boolean,
    chromiumMajor: Int?,
    hasLoadError: Boolean,
): String {
    return when {
        isWebViewMissing ->
            "当前设备未安装系统 WebView 组件，请点击右侧使用『局域网扫码推 Cookie』登录"
        isLegacyWebView -> {
            val versionHint = if (chromiumMajor != null) " (Chrome $chromiumMajor < $MIN_RECOMMENDED_CHROMIUM_MAJOR)" else ""
            "当前电视系统内置 WebView 内核较旧$versionHint，若二维码未显示请改用右侧『局域网扫码推 Cookie』或升级系统 WebView"
        }
        hasLoadError ->
            "二维码页面加载异常或响应超时，若未显示二维码请改用右侧『局域网扫码推 Cookie』"
        else ->
            "当前电视系统内置 WebView 内核较旧，若二维码未显示请改用右侧『局域网扫码推 Cookie』"
    }
}

internal fun detectSystemWebViewMajorVersion(context: Context): Int? {
    val ua = runCatching { WebSettings.getDefaultUserAgent(context) }.getOrNull()
    return parseChromiumMajorVersion(ua)
}

private val CHROMIUM_MAJOR_REGEX = Regex("(?:Chrome|Chromium)/(\\d+)\\.")
private val VALID_COOKIE_NAME_REGEX = Regex("[A-Za-z0-9_!#$%&'*+.^`|~-]+")

internal fun parseChromiumMajorVersion(userAgentOrVersion: String?): Int? {
    if (userAgentOrVersion.isNullOrBlank()) return null
    CHROMIUM_MAJOR_REGEX.find(userAgentOrVersion)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let {
        return it
    }
    return userAgentOrVersion.substringBefore('.').trim().toIntOrNull()
}

internal fun extractAuthenticatedDouyinCookie(vararg rawCookieHeaders: String?): SessionCookie? {
    val merged = LinkedHashMap<String, String>()
    for (raw in rawCookieHeaders) {
        if (raw.isNullOrBlank()) continue
        for (segment in raw.split(';')) {
            val entry = segment.trim()
            if (entry.isEmpty()) continue
            val eqIndex = entry.indexOf('=')
            if (eqIndex <= 0) continue
            val name = entry.substring(0, eqIndex).trim()
            val value = entry.substring(eqIndex + 1).trim()
            if (!name.matches(VALID_COOKIE_NAME_REGEX)) continue
            if (value.any { ch -> ch.code < 32 || ch.code >= 127 || ch == ';' }) continue
            if (value.isNotEmpty() || name !in merged) {
                merged[name] = value
            }
        }
    }
    val sessionId = merged["sessionid"]?.takeIf { it.isNotBlank() && !it.equals("deleted", ignoreCase = true) }
    val sessionIdSs = merged["sessionid_ss"]?.takeIf { it.isNotBlank() && !it.equals("deleted", ignoreCase = true) }
    if (sessionId == null && sessionIdSs == null) return null

    val serialized = merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
    return runCatching { SessionCookie.parse(serialized) }.getOrNull()
}
