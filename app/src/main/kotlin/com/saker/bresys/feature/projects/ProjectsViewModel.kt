package com.saker.bresys.feature.projects

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.saker.bresys.core.data.ProjectDashboard
import com.saker.bresys.core.data.ProjectRepository
import com.saker.bresys.core.data.ProjectRepositoryState
import com.saker.bresys.core.di.AppContainer
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface ProjectsUiState {
  data object Loading : ProjectsUiState

  data object Empty : ProjectsUiState

  data class Content(val dashboard: ProjectDashboard, val fetchedAt: Instant) : ProjectsUiState
}

class ProjectsViewModel(private val repository: ProjectRepository) : ViewModel() {

  private val _refreshing = MutableStateFlow(false)
  val refreshing: StateFlow<Boolean> = _refreshing
  private var activeRefreshes = 0

  val uiState: StateFlow<ProjectsUiState> =
    repository.observe()
      .map { state ->
        when (state) {
          ProjectRepositoryState.Empty -> ProjectsUiState.Empty
          is ProjectRepositoryState.Cached -> ProjectsUiState.Content(state.dashboard, state.fetchedAt)
        }
      }
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ProjectsUiState.Loading)

  fun refresh(force: Boolean = false) {
    viewModelScope.launch {
      activeRefreshes += 1
      _refreshing.value = true
      try {
        repository.refresh(force)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        Unit
      } finally {
        activeRefreshes -= 1
        _refreshing.value = activeRefreshes > 0
      }
    }
  }

  companion object {
    fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
      initializer { ProjectsViewModel(repository = container.projects) }
    }
  }
}
