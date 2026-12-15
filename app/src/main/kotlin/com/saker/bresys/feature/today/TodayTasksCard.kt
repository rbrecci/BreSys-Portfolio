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
import com.saker.bresys.core.data.Item
import com.saker.bresys.core.data.ItemRepository
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.items.TASK_KIND
import com.saker.bresys.core.items.TaskActions
import com.saker.bresys.core.items.buildBoard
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

private const val SHOWN_LIMIT = 5

data class TodayTasksUiState(
  val date: LocalDate,
  /** Atrasadas primeiro, depois as de hoje, no maximo `SHOWN_LIMIT`. */
  val shown: List<Item> = emptyList(),
  val extra: Int = 0,
  val inbox: Int = 0,
  val zombies: Int = 0,
  val busy: Set<String> = emptySet(),
)

class TodayTasksViewModel(
  private val actions: TaskActions,
  items: ItemRepository,
  private val clock: Clock,
  private val zone: ZoneId,
) : ViewModel() {

  private val today = flow { emit(LocalDate.now(clock.withZone(zone))) }

  private val busy = MutableStateFlow(emptySet<String>())

  @OptIn(ExperimentalCoroutinesApi::class)
  val uiState: StateFlow<TodayTasksUiState> =
    today
      .flatMapLatest { date ->
        combine(items.observeByKind(TASK_KIND), busy) { rows, busyIds ->
          val board = buildBoard(rows, date)
          val due = board.overdue + board.today
          TodayTasksUiState(
            date = date,
            shown = due.take(SHOWN_LIMIT),
            extra = (due.size - SHOWN_LIMIT).coerceAtLeast(0),
            inbox = board.inbox.size,
            zombies = board.zombies.size,
            busy = busyIds,
          )
        }
      }
      .stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        TodayTasksUiState(date = LocalDate.now(clock.withZone(zone))),
      )

  fun complete(item: Item) {
    if (item.id in busy.value) return
    busy.update { it + item.id }
    viewModelScope.launch {
      try {
        actions.complete(item)
      } finally {
        busy.update { it - item.id }
      }
    }
  }

  companion object {
    fun factory(container: AppContainer, zone: ZoneId): ViewModelProvider.Factory = viewModelFactory {
      initializer {
        TodayTasksViewModel(
          actions = container.taskActions,
          items = container.items,
          clock = container.clock,
          zone = zone,
        )
      }
    }
  }
}

@Composable
fun TodayTasksCard(container: AppContainer, onOpenTasks: () -> Unit) {
  val viewModel: TodayTasksViewModel = viewModel(factory = TodayTasksViewModel.factory(container, APP_ZONE))
  val state by viewModel.uiState.collectAsStateWithLifecycle()

  SectionCard(title = "Tarefas") {
    if (state.shown.isEmpty()) {
      Text(text = "Nada para hoje.", style = MaterialTheme.typography.bodyMedium)
    }
    state.shown.forEach { item ->
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Text(
          text = if (item.dueOn?.isBefore(state.date) == true) "${item.title} (atrasada)" else item.title,
          style = MaterialTheme.typography.bodyMedium,
          modifier = Modifier.weight(1f),
        )
        IconButton(onClick = { viewModel.complete(item) }, enabled = item.id !in state.busy) {
          Icon(Icons.Filled.Check, contentDescription = "Concluir ${item.title}")
        }
      }
    }
    if (state.extra > 0) {
      Text(text = "+${state.extra}", style = MaterialTheme.typography.bodySmall)
    }
    Text(text = "Caixa de entrada: ${state.inbox}", style = MaterialTheme.typography.bodySmall)
    if (state.zombies > 0) {
      Text(text = if (state.zombies == 1) "1 zumbi" else "${state.zombies} zumbis", style = MaterialTheme.typography.bodySmall)
    }
    TextButton(onClick = onOpenTasks) { Text("Ver todas") }
  }
}
