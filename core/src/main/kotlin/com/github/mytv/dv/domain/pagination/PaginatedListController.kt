package com.github.mytv.dv.domain.pagination

import com.github.mytv.dv.network.ApiException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class PageLoadError { NETWORK, LOGIN_REQUIRED, INVALID_RESPONSE, SERVICE, VERIFICATION_REQUIRED }

data class PaginatedListState<T>(
    val items: List<T> = emptyList(),
    val nextCursor: Long = 0,
    val hasMore: Boolean = true,
    val isLoading: Boolean = false,
    val error: PageLoadError? = null,
)

/** One instance per query/account; callers cancel its loading coroutine when leaving that scope. */
class PaginatedListController<T>(
    private val itemKey: (T) -> String,
    private val loadPage: suspend (Long) -> Page<T>,
) {
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow(PaginatedListState<T>())
    private var shouldRetryRefresh = false
    @Volatile private var nextPageJob: Job? = null
    val state: StateFlow<PaginatedListState<T>> = mutableState.asStateFlow()

    suspend fun refresh() {
        val currentJob = currentCoroutineContext()[Job]
        nextPageJob?.takeIf { it !== currentJob }?.cancel()
        mutex.withLock { load(isRefresh = true) }
    }

    suspend fun loadNextPage() {
        // Ignore repeated scroll events while a request is already in flight.
        if (!mutex.tryLock()) return
        try {
            coroutineScope {
                val job = launch(start = CoroutineStart.UNDISPATCHED) {
                    nextPageJob = coroutineContext[Job]
                    // The page footer also handles retries. Preserve the failed operation,
                    // even when the previous successful result had reached its last page.
                    if (mutableState.value.error != null) load(isRefresh = shouldRetryRefresh)
                    else if (mutableState.value.hasMore) load(isRefresh = false)
                }
                try {
                    job.join()
                } finally {
                    if (nextPageJob === job) nextPageJob = null
                }
            }
        } finally {
            mutex.unlock()
        }
    }

    private suspend fun load(isRefresh: Boolean) {
        val previous = mutableState.value
        val cursor = if (isRefresh) 0 else previous.nextCursor
        mutableState.value = previous.copy(isLoading = true, error = null)
        try {
            val page = loadPage(cursor)
            if (page.hasMore && page.nextCursor == cursor) throw ApiException.InvalidResponse()
            val items = if (isRefresh) page.items else previous.items + page.items
            mutableState.value = PaginatedListState(items.distinctBy(itemKey), page.nextCursor, page.hasMore)
            shouldRetryRefresh = false
        } catch (exception: CancellationException) {
            mutableState.value = previous.copy(isLoading = false)
            throw exception
        } catch (exception: ApiException) {
            shouldRetryRefresh = isRefresh
            val error = when (exception) {
                is ApiException.Network -> PageLoadError.NETWORK
                is ApiException.LoginRequired -> PageLoadError.LOGIN_REQUIRED
                is ApiException.InvalidResponse -> PageLoadError.INVALID_RESPONSE
                is ApiException.VerificationRequired -> PageLoadError.VERIFICATION_REQUIRED
                else -> PageLoadError.SERVICE
            }
            mutableState.value = previous.copy(isLoading = false, error = error)
        } catch (_: Exception) {
            shouldRetryRefresh = isRefresh
            mutableState.value = previous.copy(isLoading = false, error = PageLoadError.INVALID_RESPONSE)
        } finally {
            if (mutableState.value.isLoading) mutableState.value = mutableState.value.copy(isLoading = false)
        }
    }
}
