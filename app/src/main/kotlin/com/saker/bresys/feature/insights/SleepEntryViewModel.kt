package com.saker.bresys.feature.insights

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.saker.bresys.core.data.EventRepository
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import java.time.Clock
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

enum class SleepDay { TODAY, YESTERDAY }

/** Horas e minutos ficam como texto porque campo numerico precisa aceitar ficar vazio no meio da digitacao. */
data class SleepEntryState(
  val hoursText: String = "",
  val minutesText: String = "",
  val day: SleepDay = SleepDay.TODAY,
  val error: String? = null,
  val savedMessage: String? = null,
  val saving: Boolean = false,
)

class SleepEntryViewModel(
  private val events: EventRepository,
  private val clock: Clock,
  private val zone: ZoneId,
) : ViewModel() {

  private val form = MutableStateFlow(SleepEntryState())
  val state: StateFlow<SleepEntryState> = form

  fun editHours(value: String) = edit { it.copy(hoursText = value, error = null) }

  fun editMinutes(value: String) = edit { it.copy(minutesText = value, error = null) }

  fun chooseDay(day: SleepDay) = edit { it.copy(day = day, error = null) }

  fun dismissMessage() {
    form.value = form.value.copy(savedMessage = null)
  }

  fun save() {
    val input = form.value
    // A trava antecede o launch: o segundo toque chega antes de a escrita comecar.
    if (input.saving) return
    val hours = input.hoursText.trim().ifEmpty { "0" }.toIntOrNull()
    val minutes = input.minutesText.trim().ifEmpty { "0" }.toIntOrNull()
    val totalMinutes =
      if (hours == null || minutes == null || hours !in 0..MAX_HOURS || minutes !in 0..59) 0
      else hours * 60 + minutes
    if (totalMinutes !in 1..MAX_HOURS * 60) {
      form.value = input.copy(error = "Informe de 1 minuto a 24 horas", savedMessage = null)
      return
    }

    form.value = input.copy(saving = true, error = null, savedMessage = null)
    val now = clock.instant()
    val occurredAt =
      when (input.day) {
        SleepDay.TODAY -> now
        SleepDay.YESTERDAY -> now.atZone(zone).minusDays(1).toInstant()
      }
    viewModelScope.launch {
      try {
        events.record(
          Event(
            id = UUID.randomUUID().toString(),
            occurredAt = occurredAt,
            type = EventType.SLEEP,
            source = EventSource.MANUAL,
            status = EventStatus.CONFIRMED,
            quantity = totalMinutes / 60.0,
            unit = "hour",
            dedupeKey = null,
          ),
        )
        form.value = SleepEntryState(savedMessage = "Sono registrado.")
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        form.value = form.value.copy(saving = false, error = "Não foi possível registrar. Tente novamente.")
      }
    }
  }

  private fun edit(transform: (SleepEntryState) -> SleepEntryState) {
    if (!form.value.saving) form.value = transform(form.value)
  }

  companion object {
    private const val MAX_HOURS = 24

    fun factory(container: AppContainer, zone: ZoneId): ViewModelProvider.Factory = viewModelFactory {
      initializer { SleepEntryViewModel(events = container.events, clock = container.clock, zone = zone) }
    }
  }
}
