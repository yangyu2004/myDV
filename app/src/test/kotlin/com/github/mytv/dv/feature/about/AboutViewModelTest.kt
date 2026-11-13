package com.github.mytv.dv.feature.about

import androidx.lifecycle.ViewModelStore
import com.github.mytv.dv.domain.update.RepositoryRelease
import com.github.mytv.dv.network.ApiException
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*

@OptIn(ExperimentalCoroutinesApi::class)
class AboutViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val store = ViewModelStore()
    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun close() { store.clear(); Dispatchers.resetMain() }

    @Test fun repeatedClicksAreDeduplicatedAndClosingCancelsThePendingCheck() = runTest(dispatcher) {
        var calls = 0
        var cancelled = false
        val model = AboutViewModel {
            calls++
            try { awaitCancellation() } finally { cancelled = true }
        }
        store.put("about", model)
        model.checkForRelease(); model.checkForRelease(); runCurrent()
        assertEquals(1, calls); assertTrue(model.state.value.isChecking)
        model.dismiss(); runCurrent()
        assertTrue(cancelled); assertFalse(model.state.value.isChecking); assertFalse(model.state.value.hasChecked)
    }
    @Test fun rateLimitCanRetryWithoutLeakingResponseAndFindARelease() = runTest(dispatcher) {
        var calls = 0
        val model = AboutViewModel {
            if (calls++ == 0) throw ApiException.Http(429)
            RepositoryRelease("v1", "发布", "内容", "https://github.com/yangyu2004/myDV/releases/tag/v1")
        }
        store.put("about", model)
        model.checkForRelease(); runCurrent()
        assertEquals("检查过于频繁，请稍后重试", model.state.value.error)
        model.checkForRelease(); runCurrent()
        assertEquals("v1", model.state.value.release?.tagName); assertNull(model.state.value.error)
        model.dismiss(); assertNull(model.state.value.release)
    }
}
