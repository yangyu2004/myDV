package com.github.mytv.dv.domain.search

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

interface SearchHistoryStore {
    suspend fun readQueries(): List<String>
    suspend fun writeQueries(queries: List<String>)
}

class InMemorySearchHistoryStore : SearchHistoryStore {
    private var queries: List<String> = emptyList()
    override suspend fun readQueries() = queries
    override suspend fun writeQueries(queries: List<String>) { this.queries = queries.toList() }
}

class SearchHistoryStorageException : Exception("Search history storage unavailable")

/** Device-local history: newest first, exact deduplication, bounded to 20 queries. */
class SearchHistoryRepository(private val store: SearchHistoryStore) {
    private val mutex = Mutex()
    private val mutableQueries = MutableStateFlow<List<String>>(emptyList())
    val queries = mutableQueries.asStateFlow()

    suspend fun load() = mutex.withLock { mutableQueries.value = normalize(store.readQueries()) }

    suspend fun recordSearch(query: String) = mutate { previous ->
        val trimmed = query.trim()
        require(isValid(trimmed)) { "Invalid search query" }
        listOf(trimmed) + previous
    }

    suspend fun removeSearch(query: String) = mutate { it.filterNot { saved -> saved == query } }
    suspend fun clearSearches() = mutex.withLock {
        store.writeQueries(emptyList())
        mutableQueries.value = emptyList()
    }

    private suspend fun mutate(transform: (List<String>) -> List<String>) = mutex.withLock {
        val updated = normalize(transform(normalize(store.readQueries())))
        store.writeQueries(updated)
        mutableQueries.value = updated
    }

    private fun normalize(queries: List<String>) = queries.map(String::trim).filter(::isValid).distinct().take(MAX_QUERIES)
    private fun isValid(query: String) = query.isNotBlank() && query.length <= 200 && query.none { it.isISOControl() }
    private companion object { const val MAX_QUERIES = 20 }
}
