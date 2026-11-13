package com.github.mytv.dv

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.mytv.dv.auth.*
import com.github.mytv.dv.domain.model.UserProfile
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SessionPersistenceAndroidTest {
    @Test fun logoutClearsADeferredKeystoreWriteAndFreshRepositoryCannotRestoreIt() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val encryptedStore = EncryptedSessionStore(context)
        encryptedStore.clearCookie()
        val writeStarted = CompletableDeferred<Unit>()
        val finishWrite = CompletableDeferred<Unit>()
        val wrappedStore = object : SessionStore {
            override suspend fun readCookie() = encryptedStore.readCookie()
            override suspend fun writeCookie(cookie: SessionCookie) {
                // Deterministic late-write injection; actual encryption and disk commit stay real.
                withContext(NonCancellable) {
                    writeStarted.complete(Unit)
                    finishWrite.await()
                    encryptedStore.writeCookie(cookie)
                }
            }
            override suspend fun clearCookie() = encryptedStore.clearCookie()
        }
        val user = UserProfile("synthetic-id", "synthetic-sec", "合成账号")
        val repository = SessionRepository(wrappedStore) { user }
        val signingIn = launch { repository.signIn("sessionid=synthetic-late-write") }
        try {
            withTimeout(5000) { writeStarted.await() }
            signingIn.cancel()
            val signingOut = async { repository.signOut() }
            yield()
            finishWrite.complete(Unit)
            withTimeout(5000) { signingOut.await(); signingIn.join() }
            val reopenedStore = EncryptedSessionStore(context)
            assertNull(reopenedStore.readCookie())
            assertFalse(context.getSharedPreferences("session", Context.MODE_PRIVATE).contains("cookie"))
            var profileRequests = 0
            val reopenedRepository = SessionRepository(reopenedStore) { profileRequests++; user }
            assertNull(reopenedRepository.restoreSession())
            assertEquals("An empty persistent session must not revalidate the old account", 0, profileRequests)
        } finally {
            finishWrite.complete(Unit)
            withContext(NonCancellable) { signingIn.cancelAndJoin(); encryptedStore.clearCookie() }
        }
    }
}
