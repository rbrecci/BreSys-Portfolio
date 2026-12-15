package com.saker.bresys.core.items

import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.data.Item
import com.saker.bresys.core.data.ItemRepeat
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import com.saker.bresys.feature.FakeEventRepository
import com.saker.bresys.feature.FakeItemRepository
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskActionsTest {
  // 12:00 em Sao Paulo, quarta 2026-10-21.
  private val now = Instant.parse("2026-10-21T15:00:00Z")
  private val clock = Clock.fixed(now, APP_ZONE)
  private val events = FakeEventRepository()
  private val items = FakeItemRepository(now = now)
  private val actions = TaskActions(events, items, clock, APP_ZONE)

  private fun task(
    id: String = "t1",
    due: String? = null,
    repeat: ItemRepeat = ItemRepeat.NONE,
    every: Int? = null,
    data: Map<String, String> = emptyMap(),
  ) =
    Item(
      id = id,
      kind = TASK_KIND,
      title = "Tarefa $id",
      data = data,
      dueOn = due?.let(LocalDate::parse),
      repeat = repeat,
      repeatEvery = every,
    )

  private suspend fun stored(item: Item): Item {
    items.save(item)
    return item
  }

  private fun doneEvents() = events.events.value.filter { it.type == EventType.TASK_DONE }

  @Test
  fun quickAddIgnoresBlankTitles() = runTest {
    assertNull(actions.quickAdd(""))
    assertNull(actions.quickAdd("   "))
    assertTrue(items.items.value.isEmpty())
  }

  @Test
  fun quickAddSavesATrimmedUndatedTask() = runTest {
    val id = actions.quickAdd("  Comprar pão ")!!
    val saved = items.byId(id)!!
    assertEquals(TASK_KIND, saved.kind)
    assertEquals("Comprar pão", saved.title)
    assertNull(saved.dueOn)
    assertEquals(ItemRepeat.NONE, saved.repeat)
    assertTrue(isInbox(saved))
  }

  @Test
  fun completingAOneTimeTaskRecordsTheEventAndArchivesIt() = runTest {
    val item = stored(task())
    val receipt = actions.complete(item)

    val event = doneEvents().single()
    assertEquals(receipt.eventId, event.id)
    assertEquals(EventStatus.CONFIRMED, event.status)
    assertEquals("task_done:t1:once", event.dedupeKey)
    assertEquals(now, event.occurredAt)
    assertNotNull(items.byId("t1")!!.archivedAt)
    assertEquals(item, receipt.original)
  }

  @Test
  fun doubleTapRecordsOneEvent() = runTest {
    val item = stored(task(due = "2026-10-20"))
    val first = actions.complete(item)
    val second = actions.complete(item)

    assertEquals(first.eventId, second.eventId)
    assertEquals(1, doneEvents().size)
    assertNotNull(items.byId("t1")!!.archivedAt)
  }

  @Test
  fun doubleTapOnRepeatingTaskLandsOnTheSameState() = runTest {
    val item = stored(task(due = "2026-10-20", repeat = ItemRepeat.DAYS, every = 7))
    actions.complete(item)
    val afterFirst = items.byId("t1")
    actions.complete(item)

    assertEquals(afterFirst, items.byId("t1"))
    assertEquals(LocalDate.parse("2026-10-27"), afterFirst!!.dueOn)
    assertEquals(1, doneEvents().size)
  }

  @Test
  fun repeatingTaskStaysActiveWithTheNextDate() = runTest {
    val item = stored(task(due = "2026-10-21", repeat = ItemRepeat.DAYS, every = 1, data = mapOf(POSTPONED_KEY to "2")))
    actions.complete(item)

    val next = items.byId("t1")!!
    assertNull(next.archivedAt)
    assertEquals(LocalDate.parse("2026-10-22"), next.dueOn)
    assertFalse(POSTPONED_KEY in next.data)
    assertEquals("task_done:t1:2026-10-21", doneEvents().single().dedupeKey)
  }

  @Test
  fun dailyTaskLateByNineDaysGeneratesASingleCompletion() = runTest {
    val item = stored(task(due = "2026-10-12", repeat = ItemRepeat.DAYS, every = 1))
    actions.complete(item)

    assertEquals(1, doneEvents().size)
    assertEquals(LocalDate.parse("2026-10-22"), items.byId("t1")!!.dueOn)
  }

  @Test
  fun repeatingTaskWithoutDateBecomesOneTimeOnCompletion() = runTest {
    val item = stored(task(repeat = ItemRepeat.DAYS, every = 1))
    actions.complete(item)

    assertNotNull(items.byId("t1")!!.archivedAt)
    assertEquals("task_done:t1:once", doneEvents().single().dedupeKey)
  }

  @Test
  fun undoDismissesTheEventAndRestoresTheTask() = runTest {
    val item = stored(task(due = "2026-10-20"))
    val receipt = actions.complete(item)
    actions.undo(receipt)

    assertEquals(EventStatus.DISMISSED, events.byId(receipt.eventId)!!.status)
    assertEquals(item, items.byId("t1"))
    assertNull(items.byId("t1")!!.archivedAt)
  }

  @Test
  fun undoOfARepeatingTaskBringsBackTheOldDateAndCounter() = runTest {
    val item = stored(task(due = "2026-10-20", repeat = ItemRepeat.DAYS, every = 7, data = mapOf(POSTPONED_KEY to "2")))
    val receipt = actions.complete(item)
    actions.undo(receipt)

    assertEquals(item, items.byId("t1"))
  }

  @Test
  fun completingAgainAfterUndoConfirmsTheSameEvent() = runTest {
    val item = stored(task())
    val first = actions.complete(item)
    actions.undo(first)
    val second = actions.complete(item)

    assertEquals(first.eventId, second.eventId)
    assertEquals(1, doneEvents().size)
    assertEquals(EventStatus.CONFIRMED, events.byId(first.eventId)!!.status)
    assertNotNull(items.byId("t1")!!.archivedAt)
  }

  @Test
  fun tappingAgainAfterACrashBetweenEventAndItemConverges() = runTest {
    val item = stored(task())
    // O evento chegou a ser gravado e o app caiu antes de arquivar.
    events.record(taskDoneEvent(item, null, now, "orphan"))
    assertNull(items.byId("t1")!!.archivedAt)

    val receipt = actions.complete(item)

    assertEquals("orphan", receipt.eventId)
    assertEquals(1, doneEvents().size)
    assertNotNull(items.byId("t1")!!.archivedAt)
  }

  @Test
  fun postponingAnUndatedTaskDoesNothing() = runTest {
    val item = stored(task())
    actions.postpone(item)

    assertEquals(item, items.byId("t1"))
  }

  @Test
  fun postponingMovesTheDateAndCountsUntilTheTaskIsAZombie() = runTest {
    var item = stored(task(due = "2026-10-25"))
    repeat(3) {
      actions.postpone(item)
      item = items.byId("t1")!!
    }

    assertEquals(LocalDate.parse("2026-10-28"), item.dueOn)
    assertEquals("3", item.data[POSTPONED_KEY])
    assertTrue(isZombie(item))
  }

  @Test
  fun postponingAnOverdueTaskGoesToTomorrow() = runTest {
    val item = stored(task(due = "2026-10-10"))
    actions.postpone(item)

    assertEquals(LocalDate.parse("2026-10-22"), items.byId("t1")!!.dueOn)
    assertEquals("1", items.byId("t1")!!.data[POSTPONED_KEY])
  }

  @Test
  fun postponingARepeatingTaskTouchesOnlyTheDate() = runTest {
    val item = stored(task(due = "2026-10-21", repeat = ItemRepeat.DAYS, every = 7))
    actions.postpone(item)

    val moved = items.byId("t1")!!
    assertEquals(LocalDate.parse("2026-10-22"), moved.dueOn)
    assertEquals(ItemRepeat.DAYS, moved.repeat)
    assertEquals(7, moved.repeatEvery)
    assertEquals("1", moved.data[POSTPONED_KEY])
  }

  @Test
  fun postponingAMonthlyTaskKeepsTheAnchorDay() = runTest {
    val february = Instant.parse("2027-02-28T15:00:00Z")
    val onFebruary = TaskActions(events, items, Clock.fixed(february, APP_ZONE), APP_ZONE)
    val item = stored(task(due = "2027-02-28", repeat = ItemRepeat.MONTHLY, data = mapOf(ANCHOR_DAY_KEY to "31")))
    onFebruary.postpone(item)

    val moved = items.byId("t1")!!
    assertEquals(LocalDate.parse("2027-03-01"), moved.dueOn)
    assertEquals("31", moved.data[ANCHOR_DAY_KEY])
    assertEquals("1", moved.data[POSTPONED_KEY])
  }

  @Test
  fun completingAfterPostponingZeroesTheCounterOnARepeatingTask() = runTest {
    val item = stored(task(due = "2026-10-21", repeat = ItemRepeat.DAYS, every = 7))
    actions.postpone(item)
    actions.complete(items.byId("t1")!!)

    assertFalse(POSTPONED_KEY in items.byId("t1")!!.data)
  }

  private fun spokenTask(
    id: String = "e1",
    title: String? = "Ligar para o dentista",
    rawText: String? = "preciso ligar para o dentista",
    occurredAt: Instant = now,
    createdAt: Instant = now,
    metadata: Map<String, String> = emptyMap(),
    type: EventType = EventType.TASK,
  ) =
    Event(
      id = id,
      occurredAt = occurredAt,
      type = type,
      source = EventSource.VOICE,
      title = title,
      rawText = rawText,
      status = EventStatus.CONFIRMED,
      metadata = metadata,
      createdAt = createdAt,
    )

  private fun idOf(eventId: String) = UUID.nameUUIDFromBytes("task-from-event:$eventId".toByteArray()).toString()

  @Test
  fun confirmedTaskEventCreatesAnItemWithTheSpokenDueDate() = runTest {
    actions.createFromConfirmedEvent(spokenTask(metadata = mapOf("due_on" to "2026-10-22")))

    val created = items.items.value.single()
    assertEquals(idOf("e1"), created.id)
    assertEquals(TASK_KIND, created.kind)
    assertEquals("Ligar para o dentista", created.title)
    assertEquals(LocalDate.parse("2026-10-22"), created.dueOn)
    assertEquals(ItemRepeat.NONE, created.repeat)
    assertNull(created.repeatEvery)
  }

  @Test
  fun confirmedTaskEventWithoutDueDateLandsInTheInbox() = runTest {
    actions.createFromConfirmedEvent(spokenTask())

    val created = items.items.value.single()
    assertNull(created.dueOn)
    assertTrue(isInbox(created))
  }

  @Test
  fun confirmingTheSameEventTwiceCreatesOneItem() = runTest {
    val event = spokenTask(metadata = mapOf("due_on" to "2026-10-22"))
    actions.createFromConfirmedEvent(event)
    actions.createFromConfirmedEvent(event)

    assertEquals(1, items.items.value.size)
  }

  @Test
  fun eventsOfOtherTypesNeverCreateAnItem() = runTest {
    EventType.entries.filter { it != EventType.TASK }.forEach {
      actions.createFromConfirmedEvent(spokenTask(id = "e-${it.name}", type = it))
    }

    assertTrue(items.items.value.isEmpty())
  }

  @Test
  fun taskEventWithoutTitleUsesTheRawTextAndThenTheGenericName() = runTest {
    actions.createFromConfirmedEvent(spokenTask(id = "raw", title = null, rawText = "preciso ligar"))
    actions.createFromConfirmedEvent(spokenTask(id = "none", title = null, rawText = null))
    actions.createFromConfirmedEvent(spokenTask(id = "blank", title = " ", rawText = null))

    assertEquals("preciso ligar", items.byId(idOf("raw"))!!.title)
    assertEquals("Tarefa", items.byId(idOf("none"))!!.title)
    assertEquals("Tarefa", items.byId(idOf("blank"))!!.title)
  }

  @Test
  fun legacyTaskEventWithAFutureOccurredAtIsDueOnItsLocalDay() = runTest {
    // 02:00Z de 23/10 ainda sao 23:00 de 22/10 em Sao Paulo: vale o dia local.
    val future = Instant.parse("2026-10-23T02:00:00Z")
    assertEquals(LocalDate.parse("2026-10-22"), dueOnOf(spokenTask(occurredAt = future)))
  }

  @Test
  fun legacyTaskEventNotAfterItsCreationHasNoDueDate() = runTest {
    assertNull(dueOnOf(spokenTask(occurredAt = now, createdAt = now)))
    assertNull(dueOnOf(spokenTask(occurredAt = now.minusSeconds(3_600), createdAt = now)))
  }

  @Test
  fun dueOnMetadataWinsOverOccurredAt() = runTest {
    val event = spokenTask(occurredAt = now.plusSeconds(86_400 * 5), metadata = mapOf("due_on" to "2026-10-22"))
    assertEquals(LocalDate.parse("2026-10-22"), dueOnOf(event))
  }

  @Test
  fun unreadableDueOnMetadataFallsBackToNoDate() = runTest {
    assertNull(dueOnOf(spokenTask(metadata = mapOf("due_on" to "amanha"))))
  }
}
