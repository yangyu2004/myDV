package com.github.mytv.dv.auth

import android.annotation.SuppressLint
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** AES-GCM ciphertext in private preferences; the key never leaves Android Keystore. */
@SuppressLint("UseKtx")
class EncryptedSessionStore internal constructor(
    private val storage: RawCookieStorage,
    private val crypto: SessionCryptoEngine,
) : SessionStore {

    constructor(context: Context) : this(
        storage = SharedPreferencesCookieStorage(context.applicationContext),
        crypto = AndroidKeystoreCryptoEngine(),
    )

    override suspend fun readCookie(): SessionCookie? = withContext(Dispatchers.IO) {
        val encoded = try {
            storage.read()
        } catch (exception: CancellationException) {
            throw exception
        } catch (_: Exception) {
            // A transient preference read failure says nothing about the ciphertext or key.
            throw SessionStorageException()
        } ?: return@withContext null

        try {
            val parts = encoded.split(':')
            require(parts.size == 2)
            val iv = decodeBase64(parts[0])
            val ciphertext = decodeBase64(parts[1])
            val plaintext = crypto.decrypt(iv, ciphertext)
            try {
                SessionCookie.parse(plaintext.toString(Charsets.UTF_8))
            } finally {
                plaintext.fill(0)
            }
        } catch (exception: CancellationException) {
            throw exception
        } catch (_: Exception) {
            runCatching { storage.remove() }
            runCatching { crypto.deleteKey() }
            throw SessionStorageException()
        }
    }

    override suspend fun writeCookie(cookie: SessionCookie) = withContext(Dispatchers.IO) {
        val plaintext = cookie.toRequestHeader().toByteArray(Charsets.UTF_8)
        try {
            val payload = try {
                crypto.encrypt(plaintext)
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
                crypto.deleteKey()
                crypto.encrypt(plaintext)
            }
            val encoded = encodeBase64(payload.iv) + ":" + encodeBase64(payload.ciphertext)
            if (!storage.write(encoded)) throw SessionStorageException()
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: SessionStorageException) {
            throw exception
        } catch (_: Exception) {
            throw SessionStorageException()
        } finally {
            plaintext.fill(0)
        }
    }

    override suspend fun clearCookie() = withContext(Dispatchers.IO) {
        try {
            if (!storage.remove()) throw SessionStorageException()
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: SessionStorageException) {
            throw exception
        } catch (_: Exception) {
            throw SessionStorageException()
        }
    }

    internal class EncryptedPayload(val iv: ByteArray, val ciphertext: ByteArray)

    internal interface RawCookieStorage {
        fun read(): String?
        fun write(value: String): Boolean
        fun remove(): Boolean
    }

    internal interface SessionCryptoEngine {
        fun encrypt(plaintext: ByteArray): EncryptedPayload
        fun decrypt(iv: ByteArray, ciphertext: ByteArray): ByteArray
        fun deleteKey()
    }

    @SuppressLint("UseKtx")
    private class SharedPreferencesCookieStorage(appContext: Context) : RawCookieStorage {
        private val preferences by lazy {
            appContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
        }

        override fun read(): String? = preferences.getString(COOKIE_KEY, null)

        override fun write(value: String): Boolean =
            preferences.edit().putString(COOKIE_KEY, value).commit()

        override fun remove(): Boolean =
            preferences.edit().remove(COOKIE_KEY).commit()
    }

    private class AndroidKeystoreCryptoEngine : SessionCryptoEngine {
        override fun encrypt(plaintext: ByteArray): EncryptedPayload {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            return EncryptedPayload(cipher.iv, cipher.doFinal(plaintext))
        }

        override fun decrypt(iv: ByteArray, ciphertext: ByteArray): ByteArray {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            return cipher.doFinal(ciphertext)
        }

        @Synchronized
        override fun deleteKey() {
            val store = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            if (store.containsAlias(KEY_ALIAS)) {
                store.deleteEntry(KEY_ALIAS)
            }
        }

        @Synchronized
        private fun getOrCreateKey(): SecretKey {
            val store = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
            generator.init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
            return generator.generateKey()
        }
    }

    private companion object {
        const val PREFERENCES_NAME = "session"
        const val COOKIE_KEY = "cookie"
        const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        const val KEY_ALIAS = "mydv_session_v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_TAG_BITS = 128

        @OptIn(ExperimentalEncodingApi::class)
        fun encodeBase64(bytes: ByteArray): String = Base64.Default.encode(bytes)

        @OptIn(ExperimentalEncodingApi::class)
        fun decodeBase64(encoded: String): ByteArray = Base64.Default.decode(encoded)
    }
}
