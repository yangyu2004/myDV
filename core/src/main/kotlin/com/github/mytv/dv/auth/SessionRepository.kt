package com.github.mytv.dv.auth

import com.github.mytv.dv.domain.model.UserProfile
import com.github.mytv.dv.network.ApiException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

/** Holds a validated cookie and profile; its diagnostic representation omits credentials. */
class AuthenticatedSession(
    val cookie: SessionCookie,
    val user: UserProfile,
    val isGuest: Boolean = false,
) {
    override fun toString() = "AuthenticatedSession([REDACTED])"
}

class SessionRepository(
    private val store: SessionStore,
    private val prepareCookie: suspend (SessionCookie) -> SessionCookie = { it },
    private val prepareGuestCookie: (suspend () -> SessionCookie)? = null,
    private val fetchCurrentUser: suspend (SessionCookie) -> UserProfile,
) {
    private val operationSequence = AtomicLong()
    private val storageMutex = Mutex()
    private var latestCommittedSignInId = 0L
    private var latestSignOutId = 0L

    @Volatile
    var activeCookieHeader: String? = null
        private set

    suspend fun restoreSession(): AuthenticatedSession? {
        val operationId = operationSequence.incrementAndGet()
        val cookie = storageMutex.withLock {
            currentCoroutineContext().ensureActive()
            if (!isCurrentOperation(operationId)) return null
            val stored = store.readCookie() ?: return null
            currentCoroutineContext().ensureActive()
            if (!isCurrentOperation(operationId)) return null
            stored
        }
        val session = authenticate(cookie)
        if (!persistSession(operationId, session, isSignIn = false)) return null
        return session
    }

    /** Starts an in-memory visitor session without touching the persisted account cookie store. */
    suspend fun startGuestSession(allowFallbackEmptyCookie: Boolean = false): AuthenticatedSession? {
        val bootstrapGuest = prepareGuestCookie
        if (bootstrapGuest == null && !allowFallbackEmptyCookie) return null
        val operationId = operationSequence.incrementAndGet()
        currentCoroutineContext().ensureActive()
        val guestCookie = if (bootstrapGuest != null) {
            try {
                bootstrapGuest()
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: ApiException) {
                if (!allowFallbackEmptyCookie) throw exception
                SessionCookie.EMPTY
            }
        } else {
            SessionCookie.EMPTY
        }
        return storageMutex.withLock {
            currentCoroutineContext().ensureActive()
            if (!isCurrentOperation(operationId)) return@withLock null
            activeCookieHeader = guestCookie.toRequestHeader().takeIf { it.isNotBlank() }
            AuthenticatedSession(guestCookie, GUEST_USER, isGuest = true)
        }
    }

    suspend fun signIn(cookieHeader: String): AuthenticatedSession {
        val cookie = SessionCookie.parse(cookieHeader)
        if (cookie.isEmpty) throw ApiException.LoginRequired()
        val operationId = operationSequence.incrementAndGet()
        currentCoroutineContext().ensureActive()
        val session = authenticate(cookie)
        if (!persistSession(operationId, session, isSignIn = true)) {
            throw SessionSupersededException()
        }
        return session
    }

    suspend fun signOut() {
        activeCookieHeader = null
        val operationId = operationSequence.incrementAndGet()
        withContext(NonCancellable) {
            storageMutex.withLock {
                latestSignOutId = maxOf(latestSignOutId, operationId)
                if (latestCommittedSignInId <= operationId) {
                    activeCookieHeader = null
                    store.clearCookie()
                }
            }
        }
    }

    private suspend fun persistSession(
        operationId: Long,
        session: AuthenticatedSession,
        isSignIn: Boolean,
    ): Boolean {
        // Serialize commits, including a blocking disk write that finishes after cancellation.
        // Network validation stays outside the lock so sign-out never waits for it.
        return storageMutex.withLock {
            currentCoroutineContext().ensureActive()
            if (!isCurrentOperation(operationId)) return@withLock false
            store.writeCookie(session.cookie)
            currentCoroutineContext().ensureActive()
            if (!isCurrentOperation(operationId)) return@withLock false
            if (isSignIn) {
                latestCommittedSignInId = maxOf(latestCommittedSignInId, operationId)
            }
            activeCookieHeader = session.cookie.toRequestHeader()
            true
        }
    }

    private fun isCurrentOperation(operationId: Long): Boolean =
        operationSequence.get() == operationId &&
            operationId > latestSignOutId &&
            operationId > latestCommittedSignInId

    private suspend fun authenticate(cookie: SessionCookie): AuthenticatedSession {
        if (cookie.isEmpty) throw ApiException.LoginRequired()
        val prepared = prepareCookie(cookie)
        return AuthenticatedSession(prepared, fetchCurrentUser(prepared))
    }

    companion object {
        const val GUEST_USER_ID = "guest"
        val GUEST_USER = UserProfile(
            userId = GUEST_USER_ID,
            secureUserId = "guest-sec",
            nickname = "游客模式",
            biography = "登录后可同步个人喜欢、收藏、观看历史与关注动态",
        )
    }
}
