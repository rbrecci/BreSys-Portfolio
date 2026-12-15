package com.saker.bresys.feature.habits

import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.data.EventRepository
import com.saker.bresys.core.data.Item
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.habits.HABIT_KIND
import com.saker.bresys.core.habits.HabitActions
import com.saker.bresys.core.habits.PER_WEEK_KEY
import com.saker.bresys.core.habits.ROUTINE_KIND
import com.saker.bresys.core.habits.STEPS_KEY
import com.saker.bresys.feature.FakeEventRepository
import com.saker.bresys.feature.FakeItemRepository
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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
class HabitsViewModelTest {

  // 12:00 em Sao Paulo, quarta 2026-10-21.
  private val now = Instant.parse("2026-10-21T15:00:00Z")
  private val clock = Clock.fixed(now, APP_ZONE)
  private val today = LocalDate.parse("2026-10-21")
  private val fakeEvents = FakeEventRepository()
  private val items = FakeItemRepository(now = now)

  private var recordCalls = 0
  private var gate: CompletableDeferred<Unit>? = null
  private val events: EventRepository =
    object : EventRepository by fakeEvents {
      override suspend fun record(event: Event): String {
        recordCalls += 1
        gate?.await()
        return fakeEvents.record(event)
      }
    }

  private fun model() = HabitsViewModel(HabitActions(events, clock, APP_ZONE), items, events, clock, APP_ZONE)

