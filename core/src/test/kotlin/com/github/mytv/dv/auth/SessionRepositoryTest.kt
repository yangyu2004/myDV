package com.github.mytv.dv.auth

import com.github.mytv.dv.domain.model.UserProfile
import com.github.mytv.dv.network.ApiException
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class SessionRepositoryTest {
    private class MemoryStore : SessionStore {
        var cookie: SessionCookie? = null
        override suspend fun readCookie() = cookie
        override suspend fun writeCookie(cookie: SessionCookie) { this.cookie = cookie }
        override suspend fun clearCookie() { cookie = null }
    }
    private val user = UserProfile("synthetic-id", "synthetic-sec", "test")

    @Test fun `sign in persists only after profile verification`() = runTest {
        val store = MemoryStore()
        val repository = SessionRepository(store) {
            assertNull(store.cookie)
            user
        }
        val session = repository.signIn("sessionid=synthetic")
        assertEquals(user, session.user)
        assertEquals("synthetic", store.cookie!!.getValue("sessionid"))
        assertEquals("sessionid=synthetic", repository.activeCookieHeader)
        assertFalse(session.toString().contains("synthetic"))
    }

    @Test fun `failed validation does not overwrite saved session`() = runTest {
        val store = MemoryStore().apply { cookie = SessionCookie.parse("sessionid=previous") }
        val repository = SessionRepository(store) { throw ApiException.Business(8) }
        assertFailsWith<ApiException.Business> { repository.signIn("sessionid=invalid") }
        assertEquals("previous", store.cookie!!.getValue("sessionid"))
    }

    @Test fun `prepared credentials are verified and persisted`() = runTest {
        val store = MemoryStore()
        val repository = SessionRepository(store, prepareCookie = { it.withValue("ttwid", "prepared") }) {
            assertEquals("prepared", it.getValue("ttwid"))
            user
        }
        val session = repository.signIn("sessionid=synthetic")
        assertEquals("prepared", store.cookie!!.getValue("ttwid"))
        assertEquals("prepared", session.cookie.getValue("ttwid"))
    }

    @Test fun `restore and sign out use the persistent store`() = runTest {
        val store = MemoryStore().apply { cookie = SessionCookie.parse("sessionid=synthetic") }
        val repository = SessionRepository(store) { user }
        assertNull(repository.activeCookieHeader)
        assertEquals(user, repository.restoreSession()!!.user)
        assertEquals("sessionid=synthetic", repository.activeCookieHeader)
        repository.signOut()
        assertNull(repository.activeCookieHeader)
        assertNull(repository.restoreSession())
    }

    @Test fun `sign out wins over an already running cancelled disk write`() = runTest {
        val writeStarted = CompletableDeferred<Unit>()
        val finishWrite = CompletableDeferred<Unit>()
        var saved: SessionCookie? = null
        val store = object : SessionStore {
            override suspend fun readCookie() = saved
            override suspend fun writeCookie(cookie: SessionCookie) {
                // Models an already-started blocking commit that cannot be interrupted.
                withContext(NonCancellable) {
                    writeStarted.complete(Unit)
                    finishWrite.await()
                    saved = cookie
                }
            }
            override suspend fun clearCookie() { saved = null }
        }
        val repository = SessionRepository(store) { user }
        val signingIn = launch { repository.signIn("sessionid=synthetic-old") }
        writeStarted.await()
        signingIn.cancel()
        val signingOut = launch { repository.signOut() }
        runCurrent()
        finishWrite.complete(Unit)
        joinAll(signingIn, signingOut)
        assertNull(saved, "A late disk write must not resurrect a signed-out session")
        assertNull(repository.restoreSession())
    }

    @Test fun `new sign in supersedes a slower validation result without fabricating cancellation`() = runTest {
        val finishOldValidation = CompletableDeferred<Unit>()
        val store = MemoryStore()
        val repository = SessionRepository(store) { cookie ->
            if (cookie.getValue("sessionid") == "synthetic-old") finishOldValidation.await()
            user
        }
        supervisorScope {
            val older = async { repository.signIn("sessionid=synthetic-old") }
            runCurrent()
            repository.signIn("sessionid=synthetic-new")
            finishOldValidation.complete(Unit)
            assertFailsWith<SessionSupersededException> { older.await() }
        }
        assertEquals("synthetic-new", store.cookie!!.getValue("sessionid"))
        assertEquals("sessionid=synthetic-new", repository.activeCookieHeader)
    }

    @Test fun `sign out invalidates a pending restore without waiting for its network request`() = runTest {
        val finishValidation = CompletableDeferred<Unit>()
        val store = MemoryStore().apply { cookie = SessionCookie.parse("sessionid=synthetic-old") }
        val repository = SessionRepository(store) { finishValidation.await(); user }
        val restoring = async { repository.restoreSession() }
        runCurrent()
        repository.signOut()
        assertNull(store.cookie)
        assertNull(repository.activeCookieHeader)
        finishValidation.complete(Unit)
        assertNull(restoring.await())
        assertNull(store.cookie)
        assertNull(repository.activeCookieHeader)
    }

    @Test fun `cancelled validation cannot persist even when callback returns after cancellation`() = runTest {
        val finishValidation = CompletableDeferred<Unit>()
        val store = MemoryStore()
        val repository = SessionRepository(store) {
            withContext(NonCancellable) { finishValidation.await() }
            user
        }
        val signingIn = launch { repository.signIn("sessionid=synthetic-cancelled") }
        runCurrent()
        signingIn.cancel()
        finishValidation.complete(Unit)
        signingIn.join()
        assertNull(store.cookie)
    }

    @Test fun `malformed sign in or concurrent restore cannot cause sign out to skip clearing store`() = runTest {
        val readStarted = CompletableDeferred<Unit>()
        val releaseRead = CompletableDeferred<Unit>()
        var saved: SessionCookie? = SessionCookie.parse("sessionid=persisted")
        var clearCalls = 0
        val store = object : SessionStore {
            override suspend fun readCookie(): SessionCookie? {
                if (!readStarted.isCompleted) {
                    readStarted.complete(Unit)
                    releaseRead.await()
                }
                return saved
            }
            override suspend fun writeCookie(cookie: SessionCookie) { saved = cookie }
            override suspend fun clearCookie() { clearCalls++; saved = null }
        }
        val repository = SessionRepository(store) {
            if (it.getValue("sessionid") == "failing") throw ApiException.Network()
            user
        }

        val slowRestore = async { repository.restoreSession() }
        readStarted.await()
        val signingOut = launch { repository.signOut() }
        runCurrent()

        // Invalid cookie syntax, empty cookie, concurrent restore, and failed signIn while signOut awaits lock:
        assertFailsWith<IllegalArgumentException> { repository.signIn("bad\r\nheader") }
        assertFailsWith<ApiException.LoginRequired> { repository.signIn("   ") }
        val secondRestore = async { repository.restoreSession() }
        val failedSignIn = async { runCatching { repository.signIn("sessionid=failing") } }
        runCurrent()

        releaseRead.complete(Unit)
        signingOut.join()
        assertNull(slowRestore.await())
        assertNull(secondRestore.await())
        assertTrue(failedSignIn.await().isFailure)
        assertEquals(1, clearCalls)
        assertNull(saved)
        assertNull(repository.activeCookieHeader)
    }

    @Test fun `sign out completes disk clear even when caller job is cancelled`() = runTest {
        val clearStarted = CompletableDeferred<Unit>()
        val allowClearFinish = CompletableDeferred<Unit>()
        var cleared = false
        val store = object : SessionStore {
            override suspend fun readCookie() = SessionCookie.parse("sessionid=persisted").takeUnless { cleared }
            override suspend fun writeCookie(cookie: SessionCookie) {}
            override suspend fun clearCookie() {
                clearStarted.complete(Unit)
                allowClearFinish.await()
                cleared = true
            }
        }
        val repository = SessionRepository(store) { user }
        repository.restoreSession()
        assertEquals("sessionid=persisted", repository.activeCookieHeader)

        val job = launch { repository.signOut() }
        clearStarted.await()
        assertNull(repository.activeCookieHeader)
        job.cancel()
        allowClearFinish.complete(Unit)
        job.join()
        assertTrue(cleared)
    }

    @Test fun `startGuestSession prepares visitor cookie in memory without overwriting persistent store`() = runTest {
        val store = MemoryStore()
        val repository = SessionRepository(
            store,
            prepareCookie = { it.withValue("msToken", "acct-token") },
            prepareGuestCookie = { _ -> SessionCookie.parse("ttwid=guest-ttwid; msToken=guest-token") },
            fetchCurrentUser = { user },
        )

        val guest = repository.startGuestSession()
        assertNotNull(guest)
        assertTrue(guest.isGuest)
        assertEquals(SessionRepository.GUEST_USER, guest.user)
        assertEquals("guest-ttwid", guest.cookie.getValue("ttwid"))
        assertNull(store.cookie, "Guest session must not pollute persistent account storage")
        assertTrue(repository.activeCookieHeader!!.contains("ttwid=guest-ttwid"))

        val signedIn = repository.signIn("sessionid=real-account")
        assertFalse(signedIn.isGuest)
        assertEquals(user, signedIn.user)
        assertEquals("real-account", store.cookie!!.getValue("sessionid"))
        assertEquals("acct-token", store.cookie!!.getValue("msToken"))
    }

    @Test fun `startGuestSession falls back to empty cookie offline only when requested`() = runTest {
        val store = MemoryStore()
        val repository = SessionRepository(
            store,
            prepareGuestCookie = { _ -> throw ApiException.Network() },
            fetchCurrentUser = { user },
        )

        assertFailsWith<ApiException.Network> { repository.startGuestSession(allowFallbackEmptyCookie = false) }
        val fallback = repository.startGuestSession(allowFallbackEmptyCookie = true)
        assertNotNull(fallback)
        assertTrue(fallback.isGuest)
        assertTrue(fallback.cookie.isEmpty)
        assertNull(repository.activeCookieHeader)
        assertNull(store.cookie)
    }

    @Test fun `concurrent signIn supersedes slow startGuestSession without reverting activeCookieHeader`() = runTest {
        val bootstrapStarted = CompletableDeferred<Unit>()
        val finishBootstrap = CompletableDeferred<Unit>()
        val store = MemoryStore()
        val repository = SessionRepository(
            store,
            prepareGuestCookie = { _ ->
                bootstrapStarted.complete(Unit)
                finishBootstrap.await()
                SessionCookie.parse("ttwid=stale-guest")
            },
            fetchCurrentUser = { user },
        )

        val guestJob = async { repository.startGuestSession() }
        bootstrapStarted.await()
        val account = repository.signIn("sessionid=winner-account")
        assertEquals("sessionid=winner-account", repository.activeCookieHeader)
        finishBootstrap.complete(Unit)
        assertNull(guestJob.await())
        assertEquals("sessionid=winner-account", repository.activeCookieHeader)
        assertEquals(user, account.user)
    }

    @Test fun `startGuestSession persists visitor cookie to guestStore, reuses seed, and offline retains cached visitor`() = runTest {
        val accountStore = MemoryStore()
        val guestStore = MemoryStore()
        var offline = false
        val seenSeeds = mutableListOf<SessionCookie>()
        val repository = SessionRepository(
            accountStore,
            prepareGuestCookie = { seed ->
                seenSeeds += seed
                if (offline) throw ApiException.Network()
                if (seed.isEmpty) SessionCookie.parse("s_v_web_id=verify_1; ttwid=t1; msToken=m1")
                else seed.withValue("msToken", "m2")
            },
            guestStore = guestStore,
            fetchCurrentUser = { user },
        )

        val first = repository.startGuestSession()!!
        assertEquals("t1", first.cookie.getValue("ttwid"))
        assertEquals("t1", guestStore.cookie?.getValue("ttwid"))
        assertNull(accountStore.cookie)

        val second = repository.startGuestSession()!!
        assertEquals("t1", seenSeeds.last().getValue("ttwid"))
        assertEquals("m2", second.cookie.getValue("msToken"))
        assertEquals("m2", guestStore.cookie?.getValue("msToken"))

        offline = true
        val offlineReuse = repository.startGuestSession()!!
        assertEquals("t1", offlineReuse.cookie.getValue("ttwid"))
        assertEquals("m2", offlineReuse.cookie.getValue("msToken"))
        assertNull(accountStore.cookie)
    }

    @Test fun `updateRotatedCookies persists rotated values for active session and rejects stale session after signOut`() = runTest {
        val accountStore = MemoryStore()
        val guestStore = MemoryStore()
        val repository = SessionRepository(
            accountStore,
            prepareGuestCookie = { _ -> SessionCookie.parse("ttwid=g1; msToken=gm1") },
            guestStore = guestStore,
            fetchCurrentUser = { user },
        )

        val guest = repository.startGuestSession()!!
        val guestOrigin = guest.cookie.toRequestHeader()
        repository.updateRotatedCookies(guestOrigin, mapOf("msToken" to "gm2", "odin_tt" to "g_odin"))
        assertEquals("gm2", guestStore.cookie?.getValue("msToken"))
        assertEquals("g_odin", guestStore.cookie?.getValue("odin_tt"))
        assertNull(accountStore.cookie)

        val signedIn = repository.signIn("sessionid=acct1; msToken=am1")
        val acctOrigin = signedIn.cookie.toRequestHeader()
        repository.updateRotatedCookies(guestOrigin, mapOf("msToken" to "stale_guest_write"))
        assertEquals("am1", accountStore.cookie?.getValue("msToken"))

        repository.updateRotatedCookies(acctOrigin, mapOf("msToken" to "am2"))
        assertEquals("am2", accountStore.cookie?.getValue("msToken"))

        repository.signOut()
        repository.updateRotatedCookies(acctOrigin, mapOf("msToken" to "after_signout"))
        assertNull(accountStore.cookie)
    }
}
