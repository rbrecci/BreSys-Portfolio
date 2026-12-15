package com.saker.bresys.feature.projects

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.saker.bresys.core.data.ProjectRepository
import com.saker.bresys.core.data.ProjectRepositoryState
import com.saker.bresys.core.di.AppContainer
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface ProjectDetailUiState {
  data object Loading : ProjectDetailUiState

  data object NotFound : ProjectDetailUiState

  data class Content(val detail: ProjectDetail, val fetchedAt: Instant) : ProjectDetailUiState
}

class ProjectDetailViewModel(
  private val repository: ProjectRepository,
  private val slug: String,
) : ViewModel() {

  val uiState: StateFlow<ProjectDetailUiState> =
    repository.observe()
      .map { state ->
        when (state) {
          ProjectRepositoryState.Empty -> ProjectDetailUiState.NotFound
          is ProjectRepositoryState.Cached -> {
            selectProjectDetail(state.dashboard, slug)?.let { ProjectDetailUiState.Content(it, state.fetchedAt) }
              ?: ProjectDetailUiState.NotFound
          }
        }
      }
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ProjectDetailUiState.Loading)

  init {
    refresh()
  }

  fun refresh(force: Boolean = false) {
    viewModelScope.launch {
      try {
        repository.refresh(force)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        Unit
      }
    }
  }

  companion object {
    fun factory(container: AppContainer, slug: String): ViewModelProvider.Factory = viewModelFactory {
      initializer { ProjectDetailViewModel(repository = container.projects, slug = slug) }
    }
  }
}
