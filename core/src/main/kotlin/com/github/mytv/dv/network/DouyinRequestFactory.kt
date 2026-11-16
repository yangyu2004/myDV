package com.github.mytv.dv.network

import com.github.mytv.dv.auth.SessionCookie
import okhttp3.Cookie
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.net.URLEncoder

class DouyinRequestFactory(
    private val signer: RequestSigner,
    private val baseUrl: HttpUrl = "https://www.douyin.com/".toHttpUrl(),
    private val onCookiesRotated: (baseHeader: String, updates: Map<String, String?>) -> Unit = { _, _ -> },
) {
    private class CookieScopeTag(val baseHeader: String) {
        override fun toString(): String = "CookieScopeTag([REDACTED])"
    }

    private val rotationLock = Any()
    private var activeBaseHeader: String? = null
    private val rotatedCookies = LinkedHashMap<String, String?>()

    fun createGetRequest(
        path: String,
        parameters: Map<String, String>,
        cookie: SessionCookie,
        referer: String = defaultRefererForPath(path, parameters),
    ): Request = createRequest("GET", path, parameters, cookie, referer)

    fun createPostRequest(
        path: String,
        formParameters: Map<String, String>,
        cookie: SessionCookie,
        referer: String = defaultRefererForPath(path, formParameters),
    ): Request = createRequest("POST", path, formParameters, cookie, referer)

    fun absorbResponseCookies(
        request: Request,
        cookies: List<Cookie>,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        if (cookies.isEmpty()) return
        val scopeTag = request.tag(CookieScopeTag::class.java) ?: return
        val updates = linkedMapOf<String, String?>()
        synchronized(rotationLock) {
            if (activeBaseHeader == null) {
                activeBaseHeader = scopeTag.baseHeader
            } else if (activeBaseHeader != scopeTag.baseHeader) {
                return
            }
            for (received in cookies) {
                if (!received.matches(request.url)) continue
                if (received.expiresAt <= nowMillis) {
                    if (received.name !in PROTECTED_SESSION_COOKIES) {
                        if (received.name !in rotatedCookies || rotatedCookies[received.name] != null) {
                            rotatedCookies[received.name] = null
                            updates[received.name] = null
                        }
                    }
                } else if (received.value.isNotBlank()) {
                    val isValid = runCatching {
                        SessionCookie.parse("${received.name}=${received.value}")
                    }.isSuccess
                    if (isValid && rotatedCookies[received.name] != received.value) {
                        rotatedCookies[received.name] = received.value
                        updates[received.name] = received.value
                    }
                }
            }
        }
        if (updates.isNotEmpty()) {
            runCatching { onCookiesRotated(scopeTag.baseHeader, updates.toMap()) }
        }
    }

    private fun resolveEffectiveCookie(cookie: SessionCookie): Pair<SessionCookie, String?> {
        if (cookie.isEmpty) return cookie to null
        val baseHeader = cookie.toRequestHeader()
        synchronized(rotationLock) {
            if (activeBaseHeader != baseHeader) {
                activeBaseHeader = baseHeader
                rotatedCookies.clear()
            }
            if (rotatedCookies.isEmpty()) return cookie to baseHeader
            var current = cookie
            for ((name, value) in rotatedCookies) {
                current = runCatching {
                    if (value == null) current.withoutValue(name) else current.withValue(name, value)
                }.getOrElse { current }
            }
            return current to baseHeader
        }
    }

    private fun createRequest(
        method: String,
        path: String,
        parameters: Map<String, String>,
        cookie: SessionCookie,
        referer: String,
    ): Request {
        require((path.startsWith("/aweme/") || path == "/webcast/web/feed/follow/") && '?' !in path && '#' !in path) { "Invalid API path" }
        val (effectiveCookie, baseHeader) = resolveEffectiveCookie(cookie)
        val common = WebClientProfile.createCommonParameters()
        val effectiveCommon = LinkedHashMap(common)
        // Preserve o5/a0.E device overrides and browser identifiers across both query and form body.
        mapOf("dy_swidth" to "screen_width", "dy_sheight" to "screen_height",
            "device_web_cpu_core" to "cpu_core_num", "device_web_memory_size" to "device_memory").forEach { (name, field) ->
            effectiveCookie.getValue(name)?.let { effectiveCommon[field] = it }
        }
        effectiveCookie.getValue("s_v_web_id")?.let { effectiveCommon["verifyFp"] = it; effectiveCommon["fp"] = it }
        effectiveCookie.getValue("UIFID")?.let { effectiveCommon["uifid"] = it }
        effectiveCookie.webId?.let { effectiveCommon["webid"] = it }
        val sessionMsToken = effectiveCookie.getValue("msToken").orEmpty()

        val query = LinkedHashMap(effectiveCommon)
        if (method == "GET") query.putAll(parameters)
        // o5/a signs a copy with an empty msToken; the outgoing query uses the session token.
        query["msToken"] = sessionMsToken
        query["a_bogus"] = signer.sign(method, query)
        val url = baseUrl.newBuilder().encodedPath(path).encodedQuery(encodeParameters(query)).build()
        val builder = Request.Builder().url(url)
            .header("User-Agent", WebClientProfile.USER_AGENT)
            .header("Referer", referer)
            .header("Accept", "application/json, text/plain, */*")
            .header("Accept-Language", WebClientProfile.ACCEPT_LANGUAGE)
            .header("Sec-CH-UA", WebClientProfile.SEC_CH_UA)
            .header("Sec-CH-UA-Mobile", WebClientProfile.SEC_CH_UA_MOBILE)
            .header("Sec-CH-UA-Platform", WebClientProfile.SEC_CH_UA_PLATFORM)
            .header("Sec-Fetch-Site", "same-origin")
            .header("Sec-Fetch-Mode", "cors")
            .header("Sec-Fetch-Dest", "empty")
            .header("x-tt-argus", "1")
        if (baseHeader != null) {
            builder.tag(CookieScopeTag::class.java, CookieScopeTag(baseHeader))
        }
        if (!effectiveCookie.isEmpty) builder.header("Cookie", effectiveCookie.toRequestHeader())
        if (method == "POST") {
            val form = FormBody.Builder()
            val formParameters = LinkedHashMap(effectiveCommon)
            if (sessionMsToken.isNotEmpty()) formParameters["msToken"] = sessionMsToken
            (formParameters + parameters).forEach { (name, value) -> form.add(name, value) }
            builder.header("Origin", "https://www.douyin.com")
            builder.header("X-Secsdk-Csrf-Token", "DOWNGRADE")
            effectiveCookie.getValue("UIFID")?.let { builder.header("Uifid", it) }
            builder.post(form.build())
        }
        return builder.build()
    }

    companion object {
        private val SAFE_PATH_ID = Regex("[A-Za-z0-9_-]{1,256}")
        private val PROTECTED_SESSION_COOKIES = setOf("sessionid", "sessionid_ss", "sid_tt", "uid_tt", "uid_tt_ss")

        internal fun defaultRefererForPath(path: String, parameters: Map<String, String> = emptyMap()): String = when (path) {
            "/aweme/v1/web/tab/feed/" -> "https://www.douyin.com/?recommend=1"
            "/aweme/v1/web/user/profile/self/" -> "https://www.douyin.com/user/self"
            "/aweme/v1/web/user/profile/other/",
            "/aweme/v1/web/aweme/post/",
            "/aweme/v1/web/aweme/favorite/",
            "/aweme/v1/web/aweme/listcollection/",
            "/aweme/v1/web/user/following/list/",
            "/aweme/v1/web/commit/follow/user/",
            -> parameters["sec_user_id"]?.takeIf { it.matches(SAFE_PATH_ID) }
                ?.let { "https://www.douyin.com/user/$it" }
                ?: "https://www.douyin.com/user/self"
            "/webcast/web/feed/follow/" -> "https://www.douyin.com/follow/live"
            "/aweme/v1/web/aweme/detail/",
            "/aweme/v1/web/danmaku/get_v2/",
            "/aweme/v1/web/commit/item/digg/",
            "/aweme/v1/web/aweme/collect/",
            -> (parameters["aweme_id"] ?: parameters["item_id"])?.takeIf { it.matches(SAFE_PATH_ID) }
                ?.let { "https://www.douyin.com/video/$it" }
                ?: "https://www.douyin.com/"
            "/aweme/v1/web/general/search/single/",
            "/aweme/v1/web/search/sug/",
            -> parameters["keyword"]?.takeIf { it.isNotBlank() && it.none(Char::isISOControl) }
                ?.let { "https://www.douyin.com/search/${URLEncoder.encode(it, "UTF-8")}?type=general" }
                ?: "https://www.douyin.com/"
            else -> "https://www.douyin.com/"
        }

        internal fun encodeParameters(parameters: Map<String, String>): String =
            parameters.entries.joinToString("&") { (name, value) ->
                "${URLEncoder.encode(name, "UTF-8")}=${URLEncoder.encode(value, "UTF-8")}"
            }
    }
}
