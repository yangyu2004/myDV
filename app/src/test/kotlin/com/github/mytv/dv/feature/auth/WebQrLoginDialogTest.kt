package com.github.mytv.dv.feature.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebQrLoginDialogTest {

    @Test
    fun parseChromiumMajorVersionAccuratelyIdentifiesTargetDevices() {
        // Coocaa 3H352_C10 / Hi3751V350 TV projector (Android 9 API 28)
        assertEquals(
            66,
            parseChromiumMajorVersion(
                "Mozilla/5.0 (Linux; Android 9; 3H352_C10 Build/PPR1.180610.011; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/66.0.3359.158 Mobile Safari/537.36"
            )
        )
        // Modern Chrome
        assertEquals(
            126,
            parseChromiumMajorVersion(
                "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.6478.122 Mobile Safari/537.36"
            )
        )
        // Chromium build
        assertEquals(
            75,
            parseChromiumMajorVersion("Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chromium/75.0.3770.100 Safari/537.36")
        )
        // Raw version strings
        assertEquals(66, parseChromiumMajorVersion("66.0.3359.158"))
        assertEquals(80, parseChromiumMajorVersion("80.0.3987.163"))
        // Invalid / null
        assertNull(parseChromiumMajorVersion(null))
        assertNull(parseChromiumMajorVersion(""))
        assertNull(parseChromiumMajorVersion("   "))
        assertNull(parseChromiumMajorVersion("unknown-browser-without-version"))
    }

    @Test
    fun isLegacyChromiumVersionCorrectlyClassifiesChrome66AsLegacy() {
        assertTrue(isLegacyChromiumVersion(66))
        assertTrue(isLegacyChromiumVersion(79))
        assertFalse(isLegacyChromiumVersion(80))
        assertFalse(isLegacyChromiumVersion(126))
        assertTrue(isLegacyChromiumVersion(null))
    }

    @Test
    fun qrProbeRejectsContentRichPagesWithoutQrLoginUi() {
        assertTrue(hasQrLoginUiFromProbe("1"))
        assertFalse(hasQrLoginUiFromProbe("0"))
        assertFalse(hasQrLoginUiFromProbe(""))
    }

    @Test
    fun resolveCompatibilityBannerTextProvidesAccurateFeedback() {
        val missingText = resolveCompatibilityBannerText(
            isWebViewMissing = true,
            isLegacyWebView = false,
            chromiumMajor = null,
            hasLoadError = false
        )
        assertTrue(missingText.contains("未安装系统 WebView"))

        val legacyText66 = resolveCompatibilityBannerText(
            isWebViewMissing = false,
            isLegacyWebView = true,
            chromiumMajor = 66,
            hasLoadError = false
        )
        assertTrue(legacyText66.contains("Chrome 66 < 80"))
        assertTrue(legacyText66.contains("局域网扫码推 Cookie"))

        val legacyTextUnknown = resolveCompatibilityBannerText(
            isWebViewMissing = false,
            isLegacyWebView = true,
            chromiumMajor = null,
            hasLoadError = false
        )
        assertTrue(legacyTextUnknown.contains("内核较旧"))
        assertFalse(legacyTextUnknown.contains("null"))

        val loadErrorText = resolveCompatibilityBannerText(
            isWebViewMissing = false,
            isLegacyWebView = false,
            chromiumMajor = 126,
            hasLoadError = true
        )
        assertTrue(loadErrorText.contains("页面加载异常或响应超时"))
    }

    @Test
    fun sanitizeJsLogMessageMasksSensitiveCookiesWithoutPlaintextLeakage() {
        val rawErrorWithSession = "Uncaught Error: sessionid=0123456789abcdef; ttwid=valid at bundle.js:42"
        val sanitizedSession = sanitizeJsLogMessage(rawErrorWithSession)
        assertFalse(sanitizedSession.contains("0123456789abcdef"))
        assertTrue(sanitizedSession.contains("sessionid=***"))
        assertTrue(sanitizedSession.contains("ttwid=valid"))

        val rawWithSessionSs = "Network request failed: url=https://sso.douyin.com/token?sessionid_ss=sso_secret_9988&app=1"
        val sanitizedSs = sanitizeJsLogMessage(rawWithSessionSs)
        assertFalse(sanitizedSs.contains("sso_secret_9988"))
        assertTrue(sanitizedSs.contains("sessionid_ss=***"))

        val rawWithCsrfAndGuard = "cookie dump: passport_csrf_token=csrf_secret; sid_guard=guard_val; user=guest"
        val sanitizedCsrf = sanitizeJsLogMessage(rawWithCsrfAndGuard)
        assertFalse(sanitizedCsrf.contains("csrf_secret"))
        assertFalse(sanitizedCsrf.contains("guard_val"))
        assertTrue(sanitizedCsrf.contains("passport_csrf_token=***"))
        assertTrue(sanitizedCsrf.contains("sid_guard=***"))

        val innocentLog = "React mounting root node successfully"
        assertEquals(innocentLog, sanitizeJsLogMessage(innocentLog))
        assertEquals("", sanitizeJsLogMessage(""))
    }

    @Test
    fun sanitizeJsLogMessageAdversarialCases() {
        // Multiple mixed cookies in a single exception log
        val complexLog = """
            Error: failed to fetch profile:
            Cookie: sessionid=secret1; path=/; domain=.douyin.com
            Cookie: sessionid_ss=secret2; secure; httponly
            Cookie: passport_csrf_token=csrf_val;
            Cookie: sid_tt=sid_val;
            Cookie: uid_tt=uid_val;
            Cookie: odin_tt=odin_val;
            Payload: {"error":"auth_expired","token":"normal_data"}
        """.trimIndent()

        val sanitized = sanitizeJsLogMessage(complexLog)
        assertFalse("Secret1 leaked", sanitized.contains("secret1"))
        assertFalse("Secret2 leaked", sanitized.contains("secret2"))
        assertFalse("csrf_val leaked", sanitized.contains("csrf_val"))
        assertFalse("sid_val leaked", sanitized.contains("sid_val"))
        assertFalse("uid_val leaked", sanitized.contains("uid_val"))
        assertFalse("odin_val leaked", sanitized.contains("odin_val"))
        assertTrue(sanitized.contains("sessionid=***"))
        assertTrue(sanitized.contains("sessionid_ss=***"))
        assertTrue(sanitized.contains("passport_csrf_token=***"))
        assertTrue(sanitized.contains("sid_tt=***"))
        assertTrue(sanitized.contains("uid_tt=***"))
        assertTrue(sanitized.contains("odin_tt=***"))
        assertTrue(sanitized.contains("normal_data"))
    }

    @Test
    fun sanitizeJsLogMessageHandlesQuotedJsonAndWhitespaceVariants() {
        // Quoted cookies (RFC 6265)
        val quoted = "Set-Cookie: sessionid=\"quoted_secret_999\"; Path=/"
        val sanitizedQuoted = sanitizeJsLogMessage(quoted)
        assertFalse(sanitizedQuoted.contains("quoted_secret_999"))
        assertTrue(sanitizedQuoted.contains("sessionid=***"))

        // JSON format
        val json = """{"sessionid": "json_secret_888", "sid_ucp_sso": "ucp_secret_777"}"""
        val sanitizedJson = sanitizeJsLogMessage(json)
        assertFalse(sanitizedJson.contains("json_secret_888"))
        assertFalse(sanitizedJson.contains("ucp_secret_777"))
        assertTrue(sanitizedJson.contains("sessionid:***"))
        assertTrue(sanitizedJson.contains("sid_ucp_sso:***"))

        // Whitespace around '='
        val spaced = "passport_csrf_token = spaced_token_555"
        val sanitizedSpaced = sanitizeJsLogMessage(spaced)
        assertFalse(sanitizedSpaced.contains("spaced_token_555"))
        assertTrue(sanitizedSpaced.contains("passport_csrf_token=***"))
    }

    @Test
    fun parseChromiumMajorVersionAdversarialInputs() {
        // Overflow integer
        assertNull(parseChromiumMajorVersion("Mozilla/5.0 Chrome/9999999999999999999999999999.0 Mobile"))
        // Missing digits after Chrome/
        assertNull(parseChromiumMajorVersion("Chrome/"))
        assertNull(parseChromiumMajorVersion("Chrome/.0"))
        // Zero version
        assertEquals(0, parseChromiumMajorVersion("Chrome/0.1234.56"))
        // Non-standard trailing text
        assertEquals(53, parseChromiumMajorVersion("Version/4.0 Chrome/53.0.2785.143 Mobile Safari/537.36 (custom build)"))
    }

    @Test
    fun globalThisShimScriptContainsNecessaryFallbackStatements() {
        assertTrue(GLOBAL_THIS_SHIM_JS.contains("window.globalThis = window;"))
        assertTrue(GLOBAL_THIS_SHIM_JS.contains("window.globalThis.globalThis = window;"))
        assertTrue(GLOBAL_THIS_SHIM_JS.contains("typeof globalThis === 'undefined'"))
    }

    @Test
    fun extractAuthenticatedDouyinCookieIntegrity() {
        val cookie = extractAuthenticatedDouyinCookie(
            "ttwid=1%7Cabc; passport_csrf_token=csrf_main",
            "passport_csrf_token=csrf_sso; sessionid_ss=real_sso_token; sid_tt=sid_123"
        )
        assertNotNull(cookie)
        assertEquals("real_sso_token", cookie!!.getValue("sessionid_ss"))
        assertEquals("1%7Cabc", cookie.getValue("ttwid"))
        assertEquals("sid_123", cookie.getValue("sid_tt"))

        assertNull(
            extractAuthenticatedDouyinCookie(
                "ttwid=1%7Cabc; sessionid=deleted"
            )
        )
    }

    @Test
    fun nativeFallbackReplacesBlankWhiteWebViewUnlessUserForcesCompatAttempt() {
        assertTrue(
            shouldShowWebQrNativeFallback(
                isWebViewMissing = false,
                isLegacyWebView = true,
                hasLoadError = false,
                forceCompatAttempt = false,
            ),
        )
        assertFalse(
            shouldShowWebQrNativeFallback(
                isWebViewMissing = false,
                isLegacyWebView = true,
                hasLoadError = false,
                forceCompatAttempt = true,
            ),
        )
        assertTrue(
            shouldShowWebQrNativeFallback(
                isWebViewMissing = true,
                isLegacyWebView = false,
                hasLoadError = false,
                forceCompatAttempt = true,
            ),
        )
        assertTrue(
            shouldShowWebQrNativeFallback(
                isWebViewMissing = false,
                isLegacyWebView = false,
                hasLoadError = true,
                forceCompatAttempt = false,
            ),
        )
        assertFalse(
            shouldShowWebQrNativeFallback(
                isWebViewMissing = false,
                isLegacyWebView = false,
                hasLoadError = false,
                forceCompatAttempt = false,
            ),
        )
    }

    @Test
    fun allowedDouyinSsoNavigationUrlEnforcesHttpsAndTrustedHosts() {
        assertTrue(isAllowedDouyinSsoNavigationUrl("https://sso.douyin.com/"))
        assertTrue(isAllowedDouyinSsoNavigationUrl("https://www.douyin.com/passport/web/login"))
        assertTrue(isAllowedDouyinSsoNavigationUrl("https://lf-webcast.bytednsdoc.com/script.js"))

        assertFalse(isAllowedDouyinSsoNavigationUrl("http://sso.douyin.com/"))
        assertFalse(isAllowedDouyinSsoNavigationUrl("snssdk1128://webview?url=https://sso.douyin.com"))
        assertFalse(isAllowedDouyinSsoNavigationUrl("intent://douyin.com/#Intent;end"))
        assertFalse(isAllowedDouyinSsoNavigationUrl("file:///data/local/tmp/leak.html"))
        assertFalse(isAllowedDouyinSsoNavigationUrl("https://evil.example/sso.douyin.com"))
        assertFalse(isAllowedDouyinSsoNavigationUrl("https://attacker@sso.douyin.com/"))
        assertFalse(isAllowedDouyinSsoNavigationUrl(null))
    }

    @Test
    fun sanitizeJsLogSourceUrlStripsSensitiveQueryAndFragment() {
        assertEquals(
            "https://sso.douyin.com/login",
            sanitizeJsLogSourceUrl("https://sso.douyin.com/login?token=secret123#frag=abc"),
        )
        assertEquals("[redacted]", sanitizeJsLogSourceUrl("not a valid uri :::"))
    }
}
