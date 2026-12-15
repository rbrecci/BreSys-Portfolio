package com.saker.bresys.feature.habits

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.saker.bresys.core.data.EventRepository
import com.saker.bresys.core.data.Item
import com.saker.bresys.core.data.ItemRepository
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.events.TimelineFilter
import com.saker.bresys.core.habits.HABIT_KIND
import com.saker.bresys.core.habits.HabitActions
import com.saker.bresys.core.habits.HabitStrength
import com.saker.bresys.core.habits.PER_WEEK_KEY
import com.saker.bresys.core.habits.ROUTINE_KIND
import com.saker.bresys.core.habits.WeekConsistency
import com.saker.bresys.core.habits.doneDaysOf
import com.saker.bresys.core.habits.doneStepsOn
import com.saker.bresys.core.habits.habitPairs
import com.saker.bresys.core.habits.habitStrength
import com.saker.bresys.core.habits.routineDoneDaysOf
import com.saker.bresys.core.habits.stepsOf
import com.saker.bresys.core.habits.weeklyConsistency
import com.saker.bresys.core.habits.weeklyTarget
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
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

// Os 90 dias da forca mais a janela de 7 dias da formula do primeiro dia avaliado.
private const val HISTORY_DAYS = 95L

private const val CONSISTENCY_WEEKS = 12
private const val MAX_PAIRS = 3

private val BrLocale = Locale.forLanguageTag("pt-BR")

data class DayMark(val day: LocalDate, val done: Boolean)

enum class GridCell { DONE, MISSED, EMPTY }

data class ConsistencyState(
  /** Doze semanas, da mais antiga para a atual. */
  val weeks: List<WeekConsistency>,
  val doneDays: Set<LocalDate>,
  val today: LocalDate,
) {
  // Antes do primeiro dia feito o habito ainda nao existia, entao nao e dia perdido.
  private val firstDay = doneDays.filter { !it.isAfter(today) }.minOrNull()

  /** So semanas completas contam, a atual ainda esta aberta. */
  val hitWeeks: Int = weeks.count { it.complete && it.hit }

  fun cellOf(day: LocalDate): GridCell =
    when {
      firstDay == null || day.isAfter(today) || day.isBefore(firstDay) -> GridCell.EMPTY
      day in doneDays -> GridCell.DONE
      else -> GridCell.MISSED
    }
}

data class HabitPairState(
  val firstTitle: String,
  val secondTitle: String,
  val phi: Double,
  val text: String,
)

data class StepState(val index: Int, val label: String, val done: Boolean)

data class HabitCardState(
  val item: Item,
  /** Nulo enquanto nao ha nenhum dia feito. */
  val strength: HabitStrength?,
  val doneToday: Boolean,
  /** Sete dias, do mais antigo para hoje. Nunca traz dia futuro. */
  val week: List<DayMark>,
  /** Dias feitos da semana atual, de segunda ate hoje. */
  val weekCount: Int,
  /** Meta semanal de 1 a 7. */
  val perWeek: Int,
  val consistency: ConsistencyState,
  /** Vazio para habito. Para rotina, os passos na ordem escrita com o estado de hoje. */
  val steps: List<StepState> = emptyList(),
)

data class HabitsUiState(
  val today: LocalDate,
  val habits: List<HabitCardState> = emptyList(),
  val routines: List<HabitCardState> = emptyList(),
  /** Ate 3 pares de habitos e rotinas que andam juntos, do indice mais forte para o mais fraco. */
  val pairs: List<HabitPairState> = emptyList(),
  /** Ids com uma acao em andamento: o segundo toque nesses ids e ignorado. */
  val busy: Set<String> = emptySet(),
)

