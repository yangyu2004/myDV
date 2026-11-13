package com.github.mytv.dv.feature.about

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.mytv.dv.domain.update.RepositoryRelease
import com.github.mytv.dv.network.ApiException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class AboutUiState(
    val isChecking: Boolean = false,
    val hasChecked: Boolean = false,
    val release: RepositoryRelease? = null,
    val error: String? = null,
)

internal class AboutViewModel(private val fetchRelease: suspend () -> RepositoryRelease?) : ViewModel() {
    private val mutableState = MutableStateFlow(AboutUiState())
    val state = mutableState.asStateFlow()
    private var checkJob: Job? = null

    fun checkForRelease() {
        if (checkJob?.isActive == true) return
        checkJob = viewModelScope.launch {
            mutableState.value = AboutUiState(isChecking = true)
            try {
                mutableState.value = AboutUiState(hasChecked = true, release = fetchRelease())
            } catch (exception: CancellationException) { throw exception
            } catch (exception: ApiException) {
                mutableState.value = AboutUiState(error = if (exception is ApiException.Http && exception.statusCode in listOf(403, 429))
                    "检查过于频繁，请稍后重试" else "无法读取发布信息，请重试")
            }
        }
    }

    fun dismiss() {
        checkJob?.cancel()
        checkJob = null
        mutableState.value = AboutUiState()
    }
}
