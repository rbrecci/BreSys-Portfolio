package com.saker.bresys.feature.body

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.saker.bresys.core.body.MealInput
import com.saker.bresys.core.body.mealEvent
import com.saker.bresys.core.body.validateMeal
import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.data.EventRepository
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.events.TimelineFilter
import java.time.Clock
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class MealsUiState(
  val description: String = "",
  val day: String = "",
  val editingId: String? = null,
  val isSubmitting: Boolean = false,
  val fieldErrors: Map<String, String> = emptyMap(),
  val error: String? = null,
)

class MealsViewModel(
  private val events: EventRepository,
  private val clock: Clock,
) : ViewModel() {

  val today: LocalDate get() = clock.instant().atZone(APP_ZONE).toLocalDate()

  private val windowDay = MutableStateFlow(today)
  private val form = MutableStateFlow(MealsUiState(day = windowDay.value.toString()))
  val uiState: StateFlow<MealsUiState> = form

  @OptIn(ExperimentalCoroutinesApi::class)
  val history: StateFlow<List<Event>> = windowDay.flatMapLatest { day ->
    events.observeTimeline(
      TimelineFilter(
        types = setOf(EventType.MEAL),
        statuses = setOf(EventStatus.CONFIRMED),
        from = day.minusDays(6).atStartOfDay(APP_ZONE).toInstant(),
        to = day.plusDays(1).atStartOfDay(APP_ZONE).toInstant().minusMillis(1),
      ),
      limit = Int.MAX_VALUE,
    )
  }.map { entries ->
    entries.sortedWith(compareByDescending<Event> { it.occurredAt }.thenByDescending { it.updatedAt }.thenByDescending { it.id })
  }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

  fun onEnter() {
    val previousDay = windowDay.value
    val currentDay = today
    windowDay.value = currentDay
    val input = form.value
    if (!input.isSubmitting && input.editingId == null && input.description.isEmpty() && input.day == previousDay.toString()) {
      form.value = input.copy(day = currentDay.toString())
    }
  }

  fun setDescription(value: String) = change { it.copy(description = value) }

  fun setDay(value: String) = change { it.copy(day = value) }

  fun cancel() {
    if (!form.value.isSubmitting) form.value = MealsUiState(day = today.toString())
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
        form.value = MealsUiState(
          description = event.title.orEmpty(),
          day = event.occurredAt.atZone(APP_ZONE).toLocalDate().toString(),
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
    val meal = MealInput(input.description, input.day)
    val now = clock.instant()
    val validation = validateMeal(meal, now)
    if (!validation.isValid) {
      form.value = input.copy(fieldErrors = validation.fieldErrors, error = null)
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
        val event = mealEvent(meal, now, existing?.id ?: UUID.randomUUID().toString(), existing)
        if (existing == null) events.record(event) else events.update(event)
        form.value = MealsUiState(day = today.toString(), isSubmitting = true)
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
        if (editableEvent(id) == null) {
          form.value = form.value.copy(error = "Registro não encontrado.")
          return@launch
        }
        events.dismiss(id)
        if (form.value.editingId == id) form.value = MealsUiState(day = today.toString(), isSubmitting = true)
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
    it.type == EventType.MEAL && it.status == EventStatus.CONFIRMED
  }

  private fun change(transform: (MealsUiState) -> MealsUiState) {
    if (!form.value.isSubmitting) form.value = transform(form.value).copy(fieldErrors = emptyMap(), error = null)
  }

  companion object {
    fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
      initializer { MealsViewModel(events = container.events, clock = container.clock) }
    }
  }
}
