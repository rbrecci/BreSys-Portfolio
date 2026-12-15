package com.saker.bresys.feature.body

import androidx.lifecycle.ViewModelStore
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
import kotlinx.coroutines.test.advanceTimeBy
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
class BodyViewModelTest {

  private val zone = ZoneId.of("America/Sao_Paulo")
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
  fun `today records full manual contract and clears only after success`() = runTest {
    val events = FakeEventRepository()
    val viewModel = viewModel(events)
    assertEquals(today, viewModel.today)
    assertEquals(today.toString(), viewModel.uiState.value.day)
    viewModel.setWeightKg(" 70,50 ")
    viewModel.setWaistCm("80,5")
    viewModel.setHipCm("90")
    viewModel.setChestCm("100")

    viewModel.submit()
    assertTrue(viewModel.uiState.value.isSubmitting)
    assertEquals(" 70,50 ", viewModel.uiState.value.weightKg)
    runCurrent()

    val event = events.events.value.single()
    assertTrue(event.id.isNotBlank())
    assertEquals(now, event.occurredAt)
    assertEquals(now, event.createdAt)
    assertEquals(now, event.updatedAt)
    assertEquals(EventType.WEIGHT, event.type)
    assertEquals(EventSource.MANUAL, event.source)
    assertEquals(EventStatus.CONFIRMED, event.status)
    assertEquals("Peso e medidas", event.title)
    assertEquals(70.5, event.quantity!!, 0.0)
    assertEquals("kg", event.unit)
    assertEquals(mapOf("waist_cm" to "80.5", "hip_cm" to "90", "chest_cm" to "100"), event.metadata)
    assertEquals(BodyUiState(day = today.toString()), viewModel.uiState.value)
  }

  @Test
  fun `past measurement only records at local noon`() = runTest {
    val events = FakeEventRepository()
    val viewModel = viewModel(events)
    viewModel.setDay("2026-10-18")
    viewModel.setWaistCm("80")

    viewModel.submit()
    runCurrent()

    val event = events.events.value.single()
    assertEquals(Instant.parse("2026-10-18T15:00:00Z"), event.occurredAt)
    assertNull(event.quantity)
    assertNull(event.unit)
    assertEquals(mapOf("waist_cm" to "80"), event.metadata)
  }

  @Test
  fun `invalid or future day and invalid populated measurement block the whole record`() = runTest {
    val events = FakeEventRepository()
    val viewModel = viewModel(events)
    viewModel.setWeightKg("70")
    for (day in listOf("", "20/10/2026", "2026-02-30", "2026-10-21")) {
      viewModel.setDay(day)
      viewModel.submit()
      runCurrent()
      assertTrue(viewModel.uiState.value.fieldErrors.containsKey("day"))
      assertEquals(day, viewModel.uiState.value.day)
      assertTrue(events.events.value.isEmpty())
    }
    viewModel.setDay(today.toString())
    viewModel.setHipCm("inválido")
    viewModel.submit()
    runCurrent()
    assertTrue(viewModel.uiState.value.fieldErrors.containsKey("hip_cm"))
    assertEquals("70", viewModel.uiState.value.weightKg)
    assertTrue(events.events.value.isEmpty())
    viewModel.cancel()
    viewModel.submit()
    assertEquals("Informe pelo menos um peso ou uma medida.", viewModel.uiState.value.error)
  }

  @Test
  fun `double submit and actions during suspended write do not duplicate or clear form`() = runTest {
    val saved = FakeEventRepository()
    val gate = CompletableDeferred<Unit>()
    val events = object : EventRepository by saved {
      override suspend fun record(event: Event): String {
        gate.await()
        return saved.record(event)
      }
    }
    val viewModel = viewModel(events)
    viewModel.setWeightKg("70")
    viewModel.submit()
    viewModel.submit()
    runCurrent()
    viewModel.submit()
    viewModel.cancel()
    viewModel.edit("other")
    viewModel.dismiss("other")
    viewModel.setWeightKg("90")
    viewModel.setWaistCm("80")
    viewModel.setHipCm("90")
    viewModel.setChestCm("100")
    viewModel.setDay("2026-10-18")
    runCurrent()
    assertTrue(saved.events.value.isEmpty())
    assertEquals(BodyUiState(weightKg = "70", day = today.toString(), isSubmitting = true), viewModel.uiState.value)

    gate.complete(Unit)
    runCurrent()
    assertEquals(1, saved.events.value.size)
    assertEquals(BodyUiState(day = today.toString()), viewModel.uiState.value)
  }

