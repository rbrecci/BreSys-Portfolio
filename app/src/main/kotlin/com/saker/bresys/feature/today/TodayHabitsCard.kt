package com.saker.bresys.feature.today

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.data.EventRepository
import com.saker.bresys.core.data.Item
import com.saker.bresys.core.data.ItemRepository
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.events.TimelineFilter
import com.saker.bresys.core.habits.HABIT_KIND
import com.saker.bresys.core.habits.HabitActions
import com.saker.bresys.core.habits.ROUTINE_KIND
import com.saker.bresys.core.habits.doneDaysOf
import com.saker.bresys.core.habits.doneStepsOn
import com.saker.bresys.core.habits.routineDoneDaysOf
import com.saker.bresys.core.habits.stepsOf
import com.saker.bresys.core.ui.SectionCard
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class RoutineProgress(val item: Item, val done: Int, val total: Int)

data class TodayHabitsUiState(
  val date: LocalDate,
  /** Habitos e rotinas feitos hoje, de um total de habitos mais rotinas. */
  val done: Int = 0,
  val total: Int = 0,
  /** Habitos ainda nao feitos hoje. */
  val pending: List<Item> = emptyList(),
  val routines: List<RoutineProgress> = emptyList(),
  val busy: Set<String> = emptySet(),
)

class TodayHabitsViewModel(
  private val actions: HabitActions,
  items: ItemRepository,
  events: EventRepository,
  private val clock: Clock,
  private val zone: ZoneId,
) : ViewModel() {

  private val today = flow { emit(LocalDate.now(clock.withZone(zone))) }

  private val busy = MutableStateFlow(emptySet<String>())

  @OptIn(ExperimentalCoroutinesApi::class)
  val uiState: StateFlow<TodayHabitsUiState> =
    today
      .flatMapLatest { date ->
        val filter =
          TimelineFilter(
            types = setOf(EventType.HABIT_CHECK),
            statuses = setOf(EventStatus.CONFIRMED),
            from = date.atStartOfDay(zone).toInstant(),
          )
        combine(
          items.observeByKind(HABIT_KIND),
          items.observeByKind(ROUTINE_KIND),
          events.observeTimeline(filter, limit = Int.MAX_VALUE),
          busy,
        ) { habits, routines, checks, busyIds ->
          val pending = habits.filter { date !in doneDaysOf(checks, it.id, zone) }
          val routineRows =
            routines.map { routine ->
              val steps = stepsOf(routine)
              RoutineProgress(routine, doneStepsOn(checks, routine.id, date, zone).count { it in steps.indices }, steps.size)
            }
          val routinesDone = routines.count { date in routineDoneDaysOf(checks, it.id, zone) }
          TodayHabitsUiState(
            date = date,
            done = habits.size - pending.size + routinesDone,
            total = habits.size + routines.size,
            pending = pending,
            routines = routineRows,
            busy = busyIds,
          )
        }
      }
      .stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        TodayHabitsUiState(date = LocalDate.now(clock.withZone(zone))),
      )

  fun mark(habit: Item) {
    if (habit.id in busy.value) return
    busy.update { it + habit.id }
    viewModelScope.launch {
      try {
        actions.toggleDay(habit, uiState.value.date)
      } finally {
        busy.update { it - habit.id }
      }
    }
  }

  companion object {
    fun factory(container: AppContainer, zone: ZoneId): ViewModelProvider.Factory = viewModelFactory {
      initializer {
        TodayHabitsViewModel(
          actions = container.habitActions,
          items = container.items,
          events = container.events,
          clock = container.clock,
          zone = zone,
        )
      }
    }
  }
}

@Composable
fun TodayHabitsCard(container: AppContainer, onOpenHabits: () -> Unit) {
  val viewModel: TodayHabitsViewModel = viewModel(factory = TodayHabitsViewModel.factory(container, APP_ZONE))
  val state by viewModel.uiState.collectAsStateWithLifecycle()

  SectionCard(title = "Hábitos") {
    Text(
      text = if (state.total == 0) "Nenhum hábito ainda." else "${state.done} de ${state.total} hoje",
      style = MaterialTheme.typography.bodyMedium,
    )
    state.pending.forEach { habit ->
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Text(text = habit.title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        IconButton(onClick = { viewModel.mark(habit) }, enabled = habit.id !in state.busy) {
          Icon(Icons.Filled.Check, contentDescription = "Marcar ${habit.title}")
        }
      }
    }
    state.routines.forEach { routine ->
      Text(
        text = "${routine.item.title}: ${routine.done} de ${routine.total}",
        style = MaterialTheme.typography.bodyMedium,
      )
    }
    TextButton(onClick = onOpenHabits) { Text("Abrir") }
  }
}
