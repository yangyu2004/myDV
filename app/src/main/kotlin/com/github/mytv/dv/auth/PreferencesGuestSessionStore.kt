package com.github.mytv.dv.auth

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Persists non-account visitor browser tokens (`s_v_web_id`, `ttwid`, `odin_tt`, `msToken`, `webId`)
 * so Douyin keeps recommendation continuity across guest app launches without polluting account credentials.
 */
class PreferencesGuestSessionStore internal constructor(
    private val preferencesProvider: () -> SharedPreferences,
) : SessionStore {

    constructor(context: Context) : this(
        preferencesProvider = {
            context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
        },
    )

    private val preferences by lazy(preferencesProvider)

    override suspend fun readCookie(): SessionCookie? = withContext(Dispatchers.IO) {
        val raw = preferences.getString(GUEST_COOKIE_KEY, null)?.trim()?.takeIf { it.isNotEmpty() }
            ?: return@withContext null
        val parsed = runCatching { stripAccountCookies(SessionCookie.parse(raw)) }.getOrNull()
            ?: return@withContext null
        if (parsed.isEmpty) return@withContext null
        val savedWebId = preferences.getString(GUEST_WEB_ID_KEY, null)
            ?.trim()
            ?.takeIf { SAFE_WEB_ID_REGEX.matches(it) }
        if (savedWebId != null) parsed.withWebId(savedWebId) else parsed
    }

    override suspend fun writeCookie(cookie: SessionCookie) {
        withContext(Dispatchers.IO) {
            val sanitized = stripAccountCookies(cookie)
            if (sanitized.isEmpty) return@withContext
            preferences.edit {
                putString(GUEST_COOKIE_KEY, sanitized.toRequestHeader())
                val webId = sanitized.webId?.takeIf { SAFE_WEB_ID_REGEX.matches(it) }
                if (webId != null) {
                    putString(GUEST_WEB_ID_KEY, webId)
                } else {
                    remove(GUEST_WEB_ID_KEY)
                }
            }
        }
    }

    override suspend fun clearCookie() {
        withContext(Dispatchers.IO) {
            preferences.edit {
                remove(GUEST_COOKIE_KEY)
                remove(GUEST_WEB_ID_KEY)
            }
        }
    }

    internal companion object {
        private const val PREFERENCES_NAME = "mydv_guest_session"
        private const val GUEST_COOKIE_KEY = "guest_cookie"
        private const val GUEST_WEB_ID_KEY = "guest_web_id"
        private val SAFE_WEB_ID_REGEX = Regex("[0-9]{1,64}")
        private val ACCOUNT_COOKIE_NAMES = setOf(
            "sessionid",
            "sessionid_ss",
            "sid_tt",
            "uid_tt",
            "uid_tt_ss",
            "sid_guard",
            "passport_csrf_token",
            "passport_csrf_token_default",
        )

        fun stripAccountCookies(cookie: SessionCookie): SessionCookie =
            ACCOUNT_COOKIE_NAMES.fold(cookie) { current, name -> current.withoutValue(name) }
    }
}
