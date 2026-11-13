package com.github.mytv.dv.feature.browser

import android.content.Context
import androidx.core.content.edit
import org.json.JSONObject

data class AccountInteractionSnapshot(
    val likedVideos: Map<String, Boolean> = emptyMap(),
    val collectedVideos: Map<String, Boolean> = emptyMap(),
    val followedUsers: Map<String, Boolean> = emptyMap(),
) {
    val isEmpty: Boolean
        get() = likedVideos.isEmpty() && collectedVideos.isEmpty() && followedUsers.isEmpty()
}

interface InteractionStateStore {
    fun read(accountId: String): AccountInteractionSnapshot
    fun write(accountId: String, snapshot: AccountInteractionSnapshot)
    fun clear(accountId: String)
}

class InMemoryInteractionStateStore : InteractionStateStore {
    private val lock = Any()
    private val snapshots = mutableMapOf<String, AccountInteractionSnapshot>()

    override fun read(accountId: String): AccountInteractionSnapshot = synchronized(lock) {
        if (accountId.isBlank()) AccountInteractionSnapshot()
        else snapshots[accountId] ?: AccountInteractionSnapshot()
    }

    override fun write(accountId: String, snapshot: AccountInteractionSnapshot) {
        synchronized(lock) {
            if (accountId.isBlank()) return
            snapshots[accountId] = AccountInteractionSnapshot(
                likedVideos = trimEntries(snapshot.likedVideos),
                collectedVideos = trimEntries(snapshot.collectedVideos),
                followedUsers = trimEntries(snapshot.followedUsers),
            )
        }
    }

    override fun clear(accountId: String) {
        synchronized(lock) {
            if (accountId.isBlank()) return
            snapshots.remove(accountId)
        }
    }

    companion object {
        internal const val MAX_ENTRIES_PER_MAP = 500

        internal fun trimEntries(source: Map<String, Boolean>): Map<String, Boolean> {
            if (source.size <= MAX_ENTRIES_PER_MAP) return LinkedHashMap(source)
            val result = LinkedHashMap<String, Boolean>(MAX_ENTRIES_PER_MAP)
            val skip = source.size - MAX_ENTRIES_PER_MAP
            var index = 0
            for ((key, value) in source) {
                if (index >= skip) {
                    result[key] = value
                }
                index++
            }
            return result
        }
    }
}

class PreferencesInteractionStateStore(context: Context) : InteractionStateStore {
    private val appContext = context.applicationContext
    private val lock = Any()

    private val prefs by lazy {
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    override fun read(accountId: String): AccountInteractionSnapshot = synchronized(lock) {
        val safeAccount = sanitizeAccountKey(accountId) ?: return AccountInteractionSnapshot()
        runCatching {
            val raw = prefs.getString(prefKey(safeAccount), null) ?: return AccountInteractionSnapshot()
            decodeSnapshot(raw)
        }.getOrDefault(AccountInteractionSnapshot())
    }

    override fun write(accountId: String, snapshot: AccountInteractionSnapshot) {
        synchronized(lock) {
            val safeAccount = sanitizeAccountKey(accountId) ?: return
            runCatching {
                val encoded = encodeSnapshot(snapshot)
                prefs.edit { putString(prefKey(safeAccount), encoded) }
            }
        }
    }

    override fun clear(accountId: String) {
        synchronized(lock) {
            val safeAccount = sanitizeAccountKey(accountId) ?: return
            runCatching {
                prefs.edit { remove(prefKey(safeAccount)) }
            }
        }
    }

    internal companion object {
        private const val PREFS_NAME = "mydv_douyin_interactions"
        private val SAFE_KEY_REGEX = Regex("[A-Za-z0-9_-]{1,256}")

        private fun prefKey(accountId: String): String = "acct_$accountId"

        private fun sanitizeAccountKey(accountId: String): String? =
            accountId.trim().takeIf { it.matches(SAFE_KEY_REGEX) }

        internal fun encodeSnapshot(snapshot: AccountInteractionSnapshot): String {
            val root = JSONObject()
            root.put("liked", mapToJson(InMemoryInteractionStateStore.trimEntries(snapshot.likedVideos)))
            root.put("collected", mapToJson(InMemoryInteractionStateStore.trimEntries(snapshot.collectedVideos)))
            root.put("followed", mapToJson(InMemoryInteractionStateStore.trimEntries(snapshot.followedUsers)))
            return root.toString()
        }

        internal fun decodeSnapshot(raw: String): AccountInteractionSnapshot {
            if (raw.isBlank()) return AccountInteractionSnapshot()
            val root = JSONObject(raw)
            return AccountInteractionSnapshot(
                likedVideos = jsonToMap(root.optJSONObject("liked")),
                collectedVideos = jsonToMap(root.optJSONObject("collected")),
                followedUsers = jsonToMap(root.optJSONObject("followed")),
            )
        }

        private fun mapToJson(map: Map<String, Boolean>): JSONObject {
            val obj = JSONObject()
            for ((key, value) in map) {
                if (key.matches(SAFE_KEY_REGEX)) {
                    obj.put(key, value)
                }
            }
            return obj
        }

        private fun jsonToMap(obj: JSONObject?): Map<String, Boolean> {
            if (obj == null) return emptyMap()
            val result = LinkedHashMap<String, Boolean>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (key.matches(SAFE_KEY_REGEX)) {
                    result[key] = obj.optBoolean(key, false)
                }
            }
            return InMemoryInteractionStateStore.trimEntries(result)
        }
    }
}
