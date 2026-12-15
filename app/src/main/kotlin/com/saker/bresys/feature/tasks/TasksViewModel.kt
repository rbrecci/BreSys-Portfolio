package com.saker.bresys.feature.tasks

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.saker.bresys.core.data.Item
import com.saker.bresys.core.data.ItemRepository
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.items.CompletionReceipt
import com.saker.bresys.core.items.TASK_KIND
import com.saker.bresys.core.items.TaskActions
import com.saker.bresys.core.items.TaskBoard
import com.saker.bresys.core.items.buildBoard
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

const val UNDO_WINDOW_MS = 6_000L

data class TasksUiState(
  val today: LocalDate,
  val board: TaskBoard = buildBoard(emptyList(), today),
  /** Ids com uma acao em andamento: o segundo toque nesses ids e ignorado. */
  val busy: Set<String> = emptySet(),
)

data class CompletionNotice(val title: String, val receipt: CompletionReceipt)

class TasksViewModel(
  private val actions: TaskActions,
  private val items: ItemRepository,
  private val clock: Clock,
  private val zone: ZoneId,
) : ViewModel() {

  // O dia e lido a cada inscricao, como em Hoje: a virada da meia-noite so vale na proxima.
  private val today = flow { emit(LocalDate.now(clock.withZone(zone))) }

  private val busy = MutableStateFlow(emptySet<String>())

  private val _notice = MutableStateFlow<CompletionNotice?>(null)
  val notice: StateFlow<CompletionNotice?> = _notice

  private var expiry: Job? = null

  @OptIn(ExperimentalCoroutinesApi::class)
  val uiState: StateFlow<TasksUiState> =
    today
      .flatMapLatest { date ->
        combine(items.observeByKind(TASK_KIND), busy) { rows, busyIds ->
          TasksUiState(today = date, board = buildBoard(rows, date), busy = busyIds)
        }
      }
      .stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        TasksUiState(today = LocalDate.now(clock.withZone(zone))),
      )

  fun quickAdd(title: String) {
    viewModelScope.launch { actions.quickAdd(title) }
  }

  fun complete(item: Item) {
    guarded(item.id) {
      val receipt = actions.complete(item)
      announce(CompletionNotice(item.title, receipt))
    }
  }

  fun undo(receipt: CompletionReceipt) {
    _notice.value = null
    expiry?.cancel()
    guarded(receipt.original.id) { actions.undo(receipt) }
  }

  fun postpone(item: Item) {
    guarded(item.id) { actions.postpone(item) }
  }

  fun giveUp(item: Item) {
    guarded(item.id) { items.archive(item.id) }
  }

  /** Chamado quando a barra some por outro motivo que nao o tempo, sem apagar um aviso mais novo. */
  fun dismissNotice(notice: CompletionNotice) {
    _notice.compareAndSet(notice, null)
  }

  private fun announce(notice: CompletionNotice) {
    _notice.value = notice
    expiry?.cancel()
    expiry =
      viewModelScope.launch {
        delay(UNDO_WINDOW_MS)
        _notice.compareAndSet(notice, null)
      }
  }

  private fun guarded(id: String, block: suspend () -> Unit) {
    if (id in busy.value) return
    busy.update { it + id }
    viewModelScope.launch {
      try {
        block()
      } finally {
        busy.update { it - id }
      }
    }
  }

  companion object {
    fun factory(container: AppContainer, zone: ZoneId): ViewModelProvider.Factory = viewModelFactory {
      initializer {
        TasksViewModel(
          actions = container.taskActions,
          items = container.items,
          clock = container.clock,
          zone = zone,
        )
      }
    }
  }
}