class HabitsViewModel(
  private val actions: HabitActions,
  private val items: ItemRepository,
  events: EventRepository,
  private val clock: Clock,
  private val zone: ZoneId,
) : ViewModel() {

  // O dia e lido a cada inscricao, como em Hoje: a virada da meia-noite so vale na proxima.
  private val today = flow { emit(LocalDate.now(clock.withZone(zone))) }

  private val busy = MutableStateFlow(emptySet<String>())

  @OptIn(ExperimentalCoroutinesApi::class)
  val uiState: StateFlow<HabitsUiState> =
    today
      .flatMapLatest { date ->
        val filter =
          TimelineFilter(
            types = setOf(EventType.HABIT_CHECK),
            statuses = setOf(EventStatus.CONFIRMED),
            from = date.minusDays(HISTORY_DAYS).atStartOfDay(zone).toInstant(),
          )
        combine(
          items.observeByKind(HABIT_KIND),
          items.observeByKind(ROUTINE_KIND),
          events.observeTimeline(filter, limit = Int.MAX_VALUE),
          busy,
        ) { habits, routines, checks, busyIds ->
          val habitCards = habits.map { cardOf(it, checks, date) }
          val routineCards = routines.map { cardOf(it, checks, date) }
          HabitsUiState(
            today = date,
            habits = habitCards,
            routines = routineCards,
            pairs = pairsOf(habitCards + routineCards, date),
            busy = busyIds,
          )
        }
      }
      .stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        HabitsUiState(today = LocalDate.now(clock.withZone(zone))),
      )

  private fun cardOf(item: Item, checks: List<Event>, date: LocalDate): HabitCardState {
    val routine = item.kind == ROUTINE_KIND
    val days = if (routine) routineDoneDaysOf(checks, item.id, zone) else doneDaysOf(checks, item.id, zone)
    val perWeek = item.data[PER_WEEK_KEY]?.toIntOrNull()
    val strength = habitStrength(days, perWeek, date)
    val doneSteps = if (routine) doneStepsOn(checks, item.id, date, zone) else emptySet()
    val weeks = weeklyConsistency(days, date, weeks = CONSISTENCY_WEEKS, perWeek = perWeek)
    return HabitCardState(
      item = item,
      strength = strength,
      doneToday = strength?.doneToday == true,
      week = (6L downTo 0L).map { back -> date.minusDays(back).let { DayMark(it, it in days) } },
      weekCount = weeks.last().count,
      perWeek = weeklyTarget(perWeek),
      consistency = ConsistencyState(weeks, days, date),
      steps = if (routine) stepsOf(item).mapIndexed { index, label -> StepState(index, label, index in doneSteps) } else emptyList(),
    )
  }

  private fun pairsOf(cards: List<HabitCardState>, date: LocalDate): List<HabitPairState> {
    val titles = cards.associate { it.item.id to it.item.title }
    val series = cards.associate { it.item.id to it.consistency.doneDays }
    return habitPairs(series, date).take(MAX_PAIRS).map { pair ->
      val first = titles.getValue(pair.firstId)
      val second = titles.getValue(pair.secondId)
      HabitPairState(first, second, pair.phi, pairText(first, second, pair.phi))
    }
  }

  fun toggleDay(habit: Item, day: LocalDate) {
    guarded(habit.id) { actions.toggleDay(habit, day) }
  }

  fun toggleStep(routine: Item, index: Int) {
    guarded(routine.id) { actions.toggleStep(routine, uiState.value.today, index) }
  }

  fun archive(item: Item) {
    guarded(item.id) { items.archive(item.id) }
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
    // O sinal e escrito a mao porque alguns locales formatam o negativo com o sinal de menos tipografico.
    internal fun pairText(first: String, second: String, phi: Double): String {
      val index = (if (phi < 0) "-" else "") + String.format(BrLocale, "%.2f", abs(phi))
      return if (phi > 0) {
        "$first e $second costumam acontecer no mesmo dia (índice $index)."
      } else {
        "Nos dias em que você faz $first, costuma pular $second (índice $index)."
      }
    }

    fun factory(container: AppContainer, zone: ZoneId): ViewModelProvider.Factory = viewModelFactory {
      initializer {
        HabitsViewModel(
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
