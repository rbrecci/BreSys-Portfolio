package com.saker.bresys.feature.today

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.data.EventRepository
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.focus.FocusDaySummary
import com.saker.bresys.core.focus.FocusSession
import com.saker.bresys.core.focus.focusDaySummary
import com.saker.bresys.core.ui.SectionCard
import com.saker.bresys.core.ui.formatHour
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn

data class TodayFocusUiState(
  val date: LocalDate,
  val summary: FocusDaySummary = FocusDaySummary(sessions = 0, minutes = 0),
  val session: FocusSession? = null,
)

class TodayFocusViewModel(
  events: EventRepository,
  sessions: Flow<FocusSession?>,
  private val clock: Clock,
  private val zone: ZoneId,
) : ViewModel() {

  private val today = flow { emit(LocalDate.now(clock.withZone(zone))) }

  @OptIn(ExperimentalCoroutinesApi::class)
  val uiState: StateFlow<TodayFocusUiState> =
    today
      .flatMapLatest { date ->
        combine(events.observeDay(date), sessions) { day, session ->
          TodayFocusUiState(date = date, summary = focusDaySummary(day), session = session)
        }
      }
      .stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        TodayFocusUiState(date = LocalDate.now(clock.withZone(zone))),
      )

  companion object {
    fun factory(container: AppContainer, zone: ZoneId): ViewModelProvider.Factory = viewModelFactory {
      initializer {
        TodayFocusViewModel(
          events = container.events,
          sessions = container.appPrefs.observeFocusSession(),
          clock = container.clock,
          zone = zone,
        )
      }
    }
  }
}

@Composable
fun TodayFocusCard(container: AppContainer, onOpenFocus: () -> Unit) {
  val viewModel: TodayFocusViewModel = viewModel(factory = TodayFocusViewModel.factory(container, APP_ZONE))
  val state by viewModel.uiState.collectAsStateWithLifecycle()

  SectionCard(title = "Foco") {
    Text(
      text = "Hoje: ${state.summary.sessions} sessões, ${state.summary.minutes} min",
      style = MaterialTheme.typography.bodyMedium,
    )
    state.session?.let { session ->
      Text(
        text = "Foco em andamento até ${session.endsAt.formatHour()}",
        style = MaterialTheme.typography.bodyMedium,
      )
    }
    TextButton(onClick = onOpenFocus) {
      Text(if (state.session == null) "Iniciar foco" else "Abrir foco")
    }
  }
}
