package com.saker.bresys.feature.today

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.saker.bresys.core.data.EventRepository
import com.saker.bresys.core.data.Item
import com.saker.bresys.core.data.ReminderKind
import com.saker.bresys.core.data.ReminderRepository
import com.saker.bresys.core.data.SyncQueue
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.hydration.WaterGoalReason
import com.saker.bresys.core.hydration.WaterGoalRepository
import com.saker.bresys.core.items.AgendaNotice
import com.saker.bresys.core.items.AgendaPlanner
import com.saker.bresys.core.notify.CupRecorder
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class TodayUiState(
  val date: LocalDate,
  val waterTotal: Double = 0.0,
  val waterTarget: Double? = null,
  val waterGoalReason: WaterGoalReason? = null,
  val waterUnit: String = "ml",
  val stepQuantity: Double = 500.0,
  val reminderEnabled: Boolean = false,
  val countsByType: List<TypeCount> = emptyList(),
  val pending: List<Event> = emptyList(),
  val syncPending: Int = 0,
  val upcoming: List<AgendaNotice> = emptyList(),
) {
  /** Fracao da meta, limitada a 1 para a barra nao estourar em dia de muita agua. */
  val waterFraction: Float
    get() {
      val target = waterTarget ?: return 0f
      if (target <= 0.0) return 0f
      return (waterTotal / target).coerceIn(0.0, 1.0).toFloat()
    }

  val waterRemaining: Double
    get() = ((waterTarget ?: 0.0) - waterTotal).coerceAtLeast(0.0)
}

data class TypeCount(val type: EventType, val count: Int)

class TodayViewModel(
  private val events: EventRepository,
  private val reminders: ReminderRepository,
  private val syncQueue: SyncQueue,
  private val cupRecorder: CupRecorder,
  private val clock: Clock,
  private val zone: ZoneId,
  private val waterGoals: WaterGoalRepository,
  private val refreshWeather: suspend () -> Unit,
  private val datedItems: Flow<List<Item>> = flowOf(emptyList()),
  private val onTaskConfirmed: suspend (Event) -> Unit = {},
  scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : ViewModel(scope) {

  // O dia e lido a cada inscricao, e nao na criacao: o ViewModel vive com a Activity,
  // e o app deixado aberto a noite mostrava de manha o total de ontem.
  private val today = flow { emit(LocalDate.now(clock.withZone(zone))) }
  private val water = combine(
    reminders.observeAll().map { all -> all.firstOrNull { it.kind == ReminderKind.WATER } },
    waterGoals.observe(),
  ) { reminder, hydration -> reminder to hydration }

  @OptIn(ExperimentalCoroutinesApi::class)
  val uiState: StateFlow<TodayUiState> =
    today.flatMapLatest { date ->
      combine(
        events.observeDailyTotal(EventType.WATER, date),
        events.observeDay(date),
        water,
        syncQueue.observePendingCount(),
        datedItems,
      ) { total, dayEvents, water, syncPending, dated ->
        val (reminder, hydration) = water
        TodayUiState(
          date = date,
          waterTotal = total,
          waterTarget = hydration.goal.effectiveMl,
          waterGoalReason = hydration.goal.reason,
          waterUnit = reminder?.stepUnit ?: "ml",
          stepQuantity = reminder?.stepQuantity ?: 500.0,
          reminderEnabled = reminder?.enabled == true,
          countsByType =
            dayEvents
              .filter { it.status == EventStatus.CONFIRMED }
              .groupingBy { it.type }
              .eachCount()
              .map { (type, count) -> TypeCount(type, count) }
              .sortedByDescending { it.count },
          pending = dayEvents.filter { it.status == EventStatus.PENDING }.sortedByDescending { it.occurredAt },
          syncPending = syncPending,
          upcoming = AgendaPlanner.upcoming(dated, date),
        )
      }
    }
      .stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        TodayUiState(date = LocalDate.now(clock.withZone(zone))),
      )

  fun onEnter() {
    viewModelScope.launch {
      if (waterGoals.readSnapshot().adaptiveEnabled) refreshWeather()
    }
  }

  fun recordCup() {
    viewModelScope.launch { cupRecorder.recordCup() }
  }

  fun confirm(id: String) {
    viewModelScope.launch {
      // Item primeiro: a queda no meio deixa item e pendente, e o toque seguinte regrava o mesmo item.
      uiState.value.pending.firstOrNull { it.id == id }?.let { onTaskConfirmed(it) }
      events.confirm(id)
    }
  }

  fun dismiss(id: String) {
    viewModelScope.launch { events.dismiss(id) }
  }

  companion object {
    fun factory(container: AppContainer, zone: ZoneId): ViewModelProvider.Factory = viewModelFactory {
      initializer {
        TodayViewModel(
          events = container.events,
          reminders = container.reminders,
          syncQueue = container.syncQueue,
          cupRecorder = container.cupRecorder,
          clock = container.clock,
          zone = zone,
          waterGoals = container.waterGoals,
          refreshWeather = { container.weather.refresh() },
          datedItems = container.items.observeDated(),
          onTaskConfirmed = container.taskActions::createFromConfirmedEvent,
        )
      }
    }
  }
}
