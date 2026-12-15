package com.saker.bresys.feature.finance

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
import com.saker.bresys.core.events.TimelineFilter
import com.saker.bresys.core.finance.parseMoneyToCents
import java.time.Clock
import java.time.Duration
import java.time.YearMonth
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class CashEntryKind { EXPENSE, INCOME }

data class CashEntryUiState(
  val amountText: String = "",
  val title: String = "",
  val kind: CashEntryKind = CashEntryKind.EXPENSE,
  val error: String? = null,
  val isSubmitting: Boolean = false,
)

data class CashMonthTotals(
  val expenseCents: Long = 0,
  val incomeCents: Long = 0,
  val balanceCents: Long = 0,
)

class CashEntryViewModel(
  private val events: EventRepository,
  private val clock: Clock,
  private val zone: ZoneId,
) : ViewModel() {

  private val form = MutableStateFlow(CashEntryUiState())
  val uiState: StateFlow<CashEntryUiState> = form

  private val currentMonth = flow {
    while (true) {
      val now = clock.instant()
      val month = YearMonth.from(now.atZone(zone))
      emit(month)
      val nextMonth = month.plusMonths(1).atDay(1).atStartOfDay(zone).toInstant()
      // A fronteira acorda na virada; o minuto tambem detecta ajuste do relogio.
      delay(Duration.between(now, nextMonth).toMillis().coerceIn(1L, 60_000L))
    }
  }.distinctUntilChanged()

  @OptIn(ExperimentalCoroutinesApi::class)
  val monthEntries: StateFlow<List<Event>> = currentMonth
    .flatMapLatest { month ->
      events.observeTimeline(
        TimelineFilter(
          types = setOf(EventType.EXPENSE, EventType.INCOME),
          statuses = setOf(EventStatus.CONFIRMED),
          tag = "dinheiro",
          from = month.atDay(1).atStartOfDay(zone).toInstant(),
          // observeTimeline usa limite superior inclusivo, diferente de observeDay.
          to = month.plusMonths(1).atDay(1).atStartOfDay(zone).toInstant().minusNanos(1),
        ),
        limit = Int.MAX_VALUE,
      )
    }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

  val monthTotals: StateFlow<CashMonthTotals> = monthEntries
    .map { entries ->
      val expense = entries.filter { it.type == EventType.EXPENSE }.sumOf { it.amountCents ?: 0L }
      val income = entries.filter { it.type == EventType.INCOME }.sumOf { it.amountCents ?: 0L }
      CashMonthTotals(expense, income, income - expense)
    }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CashMonthTotals())

  fun setAmountText(text: String) {
    if (!form.value.isSubmitting) form.value = form.value.copy(amountText = text, error = null)
  }

  fun setTitle(title: String) {
    if (!form.value.isSubmitting) form.value = form.value.copy(title = title, error = null)
  }

  fun setKind(kind: CashEntryKind) {
    if (!form.value.isSubmitting) form.value = form.value.copy(kind = kind, error = null)
  }

  fun submit() {
    val input = form.value
    if (input.isSubmitting) return
    val cents = parseMoneyToCents(input.amountText)
    if (cents == null) {
      form.value = input.copy(error = "Informe um valor entre R$ 0,01 e R$ 999.999,99.")
      return
    }
    // A trava antecede launch para proteger tambem dois toques na mesma fila.
    form.value = input.copy(isSubmitting = true, error = null)
    val occurredAt = clock.instant()
    viewModelScope.launch {
      try {
        events.record(
          Event(
            id = UUID.randomUUID().toString(),
            occurredAt = occurredAt,
            type = when (input.kind) {
              CashEntryKind.EXPENSE -> EventType.EXPENSE
              CashEntryKind.INCOME -> EventType.INCOME
            },
            source = EventSource.MANUAL,
            status = EventStatus.CONFIRMED,
            tags = listOf("dinheiro"),
            amountCents = cents,
            title = input.title.trim().ifEmpty {
              when (input.kind) {
                CashEntryKind.EXPENSE -> "Dinheiro"
                CashEntryKind.INCOME -> "Entrada em dinheiro"
              }
            },
          ),
        )
        form.value = CashEntryUiState()
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        form.value = form.value.copy(error = "Não foi possível registrar. Tente novamente.")
      } finally {
        form.value = form.value.copy(isSubmitting = false)
      }
    }
  }

  companion object {
    fun factory(container: AppContainer, zone: ZoneId): ViewModelProvider.Factory = viewModelFactory {
      initializer { CashEntryViewModel(events = container.events, clock = container.clock, zone = zone) }
    }
  }
}
