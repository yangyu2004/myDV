package com.github.mytv.dv

import android.content.SharedPreferences
import com.github.mytv.dv.app.MyDvApplication
import com.github.mytv.dv.auth.EncryptedSessionStore
import com.github.mytv.dv.auth.PreferencesGuestSessionStore
import com.github.mytv.dv.auth.SessionCookie
import com.github.mytv.dv.auth.SessionStorageException
import com.github.mytv.dv.domain.danmaku.DanmakuFontSize
import com.github.mytv.dv.domain.danmaku.DanmakuSettings
import com.github.mytv.dv.domain.danmaku.DanmakuSpeed
import com.github.mytv.dv.domain.playback.DecoderStrategy
import com.github.mytv.dv.domain.playback.VideoQuality
import com.github.mytv.dv.domain.settings.BrowseMode
import com.github.mytv.dv.domain.settings.ThemeMode
import com.github.mytv.dv.feature.common.formatCount
import com.github.mytv.dv.feature.common.formatDurationMillis
import com.github.mytv.dv.domain.playback.InMemoryRecommendationHistoryStore
import com.github.mytv.dv.domain.playback.RecommendationHistorySnapshot
import com.github.mytv.dv.feature.browser.PreferencesRecommendationHistoryStore
import com.github.mytv.dv.feature.settings.AppearanceSettings
import com.github.mytv.dv.feature.settings.AppearanceSettingsStore
import com.github.mytv.dv.feature.settings.PlaybackSettings
import com.github.mytv.dv.feature.settings.PlaybackSettingsStore
import com.github.mytv.dv.feature.shared.encodeQrMatrix
import com.github.mytv.dv.network.WebClientProfile
import com.google.zxing.BinaryBitmap
import com.google.zxing.LuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.Delayed
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SettingsAndStorageResilienceTest {
    @Test fun settingsStoresFallbackCleanlyOnCorruptedPreferencesAndRoundTripValidValues() {
        val corruptedPrefs = MapSharedPreferences(
            mutableMapOf(
                "danmakuEnabled" to "not-a-boolean",
                "danmakuOpacity" to "not-a-float",
                "danmakuArea" to 99f,
                "danmakuFont" to "CORRUPTED_ENUM",
                "danmakuSpeed" to 12345,
                "quality" to "8K_INVALID",
                "preloadCount" to 99,
                "hidePortraitVideos" to "bad-bool",
                "playbackSpeed" to 42f,
                "decoderStrategy" to "BROKEN_DECODER",
                "browseMode" to "UNKNOWN_BROWSE_MODE",
                "showPlayerClock" to "bad-bool",
                "theme" to "BROKEN_THEME",
                "dynamicColor" to "bad-bool",
            ),
        )
        assertEquals(BrowseMode.DIRECT_FEED, PlaybackSettings().browseMode)
        assertEquals(DecoderStrategy.H264_FIRST, PlaybackSettings().decoderStrategy)
        assertEquals(
            DecoderStrategy.SMART,
            PlaybackSettings.resolveEnumDefault("invalid", DecoderStrategy.entries, DecoderStrategy.SMART),
        )
        assertTrue(PlaybackSettings().showPlayerClock)
        assertEquals(PlaybackSettings(), PlaybackSettingsStore { corruptedPrefs }.read())
        assertEquals(AppearanceSettings(), AppearanceSettingsStore { corruptedPrefs }.read())

        val cleanPrefs = MapSharedPreferences()
        val playbackStore = PlaybackSettingsStore { cleanPrefs }
        val customPlayback = PlaybackSettings(
            quality = VideoQuality.P1080,
            preloadCount = 10,
            playbackSpeed = 1.5f,
            shouldHidePortraitVideos = true,
            decoderStrategy = DecoderStrategy.SOFTWARE_FIRST,
            browseMode = BrowseMode.GRID_LIST,
            showPlayerClock = false,
            danmaku = DanmakuSettings(
                isEnabled = false,
                opacity = 0.75f,
                areaFraction = 0.5f,
                fontSize = DanmakuFontSize.LARGE,
                speed = DanmakuSpeed.FAST,
            ),
        )
        playbackStore.save(customPlayback)
        assertEquals(customPlayback, playbackStore.read())

        val appearanceStore = AppearanceSettingsStore { cleanPrefs }
        assertEquals(
            AppearanceSettings(themeMode = ThemeMode.DARK, isDynamicColorEnabled = false),
            appearanceStore.read(),
        )
        val lightAppearance = AppearanceSettings(themeMode = ThemeMode.LIGHT, isDynamicColorEnabled = true)
        appearanceStore.save(lightAppearance)
        assertEquals(lightAppearance, appearanceStore.read())

        val systemAppearance = AppearanceSettings(themeMode = ThemeMode.SYSTEM, isDynamicColorEnabled = false)
        appearanceStore.save(systemAppearance)
        assertEquals(systemAppearance, appearanceStore.read())
    }

    @Test fun recommendationHistorySnapshotStoreHandlesCorruptionTrimmingAndRoundTrip() {
        assertEquals(RecommendationHistorySnapshot(), PreferencesRecommendationHistoryStore.decodeSnapshot(""))
        assertEquals(RecommendationHistorySnapshot(), PreferencesRecommendationHistoryStore.decodeSnapshot("{not-json"))

        val clamped = PreferencesRecommendationHistoryStore.decodeSnapshot(
            """{"watched":["v1","","v1","v2"],"offset":999}""",
        )
        assertEquals(setOf("v1", "v2"), clamped.watchedIds)
        assertEquals(12L, clamped.coldStartOffset)

        val negativeOffset = PreferencesRecommendationHistoryStore.decodeSnapshot(
            """{"watched":["v1"],"offset":-5}""",
        )
        assertEquals(0L, negativeOffset.coldStartOffset)

        val overLimitIds = (1..1050).map { "vid_$it" }.toSet()
        val encoded = PreferencesRecommendationHistoryStore.encodeSnapshot(
            RecommendationHistorySnapshot(watchedIds = overLimitIds, coldStartOffset = 6L),
        )
        val decoded = PreferencesRecommendationHistoryStore.decodeSnapshot(encoded)
        assertEquals(1000, decoded.watchedIds.size)
        assertEquals(6L, decoded.coldStartOffset)
        assertEquals(false, decoded.watchedIds.contains("vid_1"))
        assertEquals(true, decoded.watchedIds.contains("vid_1050"))
    }

    @Test fun recommendationHistoryStoreCachesInMemoryAndCoalescesDiskPersistence() {
        val backingPrefs = MapSharedPreferences()
        val store = PreferencesRecommendationHistoryStore(
            preferencesProvider = { backingPrefs },
            persistDelayMillis = 60_000L,
        )
        // Multiple rapid swipes update in-memory state immediately without blocking on disk writes.
        store.recordWatched("user_1", "v100")
        store.recordWatched("user_1", "v101")
        store.recordWatched("user_1", "v102")
        val inMemory = store.read("user_1")
        assertEquals(setOf("v100", "v101", "v102"), inMemory.watchedIds)
        assertEquals(InMemoryRecommendationHistoryStore.COLD_START_STEP, inMemory.coldStartOffset)
        // Disk not yet spammed during rapid swiping.
        assertNull(backingPrefs.getString("watched_user_1", null))

        // Explicit flush persists the coalesced snapshot once.
        store.flushPendingWrites()
        val rawPersisted = backingPrefs.getString("watched_user_1", null)
        assertNotNull(rawPersisted)
        val reloaded = PreferencesRecommendationHistoryStore.decodeSnapshot(rawPersisted!!)
        assertEquals(setOf("v100", "v101", "v102"), reloaded.watchedIds)

        // Clear cancels pending writes and drops both RAM and disk state.
        store.recordWatched("user_1", "v103")
        store.clear("user_1")
        store.flushPendingWrites()
        assertEquals(RecommendationHistorySnapshot(), store.read("user_1"))
        assertNull(backingPrefs.getString("watched_user_1", null))
    }

    @Test fun recommendationHistoryStorePreventsStaleOverwriteAndClearResurrection() {
        val backingPrefs = MapSharedPreferences()
        val manualExecutor = ManualScheduledExecutor()
        val store = PreferencesRecommendationHistoryStore(
            preferencesProvider = { backingPrefs },
            persistDelayMillis = 1_500L,
            executor = manualExecutor,
        )

        // 1. Stale task #1 runs AFTER swipe #2 scheduled task #2:
        // task #1 must bail out and MUST NOT remove/orphan task #2 from pendingWrites.
        store.recordWatched("user_1", "v1")
        val task1 = manualExecutor.tasks.last()
        store.recordWatched("user_1", "v2")
        val task2 = manualExecutor.tasks.last()

        // Simulate task1 already dequeued before swipe #2 cancelled it: run its runnable directly.
        task1.runnable.run()
        assertNull("Stale task #1 must not write outdated snapshot", backingPrefs.getString("watched_user_1", null))
        assertEquals("Task #2 must remain tracked and not cancelled", false, task2.cancelled)

        // 2. clear() cancels tracked task #2; even if task #2's runnable fires after clear()+read(),
        // version mismatch blocks resurrection of cleared key on disk.
        store.clear("user_1")
        assertTrue("clear() must cancel still-tracked task #2", task2.cancelled)
        assertEquals(RecommendationHistorySnapshot(), store.read("user_1"))
        task2.runnable.run()
        assertNull("Cleared account must not be resurrected by stale scheduled runnable", backingPrefs.getString("watched_user_1", null))

        // 3. New write after clear succeeds cleanly when its matching scheduled task fires.
        store.recordWatched("user_1", "v3")
        val task3 = manualExecutor.tasks.last()
        task3.runnable.run()
        val persisted = PreferencesRecommendationHistoryStore.decodeSnapshot(
            backingPrefs.getString("watched_user_1", "")!!,
        )
        assertEquals(setOf("v3"), persisted.watchedIds)
    }

    @Test fun tvUiFormattersRenderHumanReadableCountsAndDurations() {
        assertEquals("0", formatCount(-5))
        assertEquals("0", formatCount(0))
        assertEquals("126", formatCount(126))
        assertEquals("9999", formatCount(9_999))
        assertEquals("1万", formatCount(10_000))
        assertEquals("1.2万", formatCount(12_345))
        assertEquals("1亿", formatCount(100_000_000))
        assertEquals("2.3亿", formatCount(235_000_000))

        assertNull(formatDurationMillis(0))
        assertNull(formatDurationMillis(-1_000))
        assertEquals("00:01", formatDurationMillis(500))
        assertEquals("02:35", formatDurationMillis(155_000))
        assertEquals("01:02:05", formatDurationMillis(3_725_000))
    }

    @Test fun encryptedSessionStoreSelfHealsBrokenKeystoreOnReadAndWrite(): Unit = runBlocking {
        var rawValue: String? = "YWJj:ZGVm"
        var removeCalls = 0
        var deleteKeyCalls = 0
        var failNextEncrypt = true
        var key: SecretKey = newAesKey()

        val storage = object : EncryptedSessionStore.RawCookieStorage {
            override fun read(): String? = rawValue
            override fun write(value: String): Boolean {
                rawValue = value
                return true
            }
            override fun remove(): Boolean {
                removeCalls++
                rawValue = null
                return true
            }
        }
        val crypto = object : EncryptedSessionStore.SessionCryptoEngine {
            override fun encrypt(plaintext: ByteArray): EncryptedSessionStore.EncryptedPayload {
                if (failNextEncrypt) {
                    failNextEncrypt = false
                    throw IllegalStateException("Keystore key permanently invalidated")
                }
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, key)
                return EncryptedSessionStore.EncryptedPayload(cipher.iv, cipher.doFinal(plaintext))
            }

            override fun decrypt(iv: ByteArray, ciphertext: ByteArray): ByteArray {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
                return cipher.doFinal(ciphertext)
            }

            override fun deleteKey() {
                deleteKeyCalls++
                key = newAesKey()
            }
        }
        val sessionStore = EncryptedSessionStore(storage, crypto)

        // 1. Corrupted ciphertext triggers self-healing cleanup of both preference entry and Keystore alias.
        try {
            sessionStore.readCookie()
            fail("Expected SessionStorageException on corrupted ciphertext")
        } catch (_: SessionStorageException) {
            // Expected.
        }
        assertNull(rawValue)
        assertEquals(1, removeCalls)
        assertEquals(1, deleteKeyCalls)
        assertNull("Subsequent read after self-heal must return null cleanly", sessionStore.readCookie())

        // 2. Broken key on write deletes alias, regenerates key, and succeeds on retry with intact plaintext.
        val expectedCookie = SessionCookie.parse("sessionid=healed-session-123; ttwid=tt-456")
        sessionStore.writeCookie(expectedCookie)
        assertEquals(2, deleteKeyCalls)
        assertEquals(expectedCookie.toRequestHeader(), sessionStore.readCookie()?.toRequestHeader())

        // 3. Key rotation invalidating old ciphertext also self-heals cleanly.
        key = newAesKey()
        try {
            sessionStore.readCookie()
            fail("Expected SessionStorageException on AEAD tag mismatch")
        } catch (_: SessionStorageException) {
            // Expected.
        }
        assertNull(rawValue)
    }

    @Test fun encryptedSessionStoreDoesNotDiscardKeyWhenPreferenceReadFails(): Unit = runBlocking {
        var removeCalls = 0
        var deleteKeyCalls = 0
        val failingStorage = object : EncryptedSessionStore.RawCookieStorage {
            override fun read(): String? = throw IllegalStateException("Temporary preference read failure")
            override fun write(value: String): Boolean = true
            override fun remove(): Boolean {
                removeCalls++
                return true
            }
        }
        val crypto = object : EncryptedSessionStore.SessionCryptoEngine {
            override fun encrypt(plaintext: ByteArray) = error("Encryption must not run")
            override fun decrypt(iv: ByteArray, ciphertext: ByteArray) = error("Decryption must not run")
            override fun deleteKey() {
                deleteKeyCalls++
            }
        }

        try {
            EncryptedSessionStore(failingStorage, crypto).readCookie()
            fail("Expected SessionStorageException when preference read fails")
        } catch (_: SessionStorageException) {
            // Expected.
        }

        assertEquals("A transient read failure must preserve the encrypted value", 0, removeCalls)
        assertEquals("A transient read failure must preserve the Keystore key", 0, deleteKeyCalls)
    }

    @Test fun encryptedSessionStoreWrapsClearFailureInSessionStorageException(): Unit = runBlocking {
        val failingStorage = object : EncryptedSessionStore.RawCookieStorage {
            override fun read(): String? = null
            override fun write(value: String): Boolean = false
            override fun remove(): Boolean = false
        }
        val noopCrypto = object : EncryptedSessionStore.SessionCryptoEngine {
            override fun encrypt(plaintext: ByteArray) = throw AEADBadTagException()
            override fun decrypt(iv: ByteArray, ciphertext: ByteArray) = throw AEADBadTagException()
            override fun deleteKey() = Unit
        }
        val store = EncryptedSessionStore(failingStorage, noopCrypto)
        try {
            store.clearCookie()
            fail("Expected SessionStorageException when commit returns false")
        } catch (_: SessionStorageException) {
            // Expected.
        }
    }

    @Test fun qrMatrixEncodesPairingUrlWithoutBitmapAllocationAndDecodesCleanly() {
        assertNull(encodeQrMatrix(""))
        assertNull(encodeQrMatrix("x".repeat(3_000)))
        val url = "http://192.168.1.25:43125/#token-abc_123"
        val matrix = encodeQrMatrix(url)
        assertNotNull(matrix)
        val scale = 8
        val width = matrix!!.width * scale
        val height = matrix.height * scale
        val luminances = ByteArray(width * height) { index ->
            val x = (index % width) / scale
            val y = (index / width) / scale
            if (matrix[x, y]) 0 else 0xFF.toByte()
        }
        val source = object : LuminanceSource(width, height) {
            override fun getRow(y: Int, row: ByteArray?): ByteArray {
                val target = row?.takeIf { it.size >= width } ?: ByteArray(width)
                System.arraycopy(luminances, y * width, target, 0, width)
                return target
            }
            override fun getMatrix(): ByteArray = luminances
        }
        val decoded = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source))).text
        assertEquals(url, decoded)
    }

    @Test fun coilImageRequestInjectsAntiHotlinkHeadersAndUpgradesDouyinCleartextUrls() {
        val prepared = MyDvApplication.prepareImageRequest(
            Request.Builder().url("http://p3-pc-sign.douyinpic.com/tos-cn-i-0813/cover.jpeg").build(),
        )
        assertEquals("https", prepared.url.scheme)
        assertEquals(WebClientProfile.USER_AGENT, prepared.header("User-Agent"))
        assertEquals("https://www.douyin.com/", prepared.header("Referer"))
        assertEquals("https://www.douyin.com", prepared.header("Origin"))

        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "/final.jpg"))
        server.enqueue(MockResponse().setBody("image-bytes"))
        server.start()
        try {
            val client = MyDvApplication.createImageHttpClient()
            client.newCall(Request.Builder().url(server.url("/redirect")).build()).execute().use { response ->
                assertTrue(response.isSuccessful)
                assertEquals("image-bytes", response.body?.string())
            }
            val firstRequest = server.takeRequest()
            assertEquals("https://www.douyin.com/", firstRequest.getHeader("Referer"))
            val secondRequest = server.takeRequest()
            assertEquals("/final.jpg", secondRequest.path)
            assertEquals("https://www.douyin.com/", secondRequest.getHeader("Referer"))
        } finally {
            server.shutdown()
        }
    }

    @Test fun guestSessionStorePersistsVisitorMetadataAndStripsAccountCookies() = runBlocking {
        val prefs = MapSharedPreferences()
        val guestStore = PreferencesGuestSessionStore { prefs }
        val polluted = SessionCookie.parse(
            "sessionid=secret-user; SESSIONID=secret-upper; sid_tt=secret-sid; sid_ucp_v1=secret-ucp; ssid_ucp_sso=secret-sso; d_ticket=secret-ticket; ttwid=guest-ttwid; s_v_web_id=verify_123; msToken=ms-abc; UIFID=uif-1",
        ).withWebId("77665544")

        guestStore.writeCookie(polluted)
        val restored = guestStore.readCookie()
        assertNotNull(restored)
        assertNull(restored!!.getValue("sessionid"))
        assertNull(restored.getValue("SESSIONID"))
        assertNull(restored.getValue("sid_tt"))
        assertNull(restored.getValue("sid_ucp_v1"))
        assertNull(restored.getValue("ssid_ucp_sso"))
        assertNull(restored.getValue("d_ticket"))
        assertEquals("guest-ttwid", restored.getValue("ttwid"))
        assertEquals("verify_123", restored.getValue("s_v_web_id"))
        assertEquals("ms-abc", restored.getValue("msToken"))
        assertEquals("uif-1", restored.getValue("UIFID"))
        assertEquals("77665544", restored.webId)

        guestStore.clearCookie()
        assertNull(guestStore.readCookie())
    }

    private fun newAesKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    private class MapSharedPreferences(
        private val values: MutableMap<String, Any?> = mutableMapOf(),
    ) : SharedPreferences {
        override fun getAll(): MutableMap<String, *> = values.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? =
            if (key in values) values[key] as String? else defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            if (key in values) values[key] as MutableSet<String>? else defValues

        override fun getInt(key: String?, defValue: Int): Int =
            if (key in values) values[key] as Int else defValue

        override fun getLong(key: String?, defValue: Long): Long =
            if (key in values) values[key] as Long else defValue

        override fun getFloat(key: String?, defValue: Float): Float =
            if (key in values) values[key] as Float else defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            if (key in values) values[key] as Boolean else defValue

        override fun contains(key: String?): Boolean = key in values

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val staged = LinkedHashMap<String, Any?>()
            private var clearAll = false

            override fun putString(key: String?, value: String?) = apply { if (key != null) staged[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) staged[key] = values }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) staged[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) staged[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) staged[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) staged[key] = value }
            override fun remove(key: String?) = apply { if (key != null) staged[key] = REMOVED }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clearAll) values.clear()
                for ((k, v) in staged) {
                    if (v === REMOVED) values.remove(k) else values[k] = v
                }
            }
        }

        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        private companion object {
            val REMOVED = Any()
        }
    }

    private class ManualScheduledExecutor : ScheduledExecutorService {
        data class RecordedTask(
            val runnable: Runnable,
            var cancelled: Boolean = false,
        ) : ScheduledFuture<Any?> {
            override fun cancel(mayInterruptIfRunning: Boolean): Boolean {
                cancelled = true
                return true
            }
            override fun isCancelled(): Boolean = cancelled
            override fun isDone(): Boolean = cancelled
            override fun get(): Any? = null
            override fun get(timeout: Long, unit: TimeUnit): Any? = null
            override fun getDelay(unit: TimeUnit): Long = 0L
            override fun compareTo(other: Delayed): Int = 0
        }

        val tasks = mutableListOf<RecordedTask>()

        override fun schedule(command: Runnable, delay: Long, unit: TimeUnit): ScheduledFuture<*> =
            RecordedTask(command).also { tasks += it }

        override fun execute(command: Runnable) {
            tasks += RecordedTask(command)
        }

        override fun <V : Any?> schedule(callable: Callable<V>, delay: Long, unit: TimeUnit): ScheduledFuture<V> =
            throw UnsupportedOperationException()
        override fun scheduleAtFixedRate(command: Runnable, initialDelay: Long, period: Long, unit: TimeUnit): ScheduledFuture<*> =
            throw UnsupportedOperationException()
        override fun scheduleWithFixedDelay(command: Runnable, initialDelay: Long, delay: Long, unit: TimeUnit): ScheduledFuture<*> =
            throw UnsupportedOperationException()
        override fun shutdown() = Unit
        override fun shutdownNow(): MutableList<Runnable> = mutableListOf()
        override fun isShutdown(): Boolean = false
        override fun isTerminated(): Boolean = false
        override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = true
        override fun <T : Any?> submit(task: Callable<T>): java.util.concurrent.Future<T> = throw UnsupportedOperationException()
        override fun <T : Any?> submit(task: Runnable, result: T): java.util.concurrent.Future<T> = throw UnsupportedOperationException()
        override fun submit(task: Runnable): java.util.concurrent.Future<*> = throw UnsupportedOperationException()
        override fun <T : Any?> invokeAll(tasks: MutableCollection<out Callable<T>>): MutableList<java.util.concurrent.Future<T>> =
            throw UnsupportedOperationException()
        override fun <T : Any?> invokeAll(tasks: MutableCollection<out Callable<T>>, timeout: Long, unit: TimeUnit): MutableList<java.util.concurrent.Future<T>> =
            throw UnsupportedOperationException()
        override fun <T : Any?> invokeAny(tasks: MutableCollection<out Callable<T>>): T = throw UnsupportedOperationException()
        override fun <T : Any?> invokeAny(tasks: MutableCollection<out Callable<T>>, timeout: Long, unit: TimeUnit): T =
            throw UnsupportedOperationException()
    }
}
