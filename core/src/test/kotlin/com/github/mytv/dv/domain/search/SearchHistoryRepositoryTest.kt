package com.github.mytv.dv.domain.search

import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class SearchHistoryRepositoryTest {
    @Test fun `record trims deduplicates and keeps newest twenty`() = runTest {
        val store = InMemorySearchHistoryStore()
        val repository = SearchHistoryRepository(store)
        repeat(25) { repository.recordSearch("query$it") }
        repository.recordSearch(" query10 ")
        assertEquals(20, repository.queries.value.size)
        assertEquals("query10", repository.queries.value.first())
        assertEquals(1, repository.queries.value.count { it == "query10" })
        assertFalse(repository.queries.value.contains("query0"))
        val restored = SearchHistoryRepository(store)
        restored.load()
        assertEquals(repository.queries.value, restored.queries.value)
    }

    @Test fun `remove and clear persist without affecting unrelated queries`() = runTest {
        val store = InMemorySearchHistoryStore()
        val repository = SearchHistoryRepository(store)
        repository.recordSearch("one"); repository.recordSearch("two")
        repository.removeSearch("one")
        assertEquals(listOf("two"), store.readQueries())
        repository.clearSearches()
        assertTrue(store.readQueries().isEmpty())
        assertTrue(repository.queries.value.isEmpty())
    }

    @Test fun `invalid queries never enter stored history`() = runTest {
        val store = InMemorySearchHistoryStore()
        val repository = SearchHistoryRepository(store)
        listOf(" ", "x".repeat(201), "injected\nquery").forEach { query ->
            assertFailsWith<IllegalArgumentException> { repository.recordSearch(query) }
        }
        assertTrue(store.readQueries().isEmpty())
    }

    @Test fun `concurrent recording does not lose entries`() = runTest {
        val repository = SearchHistoryRepository(InMemorySearchHistoryStore())
        coroutineScope { (1..15).map { launch { repository.recordSearch("q$it") } }.joinAll() }
        assertEquals((1..15).map { "q$it" }.toSet(), repository.queries.value.toSet())
    }

    @Test fun `failed write keeps displayed history and clear recovers unreadable data`() = runTest {
        var failRead = false
        var failWrite = false
        var stored = listOf("before")
        val repository = SearchHistoryRepository(object : SearchHistoryStore {
            override suspend fun readQueries(): List<String> { if (failRead) throw SearchHistoryStorageException(); return stored }
            override suspend fun writeQueries(queries: List<String>) { if (failWrite) throw SearchHistoryStorageException(); stored = queries }
        })
        repository.load()
        failWrite = true
        assertFailsWith<SearchHistoryStorageException> { repository.recordSearch("after") }
        assertEquals(listOf("before"), repository.queries.value)
        failRead = true; failWrite = false
        repository.clearSearches()
        assertTrue(stored.isEmpty())
    }
}
