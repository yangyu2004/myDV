package com.github.mytv.dv.feature.search

import android.annotation.SuppressLint
import android.content.Context
import com.github.mytv.dv.domain.search.SearchHistoryStorageException
import com.github.mytv.dv.domain.search.SearchHistoryStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray

@SuppressLint("UseKtx")
class PreferencesSearchHistoryStore(context: Context) : SearchHistoryStore {
    private val appContext = context.applicationContext
    private val preferences by lazy { appContext.getSharedPreferences("search-history", Context.MODE_PRIVATE) }

    override suspend fun readQueries(): List<String> = withContext(Dispatchers.IO) {
        try {
            val raw = preferences.getString("queries", null) ?: return@withContext emptyList()
            if (raw.length > 100_000) throw SearchHistoryStorageException()
            val entries = JSONArray(raw)
            (0 until entries.length().coerceAtMost(100)).mapNotNull { entries.opt(it) as? String }
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: SearchHistoryStorageException) {
            throw exception
        } catch (_: Exception) {
            throw SearchHistoryStorageException()
        }
    }

    override suspend fun writeQueries(queries: List<String>): Unit = withContext(Dispatchers.IO) {
        try {
            if (!preferences.edit().putString("queries", JSONArray(queries).toString()).commit()) {
                throw SearchHistoryStorageException()
            }
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: SearchHistoryStorageException) {
            throw exception
        } catch (_: Exception) {
            throw SearchHistoryStorageException()
        }
    }
}
