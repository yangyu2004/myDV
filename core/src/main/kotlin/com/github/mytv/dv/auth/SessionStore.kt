package com.github.mytv.dv.auth

/** Implementations persist credentials privately and never include values in errors. */
interface SessionStore {
    suspend fun readCookie(): SessionCookie?
    suspend fun writeCookie(cookie: SessionCookie)
    suspend fun clearCookie()
}

class SessionStorageException : Exception("Session storage unavailable")
class SessionSupersededException : Exception("Session operation superseded")
