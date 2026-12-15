package com.saker.bresys.feature.today

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.saker.bresys.core.data.EventRepository
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.events.quickScaleEvent
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class LastScale(val value: Int, val at: Instant)

data class MoodEnergyUiState(val mood: LastScale? = null, val energy: LastScale? = null)

class MoodEnergyViewModel(
  private val events: EventRepository,
  private val clock: Clock,
  private val zone: ZoneId,
) : ViewModel() {

  private val today = flow { emit(LocalDate.now(clock.withZone(zone))) }

  @OptIn(ExperimentalCoroutinesApi::class)
  val uiState: StateFlow<MoodEnergyUiState> =
    today
      .flatMapLatest { date ->
        events.observeDay(date).map { day ->
          val confirmed = day.filter { it.status == EventStatus.CONFIRMED }
          MoodEnergyUiState(mood = lastOf(confirmed, EventType.MOOD), energy = lastOf(confirmed, EventType.ENERGY))
        }
      }
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MoodEnergyUiState())

  fun record(type: EventType, value: Int) {
    viewModelScope.launch { events.record(quickScaleEvent(type, value, clock.instant(), UUID.randomUUID().toString())) }
  }

  private fun lastOf(day: List<Event>, type: EventType): LastScale? =
    day
      .filter { it.type == type }
      .maxByOrNull { it.occurredAt }
      ?.let { event -> event.quantity?.let { LastScale(it.toInt(), event.occurredAt) } }

  companion object {
    fun factory(container: AppContainer, zone: ZoneId): ViewModelProvider.Factory = viewModelFactory {
      initializer { MoodEnergyViewModel(events = container.events, clock = container.clock, zone = zone) }
    }
  }
}
