package com.saker.bresys.feature.insights

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.saker.bresys.core.data.EventRepository
import com.saker.bresys.core.data.ProjectRepository
import com.saker.bresys.core.data.ProjectRepositoryState
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.events.TimelineFilter
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface InsightsUiState {
  data object Loading : InsightsUiState

  data class Content(
    val weekday: WeekdayProductivity?,
    val sleep: SleepVsContributions?,
    val githubCachedAt: Instant?,
  ) : InsightsUiState
}

class InsightsViewModel(
  private val events: EventRepository,
  private val projects: ProjectRepository,
  private val clock: Clock,
  private val zone: ZoneId,
) : ViewModel() {

  val uiState: StateFlow<InsightsUiState> = flow {
    val now = clock.instant()
    val from = now.atZone(zone).toLocalDate().minusDays(364).atStartOfDay(zone).toInstant()
    val sleepFilter = TimelineFilter(
      types = setOf(EventType.SLEEP),
      statuses = setOf(EventStatus.CONFIRMED),
      from = from,
    )
    emitAll(
      combine(projects.observe(), events.observeTimeline(sleepFilter, limit = Int.MAX_VALUE)) { github, sleep ->
        when (github) {
          ProjectRepositoryState.Empty -> InsightsUiState.Content(weekday = null, sleep = null, githubCachedAt = null)
          is ProjectRepositoryState.Cached -> {
            val today = clock.instant().atZone(zone).toLocalDate()
            val githubDays = github.dashboard.githubDays
            InsightsUiState.Content(
              weekday = weekdayProductivity(githubDays, today),
              sleep = sleepVsContributions(sleep, githubDays, zone, today),
              githubCachedAt = github.fetchedAt,
            )
          }
        }
      },
    )
  }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), InsightsUiState.Loading)

  fun refresh() {
    viewModelScope.launch {
      try {
        projects.refresh(force = false)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        Unit
      }
    }
  }

  companion object {
    fun factory(container: AppContainer, zone: ZoneId): ViewModelProvider.Factory = viewModelFactory {
      initializer { InsightsViewModel(container.events, container.projects, container.clock, zone) }
    }
  }
}
