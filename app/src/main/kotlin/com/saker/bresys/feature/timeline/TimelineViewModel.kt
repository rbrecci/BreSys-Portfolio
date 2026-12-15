package com.saker.bresys.feature.timeline

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.saker.bresys.core.body.MealInput
import com.saker.bresys.core.body.WeightInput
import com.saker.bresys.core.body.validateMeal
import com.saker.bresys.core.body.validateWeight
import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.data.EventRepository
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.events.TimelineFilter
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Periodo oferecido na tela. O recorte em `Instant` sai daqui mais o relogio. */
enum class TimelinePeriod(val label: String, val days: Long?) {
  TODAY("Hoje", 0),
  WEEK("7 dias", 7),
  MONTH("30 dias", 30),
  ALL("Tudo", null),
}

data class TimelineQuery(
  val types: Set<EventType> = emptySet(),
  val sources: Set<EventSource> = emptySet(),
  val statuses: Set<EventStatus> = setOf(EventStatus.CONFIRMED, EventStatus.PENDING),
  val period: TimelinePeriod = TimelinePeriod.WEEK,
  val text: String = "",
)

data class DayGroup(val date: LocalDate, val events: List<Event>)

data class TimelineUiState(
  val query: TimelineQuery = TimelineQuery(),
  val today: LocalDate = LocalDate.EPOCH,
  val groups: List<DayGroup> = emptyList(),
)

class TimelineViewModel(
  private val events: EventRepository,
  private val clock: Clock,
  private val zone: ZoneId,
  observationScope: CoroutineScope? = null,
) : ViewModel() {

  private val query = MutableStateFlow(TimelineQuery())

  @OptIn(ExperimentalCoroutinesApi::class)
  val uiState: StateFlow<TimelineUiState> =
    combine(query, query.flatMapLatest { events.observeTimeline(it.toFilter()) }) { current, list ->
        TimelineUiState(
          query = current,
          today = LocalDate.now(clock.withZone(zone)),
          groups = group(list),
        )
      }
      .stateIn(
        observationScope ?: viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        TimelineUiState(today = LocalDate.now(clock.withZone(zone))),
      )

  private fun TimelineQuery.toFilter(): TimelineFilter {
    val days = period.days
    val from =
      when {
        days == null -> null
        days == 0L -> LocalDate.now(clock.withZone(zone)).atStartOfDay(zone).toInstant()
        else -> clock.instant().minusSeconds(days * 86_400)
      }
    return TimelineFilter(
      types = types,
      sources = sources,
      statuses = statuses,
      from = from,
      query = text.trim().takeIf { it.isNotEmpty() },
    )
  }

  private fun group(list: List<Event>): List<DayGroup> =
    list
      .sortedByDescending { it.occurredAt }
      .groupBy { it.occurredAt.atZone(zone).toLocalDate() }
      .map { (date, dayEvents) -> DayGroup(date, dayEvents) }
      .sortedByDescending { it.date }

  fun setText(text: String) {
    query.value = query.value.copy(text = text)
  }

  fun setPeriod(period: TimelinePeriod) {
    query.value = query.value.copy(period = period)
  }

  fun toggleType(type: EventType) {
    val current = query.value.types
    query.value = query.value.copy(types = if (type in current) current - type else current + type)
  }

  fun toggleSource(source: EventSource) {
    val current = query.value.sources
    query.value = query.value.copy(sources = if (source in current) current - source else current + source)
  }

  fun toggleStatus(status: EventStatus) {
    val current = query.value.statuses
    query.value = query.value.copy(statuses = if (status in current) current - status else current + status)
  }

  fun clearFilters() {
    query.value = TimelineQuery(period = query.value.period)
  }

  fun canSaveEdit(event: Event, title: String, quantity: String): Boolean {
    val now = clock.instant()
    return when (event.type) {
      EventType.WEIGHT -> validateWeight(weightInput(event, quantity)).isValid
      EventType.MEAL -> validateMeal(
        MealInput(title, now.atZone(APP_ZONE).toLocalDate().toString()),
        now,
      ).isValid
      else -> true
    }
  }

  private fun weightInput(event: Event, quantity: String) = WeightInput(
    weightKg = quantity,
    waistCm = event.metadata["waist_cm"].orEmpty(),
    hipCm = event.metadata["hip_cm"].orEmpty(),
    chestCm = event.metadata["chest_cm"].orEmpty(),
  )

  fun edit(event: Event, title: String, quantity: String) {
    if (!canEdit(event) || !canSaveEdit(event, title, quantity)) return
    val correctedQuantity = when (event.type) {
      EventType.WEIGHT -> validateWeight(weightInput(event, quantity)).weightKg
      EventType.MEAL -> null
      else -> quantity.replace(',', '.').toDoubleOrNull()
    }
    val correctedUnit = when (event.type) {
      EventType.WEIGHT -> if (correctedQuantity == null) null else "kg"
      EventType.MEAL -> null
      else -> event.unit
    }
    viewModelScope.launch {
      events.update(event.copy(
        title = title.trim().takeIf { it.isNotEmpty() },
        quantity = correctedQuantity,
        unit = correctedUnit,
        updatedAt = clock.instant(),
      ))
    }
  }

  fun canEdit(event: Event): Boolean = event.source != EventSource.PLUGGY && event.source != EventSource.GITHUB

  companion object {
    fun factory(container: AppContainer, zone: ZoneId): ViewModelProvider.Factory = viewModelFactory {
      initializer { TimelineViewModel(events = container.events, clock = container.clock, zone = zone) }
    }
  }
}
