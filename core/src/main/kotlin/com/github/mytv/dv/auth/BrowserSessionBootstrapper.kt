package com.github.mytv.dv.auth

import com.github.mytv.dv.network.*
import kotlinx.serialization.json.*
import okhttp3.Cookie
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.util.UUID

/** Reconstructs o5/a0's browser bootstrap without executing website scripts. */
class BrowserSessionBootstrapper(
    private val transport: HttpTransport,
    private val landingUrl: HttpUrl = "https://www.douyin.com/?recommend=1".toHttpUrl(),
    private val registrationUrl: HttpUrl = "https://ttwid.bytedance.com/ttwid/union/register/".toHttpUrl(),
    private val createFingerprint: () -> String = { "verify_" + UUID.randomUUID().toString().replace('-', '_') },
    private val currentTimeMillis: () -> Long = System::currentTimeMillis,
    private val msTokenClient: MsTokenClient? = null,
) {
    suspend fun prepareCookie(original: SessionCookie): SessionCookie {
        if (original.isEmpty) throw ApiException.LoginRequired()
        return bootstrapCookie(original)
    }

    /** Bootstraps a visitor cookie (`s_v_web_id`, `ttwid`, `msToken`, `webId`) without an account login cookie. */
    suspend fun prepareGuestCookie(original: SessionCookie = SessionCookie.EMPTY): SessionCookie =
        bootstrapCookie(original)

    private suspend fun bootstrapCookie(original: SessionCookie): SessionCookie {
        var cookie = original
        if (cookie.getValue("s_v_web_id").isNullOrBlank()) cookie = cookie.withValue("s_v_web_id", createFingerprint())
        if (cookie.getValue("ttwid").isNullOrBlank()) {
            // Registration is best-effort, matching the legacy fallback to the landing page.
            try { cookie = cookie.withValue("ttwid", registerBrowser()) } catch (_: ApiException) { /* Landing response may supply ttwid. */ }
        }
        var target = landingUrl
        val responseCookieNames = mutableSetOf<String>()
        repeat(MAX_REDIRECTS + 1) { attempt ->
            val request = Request.Builder().url(target)
                .header("User-Agent", WebClientProfile.USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", WebClientProfile.ACCEPT_LANGUAGE)
                .header("Sec-CH-UA", WebClientProfile.SEC_CH_UA)
                .header("Sec-CH-UA-Mobile", WebClientProfile.SEC_CH_UA_MOBILE)
                .header("Sec-CH-UA-Platform", WebClientProfile.SEC_CH_UA_PLATFORM)
                .header("Sec-Fetch-Dest", "document")
                .header("Sec-Fetch-Mode", "navigate")
                .header("Sec-Fetch-Site", if (attempt == 0) "none" else "same-origin")
                .header("Sec-Fetch-User", "?1")
                .header("Upgrade-Insecure-Requests", "1")
                .header("Cookie", cookie.toRequestHeader())
                .build()
            val page = transport.execute(request) { response ->
                val updated = mergeResponseCookies(cookie, response, responseCookieNames)
                if (response.code in REDIRECT_CODES) {
                    val redirect = response.header("Location")?.let(target::resolve) ?: throw ApiException.InvalidResponse()
                    if (!hasSameOrigin(landingUrl, redirect) || attempt == MAX_REDIRECTS) throw ApiException.InvalidResponse()
                    LandingPage(updated, redirect)
                } else {
                    if (!response.isSuccessful) throw ApiException.Http(response.code)
                    LandingPage(extractIdentifiers(updated, HttpTransport.readBody(response), responseCookieNames), null)
                }
            }
            cookie = page.cookie
            val nextTarget = page.redirect
            if (nextTarget == null) {
                return completeMsTokenIfNeeded(cookie, responseCookieNames)
            }
            target = nextTarget
        }
        throw ApiException.InvalidResponse()
    }

    private suspend fun completeMsTokenIfNeeded(
        cookie: SessionCookie,
        responseCookieNames: Set<String>,
    ): SessionCookie {
        val reporter = msTokenClient ?: return cookie
        if ("msToken" in responseCookieNames) return cookie
        val existing = cookie.getValue("msToken")
        val resolved = if (existing.isNullOrBlank()) {
            reporter.fetchOrGenerate()
        } else {
            // Only replace an existing msToken if mssdk actually returns a live token; never overwrite with random fallback.
            reporter.fetchLiveMsToken() ?: return cookie
        }
        return runCatching { cookie.withValue("msToken", resolved) }.getOrElse { cookie }
    }

    private suspend fun registerBrowser(): String {
        val request = Request.Builder().url(registrationUrl)
            .header("User-Agent", WebClientProfile.USER_AGENT)
            .header("Accept", "application/json, text/plain, */*")
            .header("Accept-Language", WebClientProfile.ACCEPT_LANGUAGE)
            .header("Sec-CH-UA", WebClientProfile.SEC_CH_UA)
            .header("Sec-CH-UA-Mobile", WebClientProfile.SEC_CH_UA_MOBILE)
            .header("Sec-CH-UA-Platform", WebClientProfile.SEC_CH_UA_PLATFORM)
            .header("Sec-Fetch-Dest", "empty")
            .header("Sec-Fetch-Mode", "cors")
            .header("Sec-Fetch-Site", "cross-site")
            .header("Origin", "https://www.douyin.com")
            .header("Referer", "https://www.douyin.com/")
            .post(REGISTRATION_BODY.toRequestBody("application/json; charset=utf-8".toMediaType())).build()
        return transport.execute(request) { response ->
            if (!response.isSuccessful) throw ApiException.Http(response.code)
            val headerToken = Cookie.parseAll(registrationUrl, response.headers)
                .firstOrNull { it.name == "ttwid" && it.value.isNotBlank() && it.expiresAt > currentTimeMillis() }?.value
            headerToken ?: run {
                val body = Json.parseToJsonElement(HttpTransport.readBody(response, 256 * 1024)) as? JsonObject
                    ?: throw ApiException.InvalidResponse()
                (body["ttwid"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
                    ?: throw ApiException.InvalidResponse()
            }
        }
    }

    private fun mergeResponseCookies(
        cookie: SessionCookie,
        response: Response,
        responseCookieNames: MutableSet<String>,
    ): SessionCookie =
        Cookie.parseAll(response.request.url, response.headers).fold(cookie) { current, received ->
            if (!received.matches(response.request.url)) current
            else runCatching {
                val updated = if (received.expiresAt <= currentTimeMillis()) {
                    current.withoutValue(received.name)
                } else {
                    current.withValue(received.name, received.value)
                }
                responseCookieNames.add(received.name)
                updated
            }.getOrElse { current }
        }

    private fun extractIdentifiers(cookie: SessionCookie, html: String, responseCookieNames: Set<String>): SessionCookie {
        var result = cookie
        for (name in listOf("msToken", "odin_tt")) {
            // A page snapshot must not resurrect a token explicitly cleared along this redirect chain.
            if (name !in responseCookieNames && result.getValue(name).isNullOrBlank()) {
                findJsonString(html, name)?.let { candidate ->
                    result = runCatching { result.withValue(name, candidate) }.getOrElse { result }
                }
            }
        }
        if (result.webId == null) {
            val id = findJsonString(html, "user_unique_id")
                ?: findJsonString(html.replace("\\\"", "\""), "user_unique_id")
            if (id != null && id.matches(Regex("[0-9]{1,64}"))) result = result.withWebId(id)
        }
        return result
    }

    private fun findJsonString(html: String, field: String): String? {
        val encoded = Regex("\"${Regex.escape(field)}\"\\s*:\\s*(\"(?:[^\"\\\\]|\\\\.){1,4096}\")")
            .find(html)?.groupValues?.get(1) ?: return null
        return runCatching { (Json.parseToJsonElement(encoded) as JsonPrimitive).content }.getOrNull()
    }

    private fun hasSameOrigin(first: HttpUrl, second: HttpUrl) =
        first.scheme == second.scheme && first.host == second.host && first.port == second.port

    private class LandingPage(val cookie: SessionCookie, val redirect: HttpUrl?) {
        override fun toString() = "LandingPage([REDACTED])"
    }

    private companion object {
        const val MAX_REDIRECTS = 5
        val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        const val REGISTRATION_BODY = """{"region":"cn","aid":1768,"needFid":false,"service":"www.ixigua.com","migrate_info":{"ticket":"","source":"node"},"cbUrlProtocol":"https","union":true}"""
    }
}
