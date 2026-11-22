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
    private val prepareGuestCookie: (suspend (SessionCookie) -> SessionCookie)? = null,
    private val guestStore: SessionStore? = null,
    private val fetchCurrentUser: suspend (SessionCookie) -> UserProfile,
) {
    private val operationSequence = AtomicLong()
    private val storageMutex = Mutex()
    private var latestCommittedSignInId = 0L
    private var latestSignOutId = 0L
    private var currentCommittedSession: AuthenticatedSession? = null
    private var currentSessionOriginHeader: String? = null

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

    /** Starts a visitor session using dedicated guest storage without polluting account credentials. */
    suspend fun startGuestSession(allowFallbackEmptyCookie: Boolean = false): AuthenticatedSession? {
        val operationId = operationSequence.incrementAndGet()
        val storedGuest = storageMutex.withLock {
            currentCoroutineContext().ensureActive()
            if (!isCurrentOperation(operationId)) return null
            runSuspendCatching { guestStore?.readCookie() }.getOrNull()?.takeUnless { it.isEmpty }
        }
        val bootstrapGuest = prepareGuestCookie
        if (bootstrapGuest == null && storedGuest == null && !allowFallbackEmptyCookie) return null
        val seedCookie = storedGuest ?: SessionCookie.EMPTY
        val guestCookie = if (bootstrapGuest != null) {
            try {
                bootstrapGuest(seedCookie)
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: ApiException) {
                if (storedGuest != null) {
                    storedGuest
                } else {
                    if (!allowFallbackEmptyCookie) throw exception
                    SessionCookie.EMPTY
                }
            }
        } else {
            seedCookie
        }
        return storageMutex.withLock {
            currentCoroutineContext().ensureActive()
            if (!isCurrentOperation(operationId)) return@withLock null
            if (!guestCookie.isEmpty) {
                runSuspendCatching { guestStore?.writeCookie(guestCookie) }
            }
            val guestSession = AuthenticatedSession(guestCookie, GUEST_USER, isGuest = true)
            currentCommittedSession = guestSession
            currentSessionOriginHeader = guestCookie.toRequestHeader().takeIf { it.isNotBlank() }
            activeCookieHeader = currentSessionOriginHeader
            guestSession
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
                    currentCommittedSession = null
                    currentSessionOriginHeader = null
                    store.clearCookie()
                }
            }
        }
    }

    /** Persists rotated response Set-Cookie values back to the matching active guest or account store. */
    suspend fun updateRotatedCookies(originHeader: String, updates: Map<String, String?>) {
        if (updates.isEmpty() || originHeader.isBlank()) return
        storageMutex.withLock {
            val committed = currentCommittedSession ?: return@withLock
            if (currentSessionOriginHeader != originHeader) return@withLock
            var next = committed.cookie
            updates.forEach { (name, value) ->
                next = runCatching {
                    if (value == null) next.withoutValue(name) else next.withValue(name, value)
                }.getOrElse { next }
            }
            val nextHeader = next.toRequestHeader()
            if (nextHeader == committed.cookie.toRequestHeader()) return@withLock
            val targetStore = if (committed.isGuest) guestStore else store
            if (targetStore != null && !next.isEmpty) {
                runSuspendCatching { targetStore.writeCookie(next) }
            }
            currentCommittedSession = AuthenticatedSession(next, committed.user, committed.isGuest)
            activeCookieHeader = nextHeader.takeIf { it.isNotBlank() }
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
            currentCommittedSession = session
            currentSessionOriginHeader = session.cookie.toRequestHeader().takeIf { it.isNotBlank() }
            activeCookieHeader = currentSessionOriginHeader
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

    private inline fun <T> runSuspendCatching(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (exception: CancellationException) {
        throw exception
    } catch (throwable: Throwable) {
        Result.failure(throwable)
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
