package com.github.mytv.dv.domain.pagination

import com.github.mytv.dv.network.ApiException
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class PaginatedListControllerTest {
    @Test fun `pagination merges unique items and stops at end`() = runTest {
        val cursors = mutableListOf<Long>()
        val controller = PaginatedListController<String>({ it }) { cursor ->
            cursors += cursor
            if (cursor == 0L) Page(listOf("a", "b"), 20, true) else Page(listOf("b", "c"), 40, false)
        }
        controller.refresh()
        controller.loadNextPage()
        controller.loadNextPage()
        assertEquals(listOf(0L, 20L), cursors)
        assertEquals(listOf("a", "b", "c"), controller.state.value.items)
        assertFalse(controller.state.value.hasMore)
    }

    @Test fun `failure preserves items and cursor for retry`() = runTest {
        var fail = true
        val controller = PaginatedListController<String>({ it }) { cursor ->
            if (cursor > 0 && fail) throw ApiException.Network()
            Page(listOf(if (cursor == 0L) "a" else "b"), cursor + 20, true)
        }
        controller.refresh()
        controller.loadNextPage()
        assertEquals(listOf("a"), controller.state.value.items)
        assertEquals(20, controller.state.value.nextCursor)
        assertEquals(PageLoadError.NETWORK, controller.state.value.error)
        fail = false
        controller.loadNextPage()
        assertEquals(listOf("a", "b"), controller.state.value.items)
        assertNull(controller.state.value.error)
    }

    @Test fun `repeated load events do not start concurrent requests`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var requests = 0
        val controller = PaginatedListController<String>({ it }) {
            requests++
            gate.await()
            Page(listOf("a"), 20, true)
        }
        val first = launch { controller.loadNextPage() }
        runCurrent()
        controller.loadNextPage()
        assertEquals(1, requests)
        gate.complete(Unit)
        first.join()
    }

    @Test fun `cancellation restores idle state and allows retry`() = runTest {
        var suspendRequest = true
        val controller = PaginatedListController<String>({ it }) {
            if (suspendRequest) awaitCancellation()
            Page(listOf("a"), 20, false)
        }
        val job = launch { controller.refresh() }
        runCurrent()
        assertTrue(controller.state.value.isLoading)
        job.cancelAndJoin()
        assertFalse(controller.state.value.isLoading)
        assertNull(controller.state.value.error)
        suspendRequest = false
        controller.refresh()
        assertEquals(listOf("a"), controller.state.value.items)
    }

    @Test fun `nonadvancing cursor is surfaced instead of looping forever`() = runTest {
        val controller = PaginatedListController<String>({ it }) { Page(listOf("a"), 0, true) }
        controller.refresh()
        assertEquals(PageLoadError.INVALID_RESPONSE, controller.state.value.error)
        assertFalse(controller.state.value.isLoading)
    }

    @Test fun `refresh replaces previous result and resets cursor`() = runTest {
        var refreshed = false
        val controller = PaginatedListController<String>({ it }) { cursor ->
            Page(listOf(if (refreshed) "new" else "old-$cursor"), cursor + 20, true)
        }
        controller.refresh()
        controller.loadNextPage()
        refreshed = true
        controller.refresh()
        assertEquals(listOf("new"), controller.state.value.items)
        assertEquals(20, controller.state.value.nextCursor)
    }
    @Test fun `retry after failed refresh of exhausted list reloads first page`() = runTest {
        val cursors = mutableListOf<Long>()
        var failing = false
        var replacement = false
        val controller = PaginatedListController<String>({ it }) { cursor ->
            cursors += cursor
            if (failing) throw ApiException.Network()
            Page(listOf(if (replacement) "replacement" else "original"), 20, false)
        }
        controller.refresh()
        failing = true
        controller.refresh()
        assertEquals(listOf("original"), controller.state.value.items)
        assertFalse(controller.state.value.hasMore)
        failing = false
        replacement = true
        controller.loadNextPage()
        assertEquals(listOf(0L, 0L, 0L), cursors)
        assertEquals(listOf("replacement"), controller.state.value.items)
        assertNull(controller.state.value.error)
        controller.loadNextPage()
        assertEquals(3, cursors.size)
    }

    @Test fun `failed refresh retry replaces old pages instead of appending next cursor`() = runTest {
        val cursors = mutableListOf<Long>()
        var failing = false
        var replacement = false
        val controller = PaginatedListController<String>({ it }) { cursor ->
            cursors += cursor
            if (failing) throw ApiException.Http(503)
            Page(listOf(if (replacement) "new-$cursor" else "old-$cursor"), cursor + 20, true)
        }
        controller.refresh()
        controller.loadNextPage()
        failing = true
        controller.refresh()
        failing = false
        replacement = true
        controller.loadNextPage()
        assertEquals(listOf(0L, 20L, 0L, 0L), cursors)
        assertEquals(listOf("new-0"), controller.state.value.items)
        controller.loadNextPage()
        assertEquals(listOf("new-0", "new-20"), controller.state.value.items)
    }

    @Test fun `canceling failed refresh retry preserves retry operation and error`() = runTest {
        var requests = 0
        val controller = PaginatedListController<String>({ it }) { cursor ->
            requests++
            when (requests) {
                1 -> Page(listOf("old"), 20, false)
                2 -> throw ApiException.Network()
                3 -> awaitCancellation()
                else -> { assertEquals(0L, cursor); Page(listOf("new"), 20, false) }
            }
        }
        controller.refresh()
        controller.refresh()
        val retry = launch { controller.loadNextPage() }
        runCurrent()
        assertTrue(controller.state.value.isLoading)
        retry.cancelAndJoin()
        assertEquals(PageLoadError.NETWORK, controller.state.value.error)
        assertEquals(listOf("old"), controller.state.value.items)
        controller.loadNextPage()
        assertEquals(listOf("new"), controller.state.value.items)
        assertNull(controller.state.value.error)
    }

    @Test fun `refresh preempts slow in flight pagination instead of blocking`() = runTest {
        var nextCancelled = false
        val controller = PaginatedListController<String>({ it }) { cursor ->
            if (cursor == 0L) {
                Page(listOf("fresh"), 20, true)
            } else {
                try {
                    awaitCancellation()
                } finally {
                    nextCancelled = true
                }
            }
        }
        controller.refresh()
        val slowNext = launch { controller.loadNextPage() }
        runCurrent()
        assertTrue(controller.state.value.isLoading)

        controller.refresh()
        slowNext.join()
        assertTrue(nextCancelled)
        assertEquals(listOf("fresh"), controller.state.value.items)
        assertFalse(controller.state.value.isLoading)
    }

    @Test fun `unexpected illegal argument error converges to invalid response without crashing scope`() = runTest {
        val controller = PaginatedListController<String>({ it }) {
            throw IllegalArgumentException("bad cursor")
        }
        controller.refresh()
        assertEquals(PageLoadError.INVALID_RESPONSE, controller.state.value.error)
        assertFalse(controller.state.value.isLoading)
    }

}
