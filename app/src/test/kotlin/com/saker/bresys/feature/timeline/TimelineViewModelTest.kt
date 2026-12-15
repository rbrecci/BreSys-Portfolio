package com.saker.bresys.feature.timeline

import com.saker.bresys.core.events.Event
import com.saker.bresys.core.data.EventRepository
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import com.saker.bresys.feature.FakeEventRepository
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TimelineViewModelTest {

  private val zone = ZoneId.of("America/Sao_Paulo")
  private val now: Instant = Instant.parse("2026-10-05T15:00:00Z")
  private val clock: Clock = Clock.fixed(now, zone)

  private val water =
    Event(
      id = "w1",
      occurredAt = Instant.parse("2026-10-05T12:00:00Z"),
      type = EventType.WATER,
      source = EventSource.REMINDER,
      title = "Copo de agua",
      quantity = 250.0,
      unit = "ml",
    )

  private val expense =
    Event(
      id = "x1",
      occurredAt = Instant.parse("2026-10-04T18:00:00Z"),
      type = EventType.EXPENSE,
      source = EventSource.VOICE,
      title = "Cafe na padaria",
      amountCents = 900,
    )

  private val oldNote =
    Event(
      id = "n1",
      occurredAt = Instant.parse("2026-09-01T10:00:00Z"),
      type = EventType.NOTE,
      source = EventSource.MANUAL,
      title = "Nota antiga",
    )

  private val dismissed =
    Event(
      id = "d1",
      occurredAt = Instant.parse("2026-10-05T10:00:00Z"),
      type = EventType.NOTE,
      source = EventSource.VOICE,
      title = "Descartada",
      status = EventStatus.DISMISSED,
    )

  private val all = listOf(water, expense, oldNote, dismissed)

  @Before
  fun setUp() {
    Dispatchers.setMain(UnconfinedTestDispatcher())
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  @Test
  fun `agrupa por dia em ordem decrescente e esconde descartado por padrao`() = runTest {
    val repository = FakeEventRepository(all, zone)
    val viewModel = TimelineViewModel(repository, clock, zone, backgroundScope)

    val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }
    runCurrent()

    val groups = viewModel.uiState.value.groups
    assertEquals(listOf(LocalDate.of(2026, 10, 5), LocalDate.of(2026, 10, 4)), groups.map { it.date })
    assertEquals(listOf("w1"), groups.first().events.map { it.id })
    assertEquals(LocalDate.of(2026, 10, 5), viewModel.uiState.value.today)
    job.cancel()
  }

  @Test
  fun `periodo de sete dias corta o evento antigo`() = runTest {
    val repository = FakeEventRepository(all, zone)
    val viewModel = TimelineViewModel(repository, clock, zone, backgroundScope)

    val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }
    runCurrent()

    val ids = viewModel.uiState.value.groups.flatMap { group -> group.events.map { it.id } }
    assertTrue("n1" !in ids)

    viewModel.setPeriod(TimelinePeriod.ALL)
    runCurrent()

    val widened = viewModel.uiState.value.groups.flatMap { group -> group.events.map { it.id } }
    assertTrue("n1" in widened)
    assertEquals(null, repository.lastFilter!!.from)
    job.cancel()
  }

  @Test
  fun `periodo hoje comeca na meia noite do fuso de apresentacao`() = runTest {
    val repository = FakeEventRepository(all, zone)
    val viewModel = TimelineViewModel(repository, clock, zone, backgroundScope)

    val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }
    runCurrent()
    viewModel.setPeriod(TimelinePeriod.TODAY)
    runCurrent()

    assertEquals(Instant.parse("2026-10-05T03:00:00Z"), repository.lastFilter!!.from)
    assertEquals(listOf(LocalDate.of(2026, 10, 5)), viewModel.uiState.value.groups.map { it.date })
    job.cancel()
  }

  @Test
  fun `busca por texto chega ao filtro e recorta o resultado`() = runTest {
    val repository = FakeEventRepository(all, zone)
    val viewModel = TimelineViewModel(repository, clock, zone, backgroundScope)

    val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }
    runCurrent()
    viewModel.setText("  cafe  ")
    runCurrent()

    assertEquals("cafe", repository.lastFilter!!.query)
    assertEquals(listOf("x1"), viewModel.uiState.value.groups.flatMap { group -> group.events.map { it.id } })
    job.cancel()
  }

  @Test
  fun `filtro de tipo e de origem acumula e o limpar volta ao padrao`() = runTest {
    val repository = FakeEventRepository(all, zone)
    val viewModel = TimelineViewModel(repository, clock, zone, backgroundScope)

    val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }
    runCurrent()

    viewModel.toggleType(EventType.EXPENSE)
    viewModel.toggleSource(EventSource.VOICE)
    runCurrent()

    assertEquals(setOf(EventType.EXPENSE), repository.lastFilter!!.types)
    assertEquals(setOf(EventSource.VOICE), repository.lastFilter!!.sources)
    assertEquals(listOf("x1"), viewModel.uiState.value.groups.flatMap { group -> group.events.map { it.id } })

    viewModel.toggleType(EventType.EXPENSE)
    runCurrent()
    assertTrue(repository.lastFilter!!.types.isEmpty())

    viewModel.clearFilters()
    runCurrent()
    assertTrue(repository.lastFilter!!.sources.isEmpty())
    assertEquals(
      setOf(EventStatus.CONFIRMED, EventStatus.PENDING),
      repository.lastFilter!!.statuses,
    )
    job.cancel()
  }

  @Test
  fun `status descartado aparece quando e escolhido`() = runTest {
    val repository = FakeEventRepository(all, zone)
    val viewModel = TimelineViewModel(repository, clock, zone, backgroundScope)

    val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }
    runCurrent()
    viewModel.toggleStatus(EventStatus.DISMISSED)
    runCurrent()

    val ids = viewModel.uiState.value.groups.flatMap { group -> group.events.map { it.id } }
    assertTrue("d1" in ids)
    job.cancel()
  }

  @Test
  fun `edicao salva titulo e quantidade corrigidos`() = runTest {
    val repository = FakeEventRepository(all, zone)
    val viewModel = TimelineViewModel(repository, clock, zone, backgroundScope)

    val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }
    runCurrent()
    viewModel.edit(water, "Copo grande", "500")
    runCurrent()

    val saved = repository.events.value.single { it.id == "w1" }
    assertEquals("Copo grande", saved.title)
    assertEquals(500.0, saved.quantity!!, 0.001)
    assertEquals(now, saved.updatedAt)
    job.cancel()
  }

  @Test
  fun pluggyIsVisibleButCannotBeEdited() = runTest {
    assertConnectorReadOnly(EventSource.PLUGGY, EventType.EXPENSE)
  }

  @Test
  fun githubIsVisibleButCannotBeEdited() = runTest {
    assertConnectorReadOnly(EventSource.GITHUB, EventType.COMMIT)
  }

  private suspend fun TestScope.assertConnectorReadOnly(source: EventSource, type: EventType) {
    val imported = expense.copy(id = "connector", source = source, type = type, updatedAt = now.minusSeconds(60))
    val backing = FakeEventRepository(listOf(imported), zone)
    var updates = 0
    val repository = object : EventRepository by backing {
      override suspend fun update(event: Event) { updates++; backing.update(event) }
    }
    val viewModel = TimelineViewModel(repository, clock, zone, backgroundScope)
    val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
      viewModel.uiState.collect {}
    }
    try {
      runCurrent()
      assertEquals(listOf(imported), viewModel.uiState.value.groups.flatMap { it.events })
      // Chamada direta também precisa ser inofensiva, mesmo que a tela esconda a edição.
      viewModel.edit(imported, "Alterado", "99")
      runCurrent()
      assertEquals(0, updates)
      assertEquals(listOf(imported), backing.events.value)
      assertFalse(viewModel.canEdit(imported))
    } finally {
      collector.cancel()
    }
  }

  @Test
  fun manualEventRemainsEditableAndPersistsChanges() = runTest {
    val manual = oldNote.copy(occurredAt = now, createdAt = now.minusSeconds(60), updatedAt = now.minusSeconds(60))
    val repository = FakeEventRepository(listOf(manual), zone)
    val viewModel = TimelineViewModel(repository, clock, zone, backgroundScope)

    assertTrue(viewModel.canEdit(manual))
    viewModel.edit(manual, "  Corrigido  ", "2")
    runCurrent()

    assertEquals(manual.copy(title = "Corrigido", quantity = 2.0, updatedAt = now), repository.events.value.single())
  }

  @Test
  fun mealRequiresDescriptionEvenWhenCalledDirectly() = runTest {
    val meal = water.copy(type = EventType.MEAL, quantity = null, unit = null)
    val repository = FakeEventRepository(listOf(meal), zone)
    val viewModel = TimelineViewModel(repository, clock, zone, backgroundScope)

    assertFalse(viewModel.canSaveEdit(meal, "   ", ""))
    viewModel.edit(meal, "   ", "")
    runCurrent()

    assertEquals(meal, repository.events.value.single())
  }

  @Test
  fun mealCorrectionClearsQuantityAndUnitWithoutLosingOtherFields() = runTest {
    val meal = water.copy(
      type = EventType.MEAL,
      source = EventSource.VOICE,
      status = EventStatus.PENDING,
      rawText = "comi arroz",
      tags = listOf("casa"),
      confidence = 0.8,
      metadata = mapOf("restored" to "preservar"),
      createdAt = now.minusSeconds(60),
    )
    val repository = FakeEventRepository(listOf(meal), zone)
    val viewModel = TimelineViewModel(repository, clock, zone, backgroundScope)

    assertTrue(viewModel.canSaveEdit(meal, "  Arroz e feijão  ", "99"))
    viewModel.edit(meal, "  Arroz e feijão  ", "99")
    runCurrent()

    assertEquals(
      meal.copy(title = "Arroz e feijão", quantity = null, unit = null, updatedAt = now),
      repository.events.value.single(),
    )
  }

  @Test
  fun weightCorrectionRejectsInvalidOrMissingWeightWithoutMeasurements() = runTest {
    val weight = water.copy(type = EventType.WEIGHT, quantity = 80.0, unit = "kg")
    val repository = FakeEventRepository(listOf(weight), zone)
    val viewModel = TimelineViewModel(repository, clock, zone, backgroundScope)

    for (quantity in listOf("", "  ", "0", "-1", "NaN", "Infinity", "1e2", "abc")) {
      assertFalse(quantity, viewModel.canSaveEdit(weight, "Peso", quantity))
      viewModel.edit(weight, "Peso", quantity)
      runCurrent()
      assertEquals(quantity, weight, repository.events.value.single())
    }
  }

  @Test
  fun weightCanBeAddedToMeasurementsAndPreservesMetadataAndPendingStatus() = runTest {
    val weight = water.copy(
      type = EventType.WEIGHT,
      source = EventSource.VOICE,
      status = EventStatus.PENDING,
      quantity = null,
      unit = null,
      rawText = "meu peso",
      tags = listOf("corpo"),
      confidence = 0.7,
      metadata = mapOf("waist_cm" to "090.00", "hip_cm" to "95.5", "unknown" to "preservar"),
      createdAt = now.minusSeconds(60),
    )
    val repository = FakeEventRepository(listOf(weight), zone)
    val viewModel = TimelineViewModel(repository, clock, zone, backgroundScope)

    assertTrue(viewModel.canSaveEdit(weight, "  Peso corrigido  ", " 82,5 "))
    viewModel.edit(weight, "  Peso corrigido  ", " 82,5 ")
    runCurrent()

    assertEquals(
      weight.copy(title = "Peso corrigido", quantity = 82.5, unit = "kg", updatedAt = now),
      repository.events.value.single(),
    )
  }

  @Test
  fun removingWeightKeepsMeasurementsAndClearsUnit() = runTest {
    val weight = water.copy(
      type = EventType.WEIGHT,
      quantity = 80.0,
      unit = "kg",
      metadata = mapOf("chest_cm" to "101.50", "unknown" to "preservar"),
    )
    val repository = FakeEventRepository(listOf(weight), zone)
    val viewModel = TimelineViewModel(repository, clock, zone, backgroundScope)

    assertTrue(viewModel.canSaveEdit(weight, "Medidas", ""))
    viewModel.edit(weight, "Medidas", "")
    runCurrent()

    assertEquals(
      weight.copy(title = "Medidas", quantity = null, unit = null, updatedAt = now),
      repository.events.value.single(),
    )
  }

  @Test
  fun invalidExistingMeasurementBlocksWeightCorrection() = runTest {
    for (measurement in listOf("0", "-1", "NaN", "ilegível")) {
      val weight = water.copy(type = EventType.WEIGHT, unit = "kg", metadata = mapOf("waist_cm" to measurement))
      val repository = FakeEventRepository(listOf(weight), zone)
      val viewModel = TimelineViewModel(repository, clock, zone, backgroundScope)

      assertFalse(viewModel.canSaveEdit(weight, "Peso", "82,5"))
      viewModel.edit(weight, "Peso", "82,5")
      runCurrent()
      assertEquals(weight, repository.events.value.single())
    }
  }

  @Test
  fun otherTypesKeepTheirExistingCorrectionRules() = runTest {
    for (type in listOf(EventType.WATER, EventType.SLEEP, EventType.TASK)) {
      val event = water.copy(type = type, metadata = mapOf("unknown" to "preservar"))
      val repository = FakeEventRepository(listOf(event), zone)
      val viewModel = TimelineViewModel(repository, clock, zone, backgroundScope)

      assertTrue(viewModel.canSaveEdit(event, "  ", "inválido"))
      viewModel.edit(event, "  ", "inválido")
      runCurrent()
      assertEquals(event.copy(title = null, quantity = null, updatedAt = now), repository.events.value.single())
    }
  }
}
