package com.saker.bresys.core.habits

import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.data.EventRepository
import com.saker.bresys.core.data.Item
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import com.saker.bresys.feature.FakeEventRepository
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HabitActionsTest {
  // 12:00 em Sao Paulo, quarta 2026-10-21.
  private val now = Instant.parse("2026-10-21T15:00:00Z")
  private val clock = Clock.fixed(now, APP_ZONE)
  private val today = LocalDate.parse("2026-10-21")
  private val events = FakeEventRepository()
  private val actions = HabitActions(events, clock, APP_ZONE)

  private val habit = Item(id = "h1", kind = HABIT_KIND, title = "Correr")
  private val routine =
    Item(
      id = "r1",
      kind = ROUTINE_KIND,
      title = "Manhã",
      data = mapOf(STEPS_KEY to "Acordar\nBeber água\nAlongar"),
    )

  private fun checks() = events.events.value.filter { it.type == EventType.HABIT_CHECK }

  @Test
  fun `marcar o dia grava um check confirmado do item`() = runTest {
    assertTrue(actions.toggleDay(habit, today))

    val event = checks().single()
    assertEquals(EventStatus.CONFIRMED, event.status)
    assertEquals(EventSource.MANUAL, event.source)
    assertEquals("Correr", event.title)
    assertEquals(mapOf("item_id" to "h1"), event.metadata)
    assertEquals("habit:h1:2026-10-21", event.dedupeKey)
    assertEquals(now, event.occurredAt)
  }

  @Test
  fun `dia passado grava ao meio-dia de APP_ZONE`() = runTest {
    val past = LocalDate.parse("2026-10-18")
    assertTrue(actions.toggleDay(habit, past))

    val event = checks().single()
    assertEquals(Instant.parse("2026-10-18T15:00:00Z"), event.occurredAt)
    assertEquals("habit:h1:2026-10-18", event.dedupeKey)
  }

  @Test
  fun `desmarcar e marcar de novo reaproveita o mesmo evento`() = runTest {
    assertTrue(actions.toggleDay(habit, today))
    val id = checks().single().id

    assertFalse(actions.toggleDay(habit, today))
    assertEquals(EventStatus.DISMISSED, checks().single().status)

    assertTrue(actions.toggleDay(habit, today))
    val event = checks().single()
    assertEquals(id, event.id)
    assertEquals(EventStatus.CONFIRMED, event.status)
  }

  @Test
  fun `dia futuro e ignorado`() = runTest {
    assertFalse(actions.toggleDay(habit, today.plusDays(1)))
    assertTrue(events.events.value.isEmpty())
  }

  @Test
  fun `check de lembrete no mesmo dia nao e tocado`() = runTest {
    val reminder =
      Event(
        id = "rem",
        occurredAt = now,
        type = EventType.HABIT_CHECK,
        source = EventSource.REMINDER,
        status = EventStatus.CONFIRMED,
        metadata = mapOf("reminder_id" to "r9"),
      )
    events.record(reminder)

    assertTrue(actions.toggleDay(habit, today))
    assertFalse(actions.toggleDay(habit, today))

    assertEquals(reminder, events.byId("rem"))
    assertEquals(2, checks().size)
  }

  @Test
  fun `dias diferentes do mesmo habito sao eventos diferentes`() = runTest {
    actions.toggleDay(habit, today)
    actions.toggleDay(habit, today.minusDays(1))

    assertEquals(
      setOf("habit:h1:2026-10-21", "habit:h1:2026-10-20"),
      checks().mapNotNull { it.dedupeKey }.toSet(),
    )
  }

  @Test
  fun `marcar passo grava titulo, passo e total de passos`() = runTest {
    assertTrue(actions.toggleStep(routine, today, 1))

    val event = checks().single()
    assertEquals(EventStatus.CONFIRMED, event.status)
    assertEquals("Manhã: Beber água", event.title)
    assertEquals(mapOf("item_id" to "r1", "step" to "1", "steps_total" to "3"), event.metadata)
    assertEquals("routine:r1:2026-10-21:1", event.dedupeKey)
    assertEquals(now, event.occurredAt)
  }

  @Test
  fun `desmarcar e marcar de novo o passo reaproveita o evento`() = runTest {
    actions.toggleStep(routine, today, 0)
    val id = checks().single().id

    assertFalse(actions.toggleStep(routine, today, 0))
    assertEquals(EventStatus.DISMISSED, checks().single().status)
    assertTrue(actions.toggleStep(routine, today, 0))

    val event = checks().single()
    assertEquals(id, event.id)
    assertEquals(EventStatus.CONFIRMED, event.status)
  }

  @Test
  fun `passo fora do intervalo e dia futuro sao ignorados`() = runTest {
    assertFalse(actions.toggleStep(routine, today, -1))
    assertFalse(actions.toggleStep(routine, today, 3))
    assertFalse(actions.toggleStep(routine, today.plusDays(1), 0))
    assertTrue(events.events.value.isEmpty())
  }

  @Test
  fun `rotina completa conta o dia no calculo de rotina`() = runTest {
    (0..2).forEach { actions.toggleStep(routine, today, it) }

    assertEquals(setOf(today), routineDoneDaysOf(events.events.value, "r1", APP_ZONE))
  }

  @Test
  fun `stepsOf divide o texto guardado e descarta linhas vazias`() {
    assertEquals(listOf("Acordar", "Beber água", "Alongar"), stepsOf(routine))
    assertEquals(emptyList<String>(), stepsOf(habit))
  }

  @Test
  fun `dois toques seguidos serializam e o par desmarca`() = runTest {
    val slow = SlowRecordEvents(events)
    val serialized = HabitActions(slow, clock, APP_ZONE)

    val results = listOf(async { serialized.toggleDay(habit, today) }, async { serialized.toggleDay(habit, today) }).awaitAll()

    assertEquals(listOf(true, false), results)
    assertEquals(EventStatus.DISMISSED, checks().single().status)
  }

  /** Cede no `record` para os dois toques se entrelacarem se nao houver exclusao mutua. */
  private class SlowRecordEvents(private val inner: FakeEventRepository) : EventRepository by inner {
    override suspend fun record(event: Event): String {
      yield()
      return inner.record(event)
    }
  }
}
