package com.saker.bresys.feature.body

import androidx.lifecycle.ViewModelStore
import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.data.EventRepository
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.events.TimelineFilter
import com.saker.bresys.feature.FakeEventRepository
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MealsViewModelTest {

  private val now = Instant.parse("2026-10-20T13:30:00Z")
  private val today = LocalDate.of(2026, 10, 20)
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
  fun `today creates complete manual contract and clears after success`() = runTest {
    val events = FakeEventRepository()
    val model = viewModel(events)
    assertEquals(today, model.today)
    assertEquals(MealsUiState(day = today.toString()), model.uiState.value)
    model.setDescription("  Arroz, feijão e salada  ")
    model.submit()
    assertTrue(model.uiState.value.isSubmitting)
    assertEquals("  Arroz, feijão e salada  ", model.uiState.value.description)
    runCurrent()

    val saved = events.events.value.single()
    assertTrue(saved.id.isNotBlank())
    assertEquals(now, saved.occurredAt)
    assertEquals(now, saved.createdAt)
    assertEquals(now, saved.updatedAt)
    assertEquals(EventType.MEAL, saved.type)
    assertEquals(EventSource.MANUAL, saved.source)
    assertEquals(EventStatus.CONFIRMED, saved.status)
    assertEquals("Arroz, feijão e salada", saved.title)
    assertNull(saved.amountCents)
    assertNull(saved.quantity)
    assertNull(saved.unit)
    assertTrue(saved.tags.isEmpty())
    assertTrue(saved.metadata.isEmpty())
    assertNull(saved.rawText)
    assertNull(saved.confidence)
    assertNull(saved.externalId)
    assertNull(saved.dedupeKey)
    assertEquals(MealsUiState(day = today.toString()), model.uiState.value)
  }

  @Test
  fun `past day records at local noon and repeated deliberate meals have new ids`() = runTest {
    val events = FakeEventRepository()
    val model = viewModel(events)
    repeat(2) {
      model.setDescription("Café com pão")
      model.setDay("2026-10-18")
      model.submit()
      runCurrent()
    }
    assertEquals(2, events.events.value.size)
    assertEquals(2, events.events.value.map { it.id }.distinct().size)
    events.events.value.forEach {
      assertEquals(Instant.parse("2026-10-18T15:00:00Z"), it.occurredAt)
      assertEquals("Café com pão", it.title)
    }
  }

  @Test
  fun `blank description and invalid or future days block writes and retain fields`() = runTest {
    val events = FakeEventRepository()
    val model = viewModel(events)
    model.setDescription("   ")
    model.submit()
    runCurrent()
    assertTrue(model.uiState.value.fieldErrors.containsKey("description"))
    assertNull(model.uiState.value.error)
    assertEquals("   ", model.uiState.value.description)
    model.setDescription("Almoço")
    for (day in listOf("", "20/10/2026", "2026-02-30", "2026-10-21")) {
      model.setDay(day)
      model.submit()
      runCurrent()
      assertTrue(model.uiState.value.fieldErrors.containsKey("day"))
      assertEquals(day, model.uiState.value.day)
      assertEquals("Almoço", model.uiState.value.description)
      assertFalse(model.uiState.value.isSubmitting)
    }
    assertTrue(events.events.value.isEmpty())
  }

  @Test
  fun `double submit and changes during suspended write cannot duplicate or clear form`() = runTest {
    val saved = FakeEventRepository()
    val gate = CompletableDeferred<Unit>()
    var calls = 0
    val events = object : EventRepository by saved {
      override suspend fun record(event: Event): String {
        calls++
        gate.await()
        return saved.record(event)
      }
    }
    val model = viewModel(events)
    model.setDescription("Almoço")
    model.submit()
    model.submit()
    runCurrent()
    model.submit()
    model.setDescription("Jantar")
    model.setDay("2026-10-18")
    model.edit("other")
    model.dismiss("other")
    model.cancel()
    model.onEnter()
    runCurrent()
    assertEquals(1, calls)
    assertTrue(saved.events.value.isEmpty())
    assertEquals(MealsUiState(description = "Almoço", day = today.toString(), isSubmitting = true), model.uiState.value)
    gate.complete(Unit)
    runCurrent()
    assertEquals(1, saved.events.value.size)
    assertEquals(MealsUiState(day = today.toString()), model.uiState.value)
  }

  @Test
  fun `record failure preserves form and permits retry`() = runTest {
    val saved = FakeEventRepository()
    var fail = true
    val events = object : EventRepository by saved {
      override suspend fun record(event: Event): String {
        if (fail) error("falha local")
        return saved.record(event)
      }
    }
    val model = viewModel(events)
    model.setDescription("Almoço")
    model.setDay("2026-10-19")
    model.submit()
    runCurrent()
    assertEquals("Almoço", model.uiState.value.description)
    assertEquals("2026-10-19", model.uiState.value.day)
    assertEquals("Não foi possível registrar. Tente novamente.", model.uiState.value.error)
    assertFalse(model.uiState.value.isSubmitting)
    assertTrue(saved.events.value.isEmpty())
    fail = false
    model.submit()
    runCurrent()
    assertEquals(1, saved.events.value.size)
    assertEquals(MealsUiState(day = today.toString()), model.uiState.value)
  }

  @Test
  fun `edit updates title while preserving audit metadata and same day instant`() = runTest {
    val original = meal("existing", Instant.parse("2026-10-18T23:45:12Z")).copy(
      source = EventSource.VOICE, rawText = "almoço original", confidence = 0.8,
      tags = listOf("casa"), metadata = mapOf("unknown" to "keep", "legacy" to "value"),
      externalId = "remote", dedupeKey = "original", amountCents = 123,
      quantity = 2.0, unit = "portion", createdAt = now.minusSeconds(86_400),
    )
    val saved = FakeEventRepository(listOf(original))
    var updates = 0
    var records = 0
    val events = object : EventRepository by saved {
      override suspend fun record(event: Event): String {
        records++
        return saved.record(event)
      }
      override suspend fun update(event: Event) {
        updates++
        saved.update(event)
      }
    }
    val model = viewModel(events)
    model.edit(original.id)
    runCurrent()
    assertEquals(original.id, model.uiState.value.editingId)
    assertEquals(original.title, model.uiState.value.description)
    assertEquals("2026-10-18", model.uiState.value.day)
    model.setDescription("  Arroz e frango  ")
    model.submit()
    runCurrent()
    assertEquals(0, records)
    assertEquals(1, updates)
    assertEquals(original.copy(title = "Arroz e frango", quantity = null, unit = null, updatedAt = now), saved.events.value.single())
    assertEquals(MealsUiState(day = today.toString()), model.uiState.value)
  }

  @Test
  fun `edit changes past day to local noon and today to now`() = runTest {
    val original = meal("existing", Instant.parse("2026-10-18T23:45:12Z"))
    val events = FakeEventRepository(listOf(original))
    val model = viewModel(events)
    model.edit(original.id)
    runCurrent()
    model.setDay("2026-10-19")
    model.submit()
    runCurrent()
    assertEquals(Instant.parse("2026-10-19T15:00:00Z"), events.events.value.single().occurredAt)
    model.edit(original.id)
    runCurrent()
    model.setDay(today.toString())
    model.submit()
    runCurrent()
    assertEquals(now, events.events.value.single().occurredAt)
  }

  @Test
  fun `missing dismissed pending and other type cannot be edited or recreated`() = runTest {
    val invalid = listOf<Event?>(null,
      meal("existing", now).copy(status = EventStatus.DISMISSED),
      meal("existing", now).copy(status = EventStatus.PENDING),
      meal("existing", now).copy(type = EventType.WATER),
    )
    for (replacement in invalid) {
      val original = meal("existing", now.minusSeconds(3_600))
      val events = FakeEventRepository(listOf(original))
      val model = viewModel(events)
      model.edit(original.id)
      runCurrent()
      model.setDescription("Correção")
      events.events.value = listOfNotNull(replacement)
      model.submit()
      runCurrent()
      assertEquals(listOfNotNull(replacement), events.events.value)
      assertEquals("Registro não encontrado.", model.uiState.value.error)
      assertEquals("Correção", model.uiState.value.description)
      assertEquals(original.id, model.uiState.value.editingId)
      assertFalse(model.uiState.value.isSubmitting)
      model.cancel()
      model.edit(original.id)
      runCurrent()
      assertEquals("Registro não encontrado.", model.uiState.value.error)
      assertNull(model.uiState.value.editingId)
    }
  }

  @Test
  fun `update failure retains edit for retry and cancel never writes`() = runTest {
    val original = meal("existing", now.minusSeconds(3_600))
    val saved = FakeEventRepository(listOf(original))
    var fail = true
    val events = object : EventRepository by saved {
      override suspend fun update(event: Event) {
        if (fail) error("falha local")
        saved.update(event)
      }
    }
    val model = viewModel(events)
    model.edit(original.id)
    runCurrent()
    model.setDescription("Correção")
    model.submit()
    runCurrent()
    assertEquals(original, saved.events.value.single())
    assertEquals(original.id, model.uiState.value.editingId)
    assertEquals("Correção", model.uiState.value.description)
    assertEquals("Não foi possível registrar. Tente novamente.", model.uiState.value.error)
    assertFalse(model.uiState.value.isSubmitting)
    fail = false
    model.submit()
    runCurrent()
    assertEquals("Correção", saved.events.value.single().title)
    model.edit(original.id)
    runCurrent()
    model.setDescription("Não salvar")
    model.cancel()
    runCurrent()
    assertEquals("Correção", saved.events.value.single().title)
    assertEquals(MealsUiState(day = today.toString()), model.uiState.value)
  }

  @Test
  fun `history filters seven local days confirmed meals without default limit and sorts ties`() = runTest {
    val first = today.minusDays(6).atStartOfDay(APP_ZONE).toInstant()
    val end = today.plusDays(1).atStartOfDay(APP_ZONE).toInstant().minusMillis(1)
    val initial = (0 until 501).map { meal("meal-$it", now.minusSeconds(it.toLong())) } + listOf(
      meal("first", first), meal("last", end), meal("too-old", first.minusMillis(1)),
      meal("tomorrow", end.plusMillis(1)),
      meal("pending", now).copy(status = EventStatus.PENDING),
      meal("dismissed", now).copy(status = EventStatus.DISMISSED),
      meal("other", now).copy(type = EventType.WEIGHT),
      meal("tie-a", now).copy(updatedAt = now.plusSeconds(1)),
      meal("tie-b", now).copy(updatedAt = now.plusSeconds(1)),
    )
    val saved = FakeEventRepository(initial)
    var limitUsed = 0
    val events = object : EventRepository by saved {
      override fun observeTimeline(filter: TimelineFilter, limit: Int): Flow<List<Event>> {
        limitUsed = limit
        return saved.observeTimeline(filter, limit)
      }
    }
    val model = viewModel(events)
    backgroundScope.launch { model.history.collect {} }
    runCurrent()
    assertEquals(Int.MAX_VALUE, limitUsed)
    assertEquals(setOf(EventType.MEAL), saved.lastFilter?.types)
    assertEquals(setOf(EventStatus.CONFIRMED), saved.lastFilter?.statuses)
    assertEquals(first, saved.lastFilter?.from)
    assertEquals(end, saved.lastFilter?.to)
    val expected = initial.filter {
      it.type == EventType.MEAL && it.status == EventStatus.CONFIRMED &&
        !it.occurredAt.isBefore(first) && !it.occurredAt.isAfter(end)
    }.sortedWith(compareByDescending<Event> { it.occurredAt }.thenByDescending { it.updatedAt }.thenByDescending { it.id })
    assertEquals(expected, model.history.value)
    assertEquals(505, model.history.value.size)
    assertEquals(listOf("tie-b", "tie-a", "meal-0"), model.history.value.filter { it.occurredAt == now }.map { it.id })
  }

  @Test
  fun `pending voice meal enters history only after confirmation and keeps its source`() = runTest {
    val pending = meal("voice", now).copy(source = EventSource.VOICE, status = EventStatus.PENDING)
    val events = FakeEventRepository(listOf(pending))
    val model = viewModel(events)
    backgroundScope.launch { model.history.collect {} }
    runCurrent()
    assertTrue(model.history.value.isEmpty())

    events.confirm(pending.id)
    runCurrent()

    assertEquals(listOf(pending.copy(status = EventStatus.CONFIRMED)), model.history.value)
    assertEquals(EventSource.VOICE, model.history.value.single().source)
  }

  @Test
  fun `onEnter advances local history window and pristine date without repository emission`() = runTest {
    val clock = MutableClock(Instant.parse("2026-10-21T02:59:00Z"))
    val old = meal("old", today.minusDays(6).atStartOfDay(APP_ZONE).toInstant())
    val upcoming = meal("next-day", Instant.parse("2026-10-21T03:00:00Z"))
    val events = FakeEventRepository(listOf(old, upcoming))
    val model = viewModel(events, clock)
    backgroundScope.launch { model.history.collect {} }
    runCurrent()
    assertEquals(listOf(old), model.history.value)
    assertEquals(today.toString(), model.uiState.value.day)
    clock.current = Instant.parse("2026-10-21T03:01:00Z")
    model.onEnter()
    runCurrent()
    assertEquals(today.plusDays(1), model.today)
    assertEquals(today.plusDays(1).toString(), model.uiState.value.day)
    assertEquals(listOf(upcoming), model.history.value)
    assertEquals(today.minusDays(5).atStartOfDay(APP_ZONE).toInstant(), events.lastFilter?.from)
  }

  @Test
  fun `onEnter preserves description custom day editing and suspended form`() = runTest {
    val clock = MutableClock(now)
    val original = meal("existing", now.minusSeconds(3_600))
    val events = FakeEventRepository(listOf(original))
    val withDescription = viewModel(events, clock)
    withDescription.setDescription("Rascunho")
    val withDay = viewModel(events, clock)
    withDay.setDay("2026-10-19")
    val editing = viewModel(events, clock)
    editing.edit(original.id)
    runCurrent()
    val gate = CompletableDeferred<Unit>()
    val pendingRepository = object : EventRepository by events {
      override suspend fun record(event: Event): String {
        gate.await()
        return events.record(event)
      }
    }
    val pending = viewModel(pendingRepository, clock)
    pending.setDescription("Gravando")
    pending.submit()
    runCurrent()
    val before = listOf(withDescription, withDay, editing, pending).map { it.uiState.value }
    clock.current = now.plusSeconds(86_400)
    listOf(withDescription, withDay, editing, pending).forEach { it.onEnter() }
    runCurrent()
    assertEquals(before, listOf(withDescription, withDay, editing, pending).map { it.uiState.value })
    gate.complete(Unit)
    runCurrent()
  }

  @Test
  fun `dismiss is locked before launch removes history and clears matching edit`() = runTest {
    val original = meal("existing", now)
    val saved = FakeEventRepository(listOf(original))
    val gate = CompletableDeferred<Unit>()
    var calls = 0
    val events = object : EventRepository by saved {
      override suspend fun dismiss(id: String) {
        calls++
        gate.await()
        saved.dismiss(id)
      }
    }
    val model = viewModel(events)
    backgroundScope.launch { model.history.collect {} }
    model.edit(original.id)
    runCurrent()
    model.dismiss(original.id)
    assertTrue(model.uiState.value.isSubmitting)
    model.dismiss(original.id)
    runCurrent()
    assertEquals(listOf(original), model.history.value)
    gate.complete(Unit)
    runCurrent()
    assertEquals(1, calls)
    assertEquals(EventStatus.DISMISSED, saved.events.value.single().status)
    assertTrue(model.history.value.isEmpty())
    assertEquals(MealsUiState(day = today.toString()), model.uiState.value)
  }

  @Test
  fun `dismiss failure retains form for retry and rejects other types or statuses`() = runTest {
    val original = meal("existing", now)
    val saved = FakeEventRepository(listOf(original))
    var fail = true
    val events = object : EventRepository by saved {
      override suspend fun dismiss(id: String) {
        if (fail) error("falha local")
        saved.dismiss(id)
      }
    }
    val model = viewModel(events)
    model.setDescription("Rascunho")
    model.dismiss(original.id)
    runCurrent()
    assertEquals(original, saved.events.value.single())
    assertEquals("Rascunho", model.uiState.value.description)
    assertEquals("Não foi possível registrar. Tente novamente.", model.uiState.value.error)
    assertFalse(model.uiState.value.isSubmitting)
    fail = false
    model.dismiss(original.id)
    runCurrent()
    assertEquals(EventStatus.DISMISSED, saved.events.value.single().status)
    assertEquals("Rascunho", model.uiState.value.description)
    assertNull(model.uiState.value.error)

    for (invalid in listOf(
      original.copy(type = EventType.WATER),
      original.copy(status = EventStatus.PENDING),
      original.copy(status = EventStatus.DISMISSED),
    )) {
      saved.events.value = listOf(invalid)
      model.dismiss(invalid.id)
      runCurrent()
      assertEquals(invalid, saved.events.value.single())
      assertEquals("Registro não encontrado.", model.uiState.value.error)
    }
  }

  private fun viewModel(events: EventRepository, clock: Clock = Clock.fixed(now, APP_ZONE)) = MealsViewModel(events, clock)
    .also { store.put("meals-${nextViewModel++}", it) }

  private fun meal(id: String, at: Instant) = Event(
    id = id, occurredAt = at, type = EventType.MEAL, source = EventSource.MANUAL,
    title = "Almoço",
  )

  private class MutableClock(var current: Instant) : Clock() {
    override fun instant(): Instant = current
    override fun getZone(): ZoneId = APP_ZONE
    override fun withZone(zone: ZoneId): Clock = Clock.fixed(current, zone)
  }
}