  @Before
  fun setUp() {
    Dispatchers.setMain(StandardTestDispatcher())
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  private fun habit(id: String = "h1", perWeek: String? = null) =
    Item(
      id = id,
      kind = HABIT_KIND,
      title = "Hábito $id",
      data = perWeek?.let { mapOf(PER_WEEK_KEY to it) } ?: emptyMap(),
    )

  private fun routine(id: String = "r1", steps: String = "Acordar\nBeber água\nAlongar") =
    Item(id = id, kind = ROUTINE_KIND, title = "Rotina $id", data = mapOf(STEPS_KEY to steps))

  private fun check(
    itemId: String,
    day: String,
    step: Int? = null,
    total: Int? = null,
    status: EventStatus = EventStatus.CONFIRMED,
  ): Event {
    val metadata =
      buildMap {
        put("item_id", itemId)
        step?.let { put("step", it.toString()) }
        total?.let { put("steps_total", it.toString()) }
      }
    return Event(
      id = "e-$itemId-$day-${step ?: "h"}",
      occurredAt = LocalDate.parse(day).atTime(LocalTime.NOON).atZone(APP_ZONE).toInstant(),
      type = EventType.HABIT_CHECK,
      source = EventSource.MANUAL,
      status = status,
      metadata = metadata,
    )
  }

  private suspend fun seed(vararg list: Event) {
    list.forEach { fakeEvents.record(it) }
  }

  private fun TestScope.watch(model: HabitsViewModel) {
    backgroundScope.launch { model.uiState.collect {} }
    runCurrent()
  }

  private fun HabitsViewModel.habitCard(id: String) = uiState.value.habits.single { it.item.id == id }

  private fun HabitsViewModel.routineCard(id: String) = uiState.value.routines.single { it.item.id == id }

  @Test
  fun `a forca e o doneToday seguem o exemplo da matematica`() = runTest {
    items.save(habit())
    seed(check("h1", "2026-10-17"), check("h1", "2026-10-18"), check("h1", "2026-10-19"), check("h1", "2026-10-21"))
    val model = model()
    watch(model)

    val card = model.habitCard("h1")
    assertEquals(37, card.strength!!.percent)
    assertTrue(card.doneToday)
  }

  @Test
  fun `habito sem checks nao tem forca nem dia feito`() = runTest {
    items.save(habit())
    val model = model()
    watch(model)

    val card = model.habitCard("h1")
    assertNull(card.strength)
    assertFalse(card.doneToday)
    assertEquals(0, card.weekCount)
    assertTrue(card.week.none { it.done })
  }

  @Test
  fun `a faixa tem sete dias terminando hoje e marca so os feitos`() = runTest {
    items.save(habit())
    seed(check("h1", "2026-10-17"), check("h1", "2026-10-19"), check("h1", "2026-10-21"))
    val model = model()
    watch(model)

    val week = model.habitCard("h1").week
    assertEquals(7, week.size)
    assertEquals(LocalDate.parse("2026-10-15"), week.first().day)
    assertEquals(today, week.last().day)
    assertEquals(
      listOf("2026-10-17", "2026-10-19", "2026-10-21").map(LocalDate::parse),
      week.filter { it.done }.map { it.day },
    )
  }

  @Test
  fun `o progresso da semana conta de segunda ate hoje contra a meta`() = runTest {
    items.save(habit(perWeek = "3"))
    seed(check("h1", "2026-10-17"), check("h1", "2026-10-19"), check("h1", "2026-10-21"))
    val model = model()
    watch(model)

    val card = model.habitCard("h1")
    assertEquals(2, card.weekCount)
    assertEquals(3, card.perWeek)
  }

  @Test
  fun `sem meta guardada a meta e todo dia`() = runTest {
    items.save(habit())
    val model = model()
    watch(model)

    assertEquals(7, model.habitCard("h1").perWeek)
  }

  @Test
  fun `check de lembrete e check descartado nao contam`() = runTest {
    items.save(habit())
    fakeEvents.record(
      Event(
        id = "rem",
        occurredAt = now,
        type = EventType.HABIT_CHECK,
        source = EventSource.REMINDER,
        status = EventStatus.CONFIRMED,
        metadata = mapOf("reminder_id" to "h1"),
      ),
    )
    seed(check("h1", "2026-10-20", status = EventStatus.DISMISSED))
    val model = model()
    watch(model)

    val card = model.habitCard("h1")
    assertNull(card.strength)
    assertFalse(card.doneToday)
  }

  @Test
  fun `rotina incompleta mostra os passos de hoje e nao conta o dia`() = runTest {
    items.save(routine())
    seed(check("r1", "2026-10-21", step = 0, total = 3), check("r1", "2026-10-21", step = 2, total = 3))
    val model = model()
    watch(model)

    val card = model.routineCard("r1")
    assertEquals(listOf("Acordar", "Beber água", "Alongar"), card.steps.map { it.label })
    assertEquals(listOf(true, false, true), card.steps.map { it.done })
    assertFalse(card.doneToday)
    assertNull(card.strength)
  }

  @Test
  fun `rotina completa conta o dia e ganha forca`() = runTest {
    items.save(routine())
    seed(*(0..2).map { check("r1", "2026-10-21", step = it, total = 3) }.toTypedArray())
    val model = model()
    watch(model)

    val card = model.routineCard("r1")
    assertTrue(card.steps.all { it.done })
    assertTrue(card.doneToday)
    assertEquals(10, card.strength!!.percent)
    assertEquals(today, card.week.last().day)
    assertTrue(card.week.last().done)
  }

  @Test
  fun `rotina editada continua completa nos dias antigos pelo total do evento`() = runTest {
    items.save(routine(steps = "A\nB\nC\nD"))
    seed(*(0..2).map { check("r1", "2026-10-20", step = it, total = 3) }.toTypedArray())
    val model = model()
    watch(model)

    val card = model.routineCard("r1")
    assertTrue(card.week.single { it.day == LocalDate.parse("2026-10-20") }.done)
    assertEquals(10, card.strength!!.percent)
    assertFalse(card.doneToday)
  }

  @Test
  fun `tocar no dia grava o check e toque duplo roda uma vez`() = runTest {
    val item = habit()
    items.save(item)
    val model = model()
    watch(model)
    val open = CompletableDeferred<Unit>()
    gate = open

    model.toggleDay(item, today)
    model.toggleDay(item, today)
    runCurrent()
    assertEquals(1, recordCalls)
    assertEquals(1, model.uiState.value.busy.size)

    open.complete(Unit)
    runCurrent()
    assertTrue(model.uiState.value.busy.isEmpty())
    assertTrue(model.habitCard("h1").doneToday)
  }

  @Test
  fun `tocar de novo desmarca o dia sem apagar o evento`() = runTest {
    val item = habit()
    items.save(item)
    val model = model()
    watch(model)

    model.toggleDay(item, today)
    runCurrent()
    model.toggleDay(item, today)
    runCurrent()

    assertFalse(model.habitCard("h1").doneToday)
    assertEquals(EventStatus.DISMISSED, fakeEvents.events.value.single().status)
  }

  @Test
  fun `tocar no passo marca so aquele passo de hoje`() = runTest {
    val item = routine()
    items.save(item)
    val model = model()
    watch(model)

    model.toggleStep(item, 1)
    runCurrent()

    assertEquals(listOf(false, true, false), model.routineCard("r1").steps.map { it.done })
  }

  @Test
  fun `arquivar tira o habito da tela e guarda os eventos`() = runTest {
    val item = habit()
    items.save(item)
    seed(check("h1", "2026-10-21"))
    val model = model()
    watch(model)

    model.archive(item)
    runCurrent()

    assertTrue(model.uiState.value.habits.isEmpty())
    assertNotNull(items.byId("h1")!!.archivedAt)
    assertEquals(1, fakeEvents.events.value.size)
  }

  // Indice 0 e o dia today-20 e 19 e ontem: janela de 20 dias, sem check hoje.
  private suspend fun seedIndices(id: String, indices: Iterable<Int>) {
    indices.forEach { seed(check(id, today.minusDays(20L - it).toString())) }
  }

  @Test
  fun `par positivo aparece no estado com indice de virgula decimal`() = runTest {
    items.save(habit("a"))
    items.save(habit("b"))
    seedIndices("a", 0..7)
    seedIndices("b", (0..5) + listOf(8, 9))
    val model = model()
    watch(model)

    val pair = model.uiState.value.pairs.single()
    assertEquals(0.5833, pair.phi, 1e-4)
    assertEquals("Hábito a e Hábito b costumam acontecer no mesmo dia (índice 0,58).", pair.text)
  }

  @Test
  fun `par negativo usa hifen no indice e diz que costuma pular`() = runTest {
    items.save(habit("a"))
    items.save(habit("b"))
    seedIndices("a", (0..18 step 2))
    seedIndices("b", (1..19 step 2))
    val model = model()
    watch(model)

    val pair = model.uiState.value.pairs.single()
    assertEquals("Nos dias em que você faz Hábito a, costuma pular Hábito b (índice -1,00).", pair.text)
    assertFalse(pair.text.any { it.code in listOf(0x2212, 0x2013, 0x2014) })
  }

  @Test
  fun `par com indice abaixo de 0,3 nao aparece`() = runTest {
    items.save(habit("a"))
    items.save(habit("b"))
    seedIndices("a", 0..9)
    seedIndices("b", (0..4) + (10..14))
    val model = model()
    watch(model)

    assertTrue(model.uiState.value.pairs.isEmpty())
  }

  @Test
  fun `um habito so nao forma par`() = runTest {
    items.save(habit("a"))
    seedIndices("a", (0..18 step 2))
    val model = model()
    watch(model)

    assertTrue(model.uiState.value.pairs.isEmpty())
  }

  @Test
  fun `no maximo tres pares e empate de indice sai por id`() = runTest {
    listOf("d", "b", "a", "c").forEach {
      items.save(habit(it))
      seedIndices(it, (0..18 step 2))
    }
    val model = model()
    watch(model)

    val pairs = model.uiState.value.pairs
    assertEquals(3, pairs.size)
    assertEquals(
      listOf("Hábito a" to "Hábito b", "Hábito a" to "Hábito c", "Hábito a" to "Hábito d"),
      pairs.map { it.firstTitle to it.secondTitle },
    )
  }

  @Test
  fun `rotina e habito entram juntos nos pares`() = runTest {
    items.save(habit("a"))
    items.save(routine("r"))
    seedIndices("a", (0..18 step 2))
    (0..18 step 2).forEach { seed(check("r", today.minusDays(20L - it).toString(), step = 0, total = 1)) }
    val model = model()
    watch(model)

    assertEquals(1, model.uiState.value.pairs.size)
  }

  @Test
  fun `semanas que bateram a meta nao contam a semana atual`() = runTest {
    items.save(habit(perWeek = "2"))
    seed(check("h1", "2026-10-13"), check("h1", "2026-10-14"), check("h1", "2026-10-19"), check("h1", "2026-10-21"))
    val model = model()
    watch(model)

    val consistency = model.habitCard("h1").consistency
    assertEquals(12, consistency.weeks.size)
    assertEquals(LocalDate.parse("2026-10-19"), consistency.weeks.last().weekStart)
    assertTrue(consistency.weeks.last().hit)
    assertEquals(1, consistency.hitWeeks)
  }

  @Test
  fun `habito novo nao tem dia perdido antes do primeiro check nem no futuro`() = runTest {
    items.save(habit())
    seed(check("h1", "2026-10-19"), check("h1", "2026-10-21"))
    val model = model()
    watch(model)

    val consistency = model.habitCard("h1").consistency
    assertEquals(GridCell.EMPTY, consistency.cellOf(LocalDate.parse("2026-10-18")))
    assertEquals(GridCell.DONE, consistency.cellOf(LocalDate.parse("2026-10-19")))
    assertEquals(GridCell.MISSED, consistency.cellOf(LocalDate.parse("2026-10-20")))
    assertEquals(GridCell.DONE, consistency.cellOf(LocalDate.parse("2026-10-21")))
    assertEquals(GridCell.EMPTY, consistency.cellOf(LocalDate.parse("2026-10-22")))
  }

  @Test
  fun `habito sem checks tem a grade toda vazia`() = runTest {
    items.save(habit())
    val model = model()
    watch(model)

    val consistency = model.habitCard("h1").consistency
    assertEquals(GridCell.EMPTY, consistency.cellOf(today))
    assertEquals(0, consistency.hitWeeks)
  }
}