  @Test
  fun `write failure preserves values and retry succeeds`() = runTest {
    val saved = FakeEventRepository()
    var fail = true
    val events = object : EventRepository by saved {
      override suspend fun record(event: Event): String {
        if (fail) error("falha local")
        return saved.record(event)
      }
    }
    val viewModel = viewModel(events)
    viewModel.setWeightKg("70")
    viewModel.setWaistCm("80")
    viewModel.setDay("2026-10-19")
    viewModel.submit()
    runCurrent()
    assertEquals("70", viewModel.uiState.value.weightKg)
    assertEquals("80", viewModel.uiState.value.waistCm)
    assertEquals("2026-10-19", viewModel.uiState.value.day)
    assertEquals("Não foi possível registrar. Tente novamente.", viewModel.uiState.value.error)
    assertFalse(viewModel.uiState.value.isSubmitting)
    fail = false
    viewModel.submit()
    runCurrent()
    assertEquals(1, saved.events.value.size)
    assertEquals(BodyUiState(day = today.toString()), viewModel.uiState.value)
  }

  @Test
  fun `cancel clears editing form without writing`() = runTest {
    val original = weight("existing", now.minusSeconds(3_600))
    val events = FakeEventRepository(listOf(original))
    val viewModel = viewModel(events)
    viewModel.edit(original.id)
    runCurrent()
    viewModel.setWeightKg("80")
    viewModel.cancel()
    runCurrent()
    assertEquals(listOf(original), events.events.value)
    assertEquals(BodyUiState(day = today.toString()), viewModel.uiState.value)
  }

  @Test
  fun `edit uses update preserves contract and same day time while clearing known fields`() = runTest {
    val original = weight("existing", Instant.parse("2026-10-18T23:45:12Z")).copy(
      source = EventSource.VOICE, title = "Registro original", tags = listOf("teste"),
      rawText = "peso original", confidence = 0.8, dedupeKey = "original", externalId = "remote",
      metadata = mapOf("waist_cm" to "80", "hip_cm" to "90", "chest_cm" to "100", "unknown" to "keep"),
      createdAt = now.minusSeconds(86_400),
    )
    val events = FakeEventRepository(listOf(original))
    val viewModel = viewModel(events)
    viewModel.edit(original.id)
    runCurrent()
    assertEquals(original.id, viewModel.uiState.value.editingId)
    assertEquals("2026-10-18", viewModel.uiState.value.day)
    assertEquals("80", viewModel.uiState.value.waistCm)
    assertEquals("90", viewModel.uiState.value.hipCm)
    assertEquals("100", viewModel.uiState.value.chestCm)
    viewModel.setWeightKg("")
    viewModel.setWaistCm("")
    viewModel.setChestCm("101")
    viewModel.submit()
    runCurrent()
    assertEquals(listOf(original.copy(
      quantity = null, unit = null,
      metadata = mapOf("hip_cm" to "90", "chest_cm" to "101", "unknown" to "keep"),
      updatedAt = now,
    )), events.events.value)
  }

  @Test
  fun `edit changes date preserving local time and clamps today to now`() = runTest {
    val original = weight("existing", Instant.parse("2026-10-18T23:45:12Z"))
    val events = FakeEventRepository(listOf(original))
    val viewModel = viewModel(events)
    viewModel.edit(original.id)
    runCurrent()
    viewModel.setDay("2026-10-19")
    viewModel.submit()
    runCurrent()
    assertEquals(Instant.parse("2026-10-19T23:45:12Z"), events.events.value.single().occurredAt)
    viewModel.edit(original.id)
    runCurrent()
    viewModel.setDay(today.toString())
    viewModel.submit()
    runCurrent()
    assertEquals(now, events.events.value.single().occurredAt)
  }

  @Test
  fun `missing or dismissed edit is never recreated`() = runTest {
    for (status in listOf<EventStatus?>(null, EventStatus.DISMISSED)) {
      val original = weight("existing", now.minusSeconds(3_600))
      val events = FakeEventRepository(listOf(original))
      val viewModel = viewModel(events)
      viewModel.edit(original.id)
      runCurrent()
      viewModel.setWeightKg("80")
      if (status == null) events.delete(original.id) else events.dismiss(original.id)
      viewModel.submit()
      runCurrent()
      assertEquals("Registro não encontrado.", viewModel.uiState.value.error)
      assertEquals("80", viewModel.uiState.value.weightKg)
      assertEquals(original.id, viewModel.uiState.value.editingId)
      assertFalse(viewModel.uiState.value.isSubmitting)
      if (status == null) assertTrue(events.events.value.isEmpty())
      else assertEquals(original.copy(status = status), events.events.value.single())
      viewModel.cancel()
      viewModel.edit(original.id)
      runCurrent()
      assertEquals("Registro não encontrado.", viewModel.uiState.value.error)
      assertNull(viewModel.uiState.value.editingId)
    }
  }

