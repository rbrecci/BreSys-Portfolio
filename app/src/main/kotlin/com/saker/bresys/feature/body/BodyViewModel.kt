package com.saker.bresys.feature.body

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.saker.bresys.core.body.WeightInput
import com.saker.bresys.core.body.WeightSummary
import com.saker.bresys.core.body.projectWeight
import com.saker.bresys.core.body.validateWeight
import com.saker.bresys.core.body.weightEvent
import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.data.EventRepository
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.events.TimelineFilter
import java.time.Clock
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeParseException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class BodyUiState(
  val weightKg: String = "",
  val waistCm: String = "",
  val hipCm: String = "",
  val chestCm: String = "",
  val day: String = "",
  val editingId: String? = null,
  val isSubmitting: Boolean = false,
  val fieldErrors: Map<String, String> = emptyMap(),
  val error: String? = null,
)

class BodyViewModel(
  private val events: EventRepository,
  private val clock: Clock,
  private val zone: ZoneId,
) : ViewModel() {

  val today: LocalDate get() = clock.instant().atZone(zone).toLocalDate()

  private val form = MutableStateFlow(BodyUiState(day = today.toString()))
  val uiState: StateFlow<BodyUiState> = form

  private val readings = combine(
    events.observeTimeline(
      TimelineFilter(types = setOf(EventType.WEIGHT), statuses = setOf(EventStatus.CONFIRMED)),
      limit = Int.MAX_VALUE,
    ),
    flow {
      while (true) {
        emit(clock.instant())
        delay(60_000)
      }
    },
  ) { entries, now -> entries to now }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList<Event>() to clock.instant())

  val summary: StateFlow<WeightSummary> = readings.map { (entries, now) ->
    val projection = projectWeight(entries, now)
    val firstDay = now.atZone(APP_ZONE).toLocalDate().minusDays(29)
    projection.copy(series = projection.series.filter { !it.date.isBefore(firstDay) })
  }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), projectWeight(emptyList(), clock.instant()))

  val history: StateFlow<List<Event>> = readings.map { (entries, _) ->
    entries.sortedWith(compareByDescending<Event> { it.occurredAt }.thenByDescending { it.updatedAt }.thenByDescending { it.id })
  }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

  fun setWeightKg(value: String) = change { it.copy(weightKg = value) }

  fun setWaistCm(value: String) = change { it.copy(waistCm = value) }

  fun setHipCm(value: String) = change { it.copy(hipCm = value) }

  fun setChestCm(value: String) = change { it.copy(chestCm = value) }

  fun setDay(value: String) = change { it.copy(day = value) }

  fun cancel() {
    if (!form.value.isSubmitting) form.value = BodyUiState(day = today.toString())
  }

  fun edit(id: String) {
    if (form.value.isSubmitting) return
    form.value = form.value.copy(isSubmitting = true, error = null)
    viewModelScope.launch {
      try {
        val event = editableEvent(id)
        if (event == null) {
          form.value = form.value.copy(error = "Registro não encontrado.")
          return@launch
        }
        val weight = if (event.unit == "kg") event.quantity?.let {
          if (it.isFinite()) it.toBigDecimal().stripTrailingZeros().toPlainString() else it.toString()
        }.orEmpty() else ""
        form.value = BodyUiState(
          weightKg = weight,
          waistCm = event.metadata["waist_cm"].orEmpty(),
          hipCm = event.metadata["hip_cm"].orEmpty(),
          chestCm = event.metadata["chest_cm"].orEmpty(),
          day = event.occurredAt.atZone(zone).toLocalDate().toString(),
          editingId = event.id,
          isSubmitting = true,
        )
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        form.value = form.value.copy(error = "Não foi possível registrar. Tente novamente.")
      } finally {
        form.value = form.value.copy(isSubmitting = false)
      }
    }
  }

  fun submit() {
    val input = form.value
    if (input.isSubmitting) return
    val weight = WeightInput(input.weightKg, input.waistCm, input.hipCm, input.chestCm)
    val validation = validateWeight(weight)
    val now = clock.instant()
    val day = try {
      LocalDate.parse(input.day.trim()).takeUnless { it.isAfter(now.atZone(zone).toLocalDate()) }
    } catch (_: DateTimeParseException) {
      null
    }
    val fieldErrors = validation.fieldErrors + if (day == null) mapOf("day" to "Informe um dia válido até hoje.") else emptyMap()
    if (!validation.isValid || day == null) {
      form.value = input.copy(fieldErrors = fieldErrors, error = validation.error)
      return
    }
    // A trava antecede launch para dois toques na mesma fila nao duplicarem a escrita.
    form.value = input.copy(isSubmitting = true, fieldErrors = emptyMap(), error = null)
    viewModelScope.launch {
      try {
        val existing = input.editingId?.let { editableEvent(it) }
        if (input.editingId != null && existing == null) {
          form.value = form.value.copy(error = "Registro não encontrado.")
          return@launch
        }
        val occurredAt = when {
          existing != null -> {
            val original = existing.occurredAt.atZone(zone)
            val selected = if (day == original.toLocalDate()) existing.occurredAt
              else day.atTime(original.toLocalTime()).atZone(zone).toInstant()
            minOf(selected, now)
          }
          day == now.atZone(zone).toLocalDate() -> now
          else -> day.atTime(LocalTime.NOON).atZone(zone).toInstant()
        }
        val event = weightEvent(weight, occurredAt, now, existing?.id ?: UUID.randomUUID().toString(), existing)
        if (existing == null) events.record(event) else events.update(event)
        form.value = BodyUiState(day = today.toString(), isSubmitting = true)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        form.value = form.value.copy(error = "Não foi possível registrar. Tente novamente.")
      } finally {
        form.value = form.value.copy(isSubmitting = false)
      }
    }
  }

  fun dismiss(id: String) {
    if (form.value.isSubmitting) return
    form.value = form.value.copy(isSubmitting = true, error = null)
    viewModelScope.launch {
      try {
        events.dismiss(id)
        if (form.value.editingId == id) form.value = BodyUiState(day = today.toString(), isSubmitting = true)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        form.value = form.value.copy(error = "Não foi possível registrar. Tente novamente.")
      } finally {
        form.value = form.value.copy(isSubmitting = false)
      }
    }
  }

  private suspend fun editableEvent(id: String): Event? = events.byId(id)?.takeIf {
    it.type == EventType.WEIGHT && it.status == EventStatus.CONFIRMED
  }

  private fun change(transform: (BodyUiState) -> BodyUiState) {
    if (!form.value.isSubmitting) form.value = transform(form.value).copy(fieldErrors = emptyMap(), error = null)
  }

  companion object {
    fun factory(container: AppContainer, zone: ZoneId): ViewModelProvider.Factory = viewModelFactory {
      initializer { BodyViewModel(events = container.events, clock = container.clock, zone = zone) }
    }
  }
}
