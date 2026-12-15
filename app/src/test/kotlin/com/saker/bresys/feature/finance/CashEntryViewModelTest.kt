package com.saker.bresys.feature.finance

import androidx.lifecycle.ViewModelStore
import com.saker.bresys.core.data.EventRepository
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import com.saker.bresys.feature.FakeEventRepository
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CashEntryViewModelTest {

  private val zone = ZoneId.of("America/Sao_Paulo")
  private val now = Instant.parse("2026-10-12T15:00:00Z")
  private val store = ViewModelStore()
  private var nextViewModel = 0

  @Before
  fun setUp() {
    Dispatchers.setMain(StandardTestDispatcher())
  }

  @After
  fun tearDown() {
    store.clear()
    Dispatchers.resetMain()
  }

  @Test
  fun `manual expense records full contract and clears form`() = runTest {
    val events = FakeEventRepository()
    val viewModel = viewModel(events)
    viewModel.setAmountText("12,50")
    viewModel.setTitle("  Padaria  ")

    viewModel.submit()
    assertTrue(viewModel.uiState.value.isSubmitting)
    runCurrent()

    val event = events.events.value.single()
    assertTrue(event.id.isNotBlank())
    assertEquals(now, event.occurredAt)
    assertEquals(EventType.EXPENSE, event.type)
    assertEquals(EventSource.MANUAL, event.source)
    assertEquals(EventStatus.CONFIRMED, event.status)
    assertEquals(listOf("dinheiro"), event.tags)
    assertEquals(1_250L, event.amountCents)
    assertEquals("Padaria", event.title)
    assertEquals(CashEntryUiState(), viewModel.uiState.value)
  }

  @Test
  fun `blank title uses default for each kind and income resets kind`() = runTest {
    for ((kind, type, title) in listOf(
      Triple(CashEntryKind.EXPENSE, EventType.EXPENSE, "Dinheiro"),
      Triple(CashEntryKind.INCOME, EventType.INCOME, "Entrada em dinheiro"),
    )) {
      val events = FakeEventRepository()
      val viewModel = viewModel(events)
      viewModel.setAmountText("12")
      viewModel.setTitle("   ")
      viewModel.setKind(kind)

      viewModel.submit()
      runCurrent()

      val event = events.events.value.single()
      assertEquals(type, event.type)
      assertEquals(title, event.title)
      assertEquals(1_200L, event.amountCents)
      assertEquals(EventSource.MANUAL, event.source)
      assertEquals(EventStatus.CONFIRMED, event.status)
      assertEquals(listOf("dinheiro"), event.tags)
      assertEquals(CashEntryUiState(), viewModel.uiState.value)
    }
  }

  @Test
  fun `double submit before coroutine starts records once`() = runTest {
    val events = FakeEventRepository()
    val viewModel = viewModel(events)
    viewModel.setAmountText("12")

    viewModel.submit()
    viewModel.submit()
    runCurrent()

    assertEquals(1, events.events.value.size)
  }

  @Test
  fun `submit during suspended record does not duplicate or clear early`() = runTest {
    val saved = FakeEventRepository()
    val gate = CompletableDeferred<Unit>()
    val events = object : EventRepository by saved {
      override suspend fun record(event: Event): String {
        gate.await()
        return saved.record(event)
      }
    }
    val viewModel = viewModel(events)
    viewModel.setAmountText("12,50")
    viewModel.setTitle("Padaria")

    viewModel.submit()
    runCurrent()
    viewModel.submit()
    viewModel.setAmountText("99")
    viewModel.setTitle("Outro")
    viewModel.setKind(CashEntryKind.INCOME)
    runCurrent()

    assertTrue(saved.events.value.isEmpty())
    assertEquals("12,50", viewModel.uiState.value.amountText)
    assertEquals("Padaria", viewModel.uiState.value.title)
    assertEquals(CashEntryKind.EXPENSE, viewModel.uiState.value.kind)
    assertTrue(viewModel.uiState.value.isSubmitting)
    gate.complete(Unit)
    runCurrent()

    assertEquals(1, saved.events.value.size)
    assertEquals(CashEntryUiState(), viewModel.uiState.value)
    viewModel.setAmountText("5")
    viewModel.submit()
    runCurrent()
    assertEquals(2, saved.events.value.size)
    assertEquals(2, saved.events.value.map { it.id }.distinct().size)
  }

  @Test
  fun `invalid amount does not record and reports Portuguese error`() = runTest {
    val events = FakeEventRepository()
    val viewModel = viewModel(events)
    for (amount in listOf("", "-12", "12,345", "texto", "0", "1000000")) {
      viewModel.setAmountText(amount)
      viewModel.setTitle("Padaria")
      viewModel.submit()
      runCurrent()

      assertTrue(events.events.value.isEmpty())
      assertEquals("Informe um valor entre R$ 0,01 e R$ 999.999,99.", viewModel.uiState.value.error)
      assertEquals(amount, viewModel.uiState.value.amountText)
      assertEquals("Padaria", viewModel.uiState.value.title)
      assertFalse(viewModel.uiState.value.isSubmitting)
    }
    viewModel.setAmountText("12")
    assertNull(viewModel.uiState.value.error)
    viewModel.submit()
    runCurrent()
    assertEquals(1, events.events.value.size)
  }

  @Test
  fun `local failure preserves form and allows retry`() = runTest {
    val saved = FakeEventRepository()
    var fail = true
    val events = object : EventRepository by saved {
      override suspend fun record(event: Event): String {
        if (fail) throw IllegalStateException("falha local")
        return saved.record(event)
      }
    }
    val viewModel = viewModel(events)
    viewModel.setAmountText("12")
    viewModel.setKind(CashEntryKind.INCOME)
    viewModel.submit()
    runCurrent()

    assertTrue(saved.events.value.isEmpty())
    assertEquals("12", viewModel.uiState.value.amountText)
    assertEquals(CashEntryKind.INCOME, viewModel.uiState.value.kind)
    assertNotNull(viewModel.uiState.value.error)
    assertFalse(viewModel.uiState.value.isSubmitting)
    fail = false
    viewModel.submit()
    runCurrent()
    assertEquals(1, saved.events.value.size)
    assertEquals(CashEntryUiState(), viewModel.uiState.value)
  }

  @Test
  fun `month uses zone tag types and confirmation with inclusive bounds`() = runTest {
    val from = Instant.parse("2026-10-01T03:00:00Z")
    val next = Instant.parse("2026-11-01T03:00:00Z")
    val events = FakeEventRepository(listOf(
      cashEvent("start", from, EventType.EXPENSE, 1_250),
      cashEvent("end", next.minusNanos(1), EventType.INCOME, 2_000),
      cashEvent("before", from.minusNanos(1), EventType.EXPENSE, 9_000),
      cashEvent("next", next, EventType.EXPENSE, 9_000),
      cashEvent("untagged", now, EventType.EXPENSE, 9_000).copy(tags = emptyList()),
      cashEvent("other", now, EventType.NOTE, 9_000),
      cashEvent("pending", now, EventType.EXPENSE, 9_000).copy(status = EventStatus.PENDING),
      cashEvent("dismissed", now, EventType.INCOME, 9_000).copy(status = EventStatus.DISMISSED),
    ))
    val viewModel = viewModel(events)
    backgroundScope.launch { viewModel.monthEntries.collect {} }
    backgroundScope.launch { viewModel.monthTotals.collect {} }
    runCurrent()

    assertEquals(listOf("end", "start"), viewModel.monthEntries.value.map { it.id })
    assertEquals(CashMonthTotals(1_250, 2_000, 750), viewModel.monthTotals.value)
    assertEquals(from, events.lastFilter?.from)
    assertEquals(next.minusNanos(1), events.lastFilter?.to)
    assertEquals(setOf(EventType.EXPENSE, EventType.INCOME), events.lastFilter?.types)
    assertEquals(setOf(EventStatus.CONFIRMED), events.lastFilter?.statuses)
    assertEquals("dinheiro", events.lastFilter?.tag)

    events.events.value = events.events.value + cashEvent("new", now, EventType.EXPENSE, 100)
    runCurrent()
    assertEquals(CashMonthTotals(1_350, 2_000, 650), viewModel.monthTotals.value)
  }

  @Test
  fun `totals include more than 500 entries and allow negative balance`() = runTest {
    val events = FakeEventRepository(List(501) { cashEvent("$it", now, EventType.EXPENSE, 100) })
    val viewModel = viewModel(events)
    backgroundScope.launch { viewModel.monthTotals.collect {} }
    runCurrent()

    assertEquals(501, viewModel.monthEntries.value.size)
    assertEquals(CashMonthTotals(50_100, 0, -50_100), viewModel.monthTotals.value)
    events.events.value = emptyList()
    runCurrent()
    assertEquals(CashMonthTotals(), viewModel.monthTotals.value)
  }

  @Test
  fun `equal expense and income produce zero balance`() = runTest {
    val events = FakeEventRepository(listOf(
      cashEvent("expense", now, EventType.EXPENSE, 1_250),
      cashEvent("income", now, EventType.INCOME, 1_250),
    ))
    val viewModel = viewModel(events)
    backgroundScope.launch { viewModel.monthTotals.collect {} }
    runCurrent()

    assertEquals(CashMonthTotals(1_250, 1_250, 0), viewModel.monthTotals.value)
  }

  @Test
  fun `local December rollover changes month and year without recreating viewmodel`() = runTest {
    val boundary = Instant.parse("2027-01-01T03:00:00Z")
    val clock = MutableClock(boundary.minusMillis(1), ZoneId.of("UTC"))
    val events = FakeEventRepository(listOf(
      cashEvent("december", boundary.minusMillis(1), EventType.EXPENSE, 1_250),
      cashEvent("january", boundary, EventType.INCOME, 2_000),
    ))
    val viewModel = viewModel(events, clock)
    backgroundScope.launch { viewModel.monthEntries.collect {} }
    backgroundScope.launch { viewModel.monthTotals.collect {} }
    runCurrent()

    assertEquals(listOf("december"), viewModel.monthEntries.value.map { it.id })
    assertEquals(CashMonthTotals(1_250, 0, -1_250), viewModel.monthTotals.value)
    clock.current = boundary
    advanceTimeBy(1)
    runCurrent()

    assertEquals(listOf("january"), viewModel.monthEntries.value.map { it.id })
    assertEquals(CashMonthTotals(0, 2_000, 2_000), viewModel.monthTotals.value)
    assertEquals(boundary, events.lastFilter?.from)
  }

  private fun viewModel(events: EventRepository, clock: Clock = Clock.fixed(now, zone)) =
    CashEntryViewModel(events, clock, zone).also { store.put("cash-${nextViewModel++}", it) }

  private fun cashEvent(id: String, at: Instant, type: EventType, cents: Long) = Event(
    id = id,
    occurredAt = at,
    type = type,
    source = EventSource.MANUAL,
    amountCents = cents,
    tags = listOf("dinheiro"),
  )

  private class MutableClock(var current: Instant, private val currentZone: ZoneId) : Clock() {
    override fun instant(): Instant = current
    override fun getZone(): ZoneId = currentZone
    override fun withZone(zone: ZoneId): Clock = Clock.fixed(current, zone)
  }
}