  @Test
  fun `update failure preserves edit and permits retry`() = runTest {
    val original = weight("existing", now.minusSeconds(3_600))
    val saved = FakeEventRepository(listOf(original))
    var fail = true
    val events = object : EventRepository by saved {
      override suspend fun update(event: Event) {
        if (fail) error("falha local")
        saved.update(event)
      }
    }
    val viewModel = viewModel(events)
    viewModel.edit(original.id)
    runCurrent()
    viewModel.setWeightKg("80")
    viewModel.submit()
    runCurrent()
    assertEquals(original, saved.events.value.single())
    assertEquals(original.id, viewModel.uiState.value.editingId)
    assertEquals("80", viewModel.uiState.value.weightKg)
    assertEquals("Não foi possível registrar. Tente novamente.", viewModel.uiState.value.error)
    fail = false
    viewModel.submit()
    runCurrent()
    assertEquals(80.0, saved.events.value.single().quantity!!, 0.0)
    assertNull(viewModel.uiState.value.editingId)
  }

  @Test
  fun `projection queries all confirmed weights and keeps preceding samples for first chart average`() = runTest {
    val firstDate = today.minusDays(29)
    val first = firstDate.atTime(12, 0).atZone(zone).toInstant()
    val old = firstDate.minusDays(6).atTime(12, 0).atZone(zone).toInstant()
    val future = weight("future", now.plusSeconds(1), 99.0)
    val initial = (0 until 501).map { weight("old-$it", old.minusSeconds(it.toLong()), 70.0) } + listOf(
      weight("first", first, 80.0), weight("latest", now, 75.0), future,
      weight("pending", now, 90.0).copy(status = EventStatus.PENDING),
      weight("dismissed", now, 90.0).copy(status = EventStatus.DISMISSED),
      weight("other", now, 90.0).copy(type = EventType.WATER),
    )
    val saved = FakeEventRepository(initial)
    var limitUsed = 0
    val events = object : EventRepository by saved {
      override fun observeTimeline(filter: TimelineFilter, limit: Int): Flow<List<Event>> {
        limitUsed = limit
        return saved.observeTimeline(filter, limit)
      }
    }
    val viewModel = viewModel(events)
    backgroundScope.launch { viewModel.summary.collect {} }
    backgroundScope.launch { viewModel.history.collect {} }
    runCurrent()
    assertEquals(Int.MAX_VALUE, limitUsed)
    assertEquals(setOf(EventType.WEIGHT), saved.lastFilter?.types)
    assertEquals(setOf(EventStatus.CONFIRMED), saved.lastFilter?.statuses)
    assertNull(saved.lastFilter?.from)
    assertNull(saved.lastFilter?.to)
    assertEquals(listOf(firstDate, today), viewModel.summary.value.series.map { it.date })
    assertEquals(75.0, viewModel.summary.value.series.first().average.weightKg!!, 0.0)
    assertEquals(2, viewModel.summary.value.series.first().average.samples)
    assertEquals("latest", viewModel.summary.value.latestWeight?.id)
    assertEquals(504, viewModel.history.value.size)
    assertEquals("future", viewModel.history.value.first().id)
  }

  @Test
  fun `empty and measurement only projections have no weight graph`() = runTest {
    val events = FakeEventRepository()
    val viewModel = viewModel(events)
    backgroundScope.launch { viewModel.summary.collect {} }
    backgroundScope.launch { viewModel.history.collect {} }
    runCurrent()
    assertTrue(viewModel.history.value.isEmpty())
    assertTrue(viewModel.summary.value.series.isEmpty())
    assertNull(viewModel.summary.value.currentAverage.weightKg)
    events.record(weight("measure", now).copy(quantity = null, unit = null, metadata = mapOf("waist_cm" to "80")))
    runCurrent()
    assertEquals(1, viewModel.history.value.size)
    assertTrue(viewModel.summary.value.series.isEmpty())
    assertNull(viewModel.summary.value.latestWeight)
    assertEquals(80.0, viewModel.summary.value.latestMeasurements.getValue("waist_cm").valueCm, 0.0)
  }

