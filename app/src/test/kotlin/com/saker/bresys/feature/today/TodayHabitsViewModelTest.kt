package com.saker.bresys.feature.today

import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.data.Item
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.habits.HABIT_KIND
import com.saker.bresys.core.habits.HabitActions
import com.saker.bresys.core.habits.ROUTINE_KIND
import com.saker.bresys.core.habits.STEPS_KEY
import com.saker.bresys.feature.FakeEventRepository
import com.saker.bresys.feature.FakeItemRepository
import java.time.Clock
import java.time.Instant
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TodayHabitsViewModelTest {

  // 12:00 em Sao Paulo, quarta 2026-10-21.
  private val now = Instant.parse("2026-10-21T15:00:00Z")
  private val clock = Clock.fixed(now, APP_ZONE)
  private val events = FakeEventRepository()
  private val items = FakeItemRepository(now = now)

  @Before
  fun setUp() {
    Dispatchers.setMain(StandardTestDispatcher())
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  private fun model() = TodayHabitsViewModel(HabitActions(events, clock, APP_ZONE), items, events, clock, APP_ZONE)

  private fun habit(id: String) = Item(id = id, kind = HABIT_KIND, title = "Hábito $id")

  private fun routine(id: String = "r1") =
    Item(id = id, kind = ROUTINE_KIND, title = "Rotina $id", data = mapOf(STEPS_KEY to "A\nB\nC\nD"))

  private fun check(itemId: String, step: Int? = null, total: Int? = null, minutesAgo: Long = 0) =
    Event(
      id = "e-$itemId-${step ?: "h"}-$minutesAgo",
      occurredAt = now.minusSeconds(minutesAgo * 60),
      type = EventType.HABIT_CHECK,
      source = EventSource.MANUAL,
      status = EventStatus.CONFIRMED,
      metadata =
        buildMap {
          put("item_id", itemId)
          step?.let { put("step", it.toString()) }
          total?.let { put("steps_total", it.toString()) }
        },
    )

  private fun TestScope.watch(model: TodayHabitsViewModel) {
    backgroundScope.launch { model.uiState.collect {} }
    runCurrent()
  }

  @Test
  fun `sem habito nem rotina o total e zero`() = runTest {
    val model = model()
    watch(model)

    val state = model.uiState.value
    assertEquals(0, state.total)
    assertEquals(0, state.done)
    assertTrue(state.pending.isEmpty())
    assertTrue(state.routines.isEmpty())
  }

  @Test
  fun `conta feitos de hoje, lista so os habitos pendentes e mostra o andamento da rotina`() = runTest {
    items.save(habit("a"))
    items.save(habit("b"))
    items.save(routine())
    events.record(check("a"))
    events.record(check("r1", step = 0, total = 4))
    events.record(check("r1", step = 1, total = 4))
    val model = model()
    watch(model)

    val state = model.uiState.value
    assertEquals(1, state.done)
    assertEquals(3, state.total)
    assertEquals(listOf("b"), state.pending.map { it.id })
    val progress = state.routines.single()
    assertEquals(2, progress.done)
    assertEquals(4, progress.total)
  }

  @Test
  fun `rotina com todos os passos conta como feita`() = runTest {
    items.save(routine())
    (0..3).forEach { events.record(check("r1", step = it, total = 4)) }
    val model = model()
    watch(model)

    assertEquals(1, model.uiState.value.done)
    assertEquals(1, model.uiState.value.total)
  }

  @Test
  fun `check de lembrete e check de ontem nao marcam o habito de hoje`() = runTest {
    items.save(habit("a"))
    events.record(
      Event(
        id = "rem",
        occurredAt = now,
        type = EventType.HABIT_CHECK,
        source = EventSource.REMINDER,
        status = EventStatus.CONFIRMED,
        metadata = mapOf("reminder_id" to "a"),
      ),
    )
    events.record(check("a", minutesAgo = 24 * 60))
    val model = model()
    watch(model)

    assertEquals(0, model.uiState.value.done)
    assertEquals(listOf("a"), model.uiState.value.pending.map { it.id })
  }

  @Test
  fun `marcar um habito pendente o tira da lista, e o toque duplo roda uma vez`() = runTest {
    val a = habit("a")
    items.save(a)
    val model = model()
    watch(model)

    model.mark(a)
    model.mark(a)
    runCurrent()

    assertEquals(1, events.events.value.size)
    assertEquals(1, model.uiState.value.done)
    assertTrue(model.uiState.value.pending.isEmpty())
  }
}