  @Test
  fun `clock tick refreshes chart window and averages without repository emission`() = runTest {
    val firstDay = today.minusDays(29)
    val events = FakeEventRepository(listOf(
      weight("first", firstDay.atTime(12, 0).atZone(zone).toInstant(), 70.0),
      weight("future", now.plusSeconds(1), 80.0),
    ))
    val clock = MutableClock(now, zone)
    val viewModel = viewModel(events, clock)
    backgroundScope.launch { viewModel.summary.collect {} }
    runCurrent()
    assertEquals(listOf(firstDay), viewModel.summary.value.series.map { it.date })
    assertEquals("first", viewModel.summary.value.latestWeight?.id)
    assertNull(viewModel.summary.value.currentAverage.weightKg)

    clock.current = now.plusSeconds(86_400)
    advanceTimeBy(60_000)
    runCurrent()

    assertEquals(listOf(today), viewModel.summary.value.series.map { it.date })
    assertEquals("future", viewModel.summary.value.latestWeight?.id)
    assertEquals(80.0, viewModel.summary.value.currentAverage.weightKg!!, 0.0)
    assertEquals(1, viewModel.summary.value.currentAverage.samples)
  }

  @Test
  fun `discard latest restores previous weight with lock before launch`() = runTest {
    val saved = FakeEventRepository(listOf(weight("previous", now.minusSeconds(3_600), 70.0), weight("latest", now, 75.0)))
    val gate = CompletableDeferred<Unit>()
    var calls = 0
    val events = object : EventRepository by saved {
      override suspend fun dismiss(id: String) {
        calls++
        gate.await()
        saved.dismiss(id)
      }
    }
    val viewModel = viewModel(events)
    backgroundScope.launch { viewModel.summary.collect {} }
    backgroundScope.launch { viewModel.history.collect {} }
    runCurrent()
    viewModel.dismiss("latest")
    assertTrue(viewModel.uiState.value.isSubmitting)
    viewModel.dismiss("latest")
    runCurrent()
    assertEquals("latest", viewModel.summary.value.latestWeight?.id)
    gate.complete(Unit)
    runCurrent()
    assertEquals(1, calls)
    assertFalse(viewModel.uiState.value.isSubmitting)
    assertEquals("previous", viewModel.summary.value.latestWeight?.id)
    assertEquals(listOf("previous"), viewModel.history.value.map { it.id })
    assertEquals(EventStatus.DISMISSED, saved.events.value.first { it.id == "latest" }.status)
  }

  @Test
  fun `discard failure keeps form and allows retry`() = runTest {
    val original = weight("existing", now)
    val saved = FakeEventRepository(listOf(original))
    var fail = true
    val events = object : EventRepository by saved {
      override suspend fun dismiss(id: String) {
        if (fail) error("falha local")
        saved.dismiss(id)
      }
    }
    val viewModel = viewModel(events)
    viewModel.setWaistCm("80")
    viewModel.dismiss(original.id)
    runCurrent()
    assertEquals(original, saved.events.value.single())
    assertEquals("80", viewModel.uiState.value.waistCm)
    assertEquals("Não foi possível registrar. Tente novamente.", viewModel.uiState.value.error)
    assertFalse(viewModel.uiState.value.isSubmitting)
    fail = false
    viewModel.dismiss(original.id)
    runCurrent()
    assertEquals(EventStatus.DISMISSED, saved.events.value.single().status)
    assertEquals("80", viewModel.uiState.value.waistCm)
    assertNull(viewModel.uiState.value.error)
  }

  private fun viewModel(events: EventRepository, clock: Clock = Clock.fixed(now, zone)) = BodyViewModel(events, clock, zone)
    .also { store.put("body-${nextViewModel++}", it) }

  private fun weight(id: String, at: Instant, kg: Double = 70.0) = Event(
    id = id, occurredAt = at, type = EventType.WEIGHT, source = EventSource.MANUAL,
    quantity = kg, unit = "kg",
  )

  private class MutableClock(var current: Instant, private val currentZone: ZoneId) : Clock() {
    override fun instant(): Instant = current
    override fun getZone(): ZoneId = currentZone
    override fun withZone(zone: ZoneId): Clock = Clock.fixed(current, zone)
  }
}
