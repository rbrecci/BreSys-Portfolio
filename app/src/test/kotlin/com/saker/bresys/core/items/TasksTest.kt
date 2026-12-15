package com.saker.bresys.core.items

import com.saker.bresys.core.data.Item
import com.saker.bresys.core.data.ItemRepeat
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TasksTest {
  private val today = LocalDate.parse("2026-10-21")
  private val spec = ItemKinds.first { it.kind == TASK_KIND }

  private fun task(
    id: String = "t1",
    title: String = "Tarefa",
    due: String? = null,
    repeat: ItemRepeat = ItemRepeat.NONE,
    every: Int? = null,
    data: Map<String, String> = emptyMap(),
    createdAt: String? = null,
    projectSlug: String? = null,
  ) =
    Item(
      id = id,
      kind = TASK_KIND,
      title = title,
      data = data,
      dueOn = due?.let(LocalDate::parse),
      repeat = repeat,
      repeatEvery = every,
      projectSlug = projectSlug,
      createdAt = createdAt?.let(Instant::parse),
    )

  private fun weekly(due: String, data: Map<String, String> = emptyMap()) =
    task(due = due, repeat = ItemRepeat.DAYS, every = 7, data = data)

  private fun daily(due: String) = task(due = due, repeat = ItemRepeat.DAYS, every = 1)

  private fun monthly(due: String, data: Map<String, String> = emptyMap()) =
    task(due = due, repeat = ItemRepeat.MONTHLY, data = data)

  @Test
  fun taskKindIsRegisteredButNotListed() {
    assertEquals("Tarefas", spec.label)
    assertFalse(spec.listed)
    assertNull(spec.notifyDaysBefore)
    assertEquals(
      listOf(TITLE_KEY, DUE_KEY, PRIORITY_KEY, REPEAT_KEY, PROJECT_KEY),
      spec.fields.map { it.key },
    )
    assertTrue(spec.fields.first().required)
    assertFalse(RegistrosKinds.any { it.kind == TASK_KIND })
    val priority = spec.fields.first { it.key == PRIORITY_KEY }.type as FieldType.Choice
    assertEquals(listOf("high", "normal", "low"), priority.options)
    assertEquals("Alta", priority.labelOf("high"))
  }

  @Test
  fun inboxIsTheTaskWithoutDate() {
    assertTrue(isInbox(task()))
    assertFalse(isInbox(task(due = "2026-10-21")))
  }

  @Test
  fun postponedCountReadsTheCounterAndFallsBackToZero() {
    assertEquals(0, postponedCount(task()))
    assertEquals(2, postponedCount(task(data = mapOf(POSTPONED_KEY to "2"))))
    assertEquals(0, postponedCount(task(data = mapOf(POSTPONED_KEY to "dois"))))
    assertEquals(0, postponedCount(task(data = mapOf(POSTPONED_KEY to "-4"))))
  }

  @Test
  fun zombieStartsAtThreePostponements() {
    assertFalse(isZombie(task(data = mapOf(POSTPONED_KEY to "2"))))
    assertTrue(isZombie(task(data = mapOf(POSTPONED_KEY to "3"))))
    assertTrue(isZombie(task(data = mapOf(POSTPONED_KEY to "7"))))
    assertEquals(3, ZOMBIE_AT)
  }

  private fun rescheduled(from: String?, to: String?, data: Map<String, String> = emptyMap()): Item {
    val existing = task(due = from, data = data)
    return applyTaskRules(existing, existing.copy(dueOn = to?.let(LocalDate::parse)))
  }

  @Test
  fun laterDateCountsAsOnePostponement() {
    assertEquals("1", rescheduled("2026-10-20", "2026-10-22").data[POSTPONED_KEY])
  }

  @Test
  fun dateChangesThatAreNotPostponementsDoNotCount() {
    assertNull(rescheduled(null, "2026-10-22").data[POSTPONED_KEY])
    assertNull(rescheduled("2026-10-22", "2026-10-20").data[POSTPONED_KEY])
    assertNull(rescheduled("2026-10-22", "2026-10-22").data[POSTPONED_KEY])
    assertNull(rescheduled("2026-10-22", null).data[POSTPONED_KEY])
  }

  @Test
  fun thirdPostponementMakesAZombie() {
    val result = rescheduled("2026-10-20", "2026-10-22", mapOf(POSTPONED_KEY to "2"))
    assertEquals("3", result.data[POSTPONED_KEY])
    assertTrue(isZombie(result))
  }

  @Test
  fun newTaskWithoutExistingDoesNotCountPostponement() {
    val built = task(due = "2026-10-22")
    assertNull(applyTaskRules(null, built).data[POSTPONED_KEY])
  }

  @Test
  fun monthlyTaskStoresTheDayOfMonthAsAnchor() {
    val created = applyTaskRules(null, monthly("2026-01-31"))
    assertEquals("31", created.data[ANCHOR_DAY_KEY])

    val existing = monthly("2026-01-31", mapOf(ANCHOR_DAY_KEY to "31"))
    val moved = applyTaskRules(existing, existing.copy(dueOn = LocalDate.parse("2026-02-15")))
    assertEquals("15", moved.data[ANCHOR_DAY_KEY])
  }

  @Test
  fun monthlyTaskKeepsTheAnchorWhenTheDateDidNotChange() {
    val existing = monthly("2026-02-28", mapOf(ANCHOR_DAY_KEY to "31"))
    assertEquals("31", applyTaskRules(existing, existing).data[ANCHOR_DAY_KEY])
  }

  @Test
  fun monthlyTaskWithoutAnchorKeyGetsOne() {
    val existing = monthly("2026-11-15")
    assertEquals("15", applyTaskRules(existing, existing).data[ANCHOR_DAY_KEY])
  }

  @Test
  fun anchorIsRemovedWhenTheTaskStopsBeingMonthly() {
    val existing = monthly("2026-11-15", mapOf(ANCHOR_DAY_KEY to "15"))
    val result = applyTaskRules(existing, existing.copy(repeat = ItemRepeat.NONE))
    assertFalse(ANCHOR_DAY_KEY in result.data)
  }

  @Test
  fun postponedDueMovesToTomorrowOrOneDayAfterTheDate() {
    assertEquals(LocalDate.parse("2026-10-22"), postponedDue(LocalDate.parse("2026-10-20"), today))
    assertEquals(LocalDate.parse("2026-10-22"), postponedDue(LocalDate.parse("2026-10-21"), today))
    assertEquals(LocalDate.parse("2026-10-22"), postponedDue(null, today))
    assertEquals(LocalDate.parse("2026-10-26"), postponedDue(LocalDate.parse("2026-10-25"), today))
  }

  @Test
  fun nonRepeatingYearlyAndUndatedTasksHaveNoNextOccurrence() {
    assertNull(nextRecurrence(task(due = "2026-10-21"), today))
    assertNull(nextRecurrence(task(due = "2026-10-21", repeat = ItemRepeat.YEARLY), today))
    assertNull(nextRecurrence(task(repeat = ItemRepeat.DAYS, every = 1), today))
    assertNull(nextRecurrence(task(due = "2026-10-21", repeat = ItemRepeat.DAYS), today))
  }

  @Test
  fun weeklyTaskLateByNineDaysJumpsToTheNextWeekSlot() {
    assertEquals(LocalDate.parse("2026-10-26"), nextRecurrence(weekly("2026-10-12"), today))
  }

  @Test
  fun dailyTaskDueTodayGoesToTomorrow() {
    assertEquals(LocalDate.parse("2026-10-22"), nextRecurrence(daily("2026-10-21"), today))
  }

  @Test
  fun dailyTaskLateByNineDaysSkipsTheMissedOnes() {
    assertEquals(LocalDate.parse("2026-10-22"), nextRecurrence(daily("2026-10-12"), today))
  }

  @Test
  fun weeklyTaskDoneBeforeItsDayAddsSevenToTheDueDate() {
    assertEquals(LocalDate.parse("2026-10-31"), nextRecurrence(weekly("2026-10-24"), today))
  }

  @Test
  fun monthlyTaskDueInTheFutureGoesToTheNextMonth() {
    assertEquals(LocalDate.parse("2026-12-15"), nextRecurrence(monthly("2026-11-15"), today))
  }

  @Test
  fun monthlyAnchorOf31FallsOnFebruary28AndComesBackTo31() {
    val january = monthly("2026-01-31", mapOf(ANCHOR_DAY_KEY to "31"))
    val february = nextRecurrence(january, LocalDate.parse("2026-01-31"))
    assertEquals(LocalDate.parse("2026-02-28"), february)
    val next =
      nextRecurrence(january.copy(dueOn = february), LocalDate.parse("2026-02-28"))
    assertEquals(LocalDate.parse("2026-03-31"), next)
  }

  @Test
  fun monthlyTaskWithoutAnchorKeyUsesTheDayOfTheDate() {
    assertEquals(LocalDate.parse("2026-11-15"), nextRecurrence(monthly("2026-10-15"), today))
  }

  @Test
  fun monthlyTaskLateForMonthsSkipsTheMissedOccurrences() {
    assertEquals(LocalDate.parse("2026-11-05"), nextRecurrence(monthly("2026-06-05"), today))
  }

  @Test
  fun completingOneTimeTaskArchivesIt() {
    val completion = completionOf(task(due = "2026-10-20"), today)
    assertEquals(LocalDate.parse("2026-10-20"), completion.occurrence)
    assertTrue(completion.archive)
    assertNull(completion.next)
  }

  @Test
  fun completingUndatedTaskArchivesItWithoutOccurrence() {
    val completion = completionOf(task(), today)
    assertNull(completion.occurrence)
    assertTrue(completion.archive)
  }

  @Test
  fun completingRepeatingTaskWithoutDateArchivesIt() {
    val completion = completionOf(task(repeat = ItemRepeat.DAYS, every = 1), today)
    assertTrue(completion.archive)
    assertNull(completion.next)
  }

  @Test
  fun completingRepeatingTaskAdvancesTheDateAndZeroesThePostponements() {
    val item = weekly("2026-10-12", mapOf(POSTPONED_KEY to "2", "extra" to "x"))
    val completion = completionOf(item, today)
    val next = completion.next!!
    assertFalse(completion.archive)
    assertEquals(LocalDate.parse("2026-10-12"), completion.occurrence)
    assertEquals(LocalDate.parse("2026-10-26"), next.dueOn)
    assertFalse(POSTPONED_KEY in next.data)
    assertEquals("x", next.data["extra"])
  }

  @Test
  fun taskDoneEventCarriesItemOccurrenceAndProject() {
    val item = task(id = "t9", title = "Pagar luz", due = "2026-10-20", projectSlug = "bresys")
    val now = Instant.parse("2026-10-21T15:00:00Z")
    val event = taskDoneEvent(item, item.dueOn, now, "e1")
    assertEquals("e1", event.id)
    assertEquals(EventType.TASK_DONE, event.type)
    assertEquals(EventSource.MANUAL, event.source)
    assertEquals(EventStatus.CONFIRMED, event.status)
    assertEquals(now, event.occurredAt)
    assertEquals("Pagar luz", event.title)
    assertEquals("task_done:t9:2026-10-20", event.dedupeKey)
    assertEquals(mapOf("item_id" to "t9", "occurrence" to "2026-10-20", "project_slug" to "bresys"), event.metadata)
  }

  @Test
  fun taskDoneEventWithoutOccurrenceUsesOnceAndOmitsOptionalMetadata() {
    val item = task(id = "t9")
    val event = taskDoneEvent(item, null, Instant.parse("2026-10-21T15:00:00Z"), "e1")
    assertEquals("task_done:t9:once", event.dedupeKey)
    assertEquals(mapOf("item_id" to "t9"), event.metadata)
  }

  @Test
  fun boardSplitsByDateAndKeepsZombiesApart() {
    val late = task(id = "late", due = "2026-10-20")
    val now = task(id = "now", due = "2026-10-21")
    val soon = task(id = "soon", due = "2026-10-22")
    val inbox = task(id = "inbox")
    val zombie = task(id = "zombie", due = "2026-10-20", data = mapOf(POSTPONED_KEY to "3"))
    val zombieInbox = task(id = "zombie2", data = mapOf(POSTPONED_KEY to "4"))
    val board = buildBoard(listOf(late, now, soon, inbox, zombie, zombieInbox), today)
    assertEquals(listOf("late"), board.overdue.map { it.id })
    assertEquals(listOf("now"), board.today.map { it.id })
    assertEquals(listOf("soon"), board.upcoming.map { it.id })
    assertEquals(listOf("inbox"), board.inbox.map { it.id })
    assertEquals(setOf("zombie", "zombie2"), board.zombies.map { it.id }.toSet())
  }

  @Test
  fun overdueAndTodayAreOrderedByPriorityThenDateThenTitle() {
    val items =
      listOf(
        task(id = "low", title = "A", due = "2026-10-21", data = mapOf(PRIORITY_KEY to "low")),
        task(id = "normal-b", title = "b", due = "2026-10-21"),
        task(id = "normal-a", title = "A", due = "2026-10-21"),
        task(id = "unknown", title = "Z", due = "2026-10-21", data = mapOf(PRIORITY_KEY to "urgente")),
        task(id = "high", title = "Z", due = "2026-10-21", data = mapOf(PRIORITY_KEY to "high")),
      )
    val board = buildBoard(items, today)
    assertEquals(listOf("high", "normal-a", "normal-b", "unknown", "low"), board.today.map { it.id })
  }

  @Test
  fun priorityBeatsDateInsideOverdue() {
    val items =
      listOf(
        task(id = "old-normal", due = "2026-10-01"),
        task(id = "recent-high", due = "2026-10-20", data = mapOf(PRIORITY_KEY to "high")),
        task(id = "older-normal", due = "2026-09-01"),
      )
    assertEquals(listOf("recent-high", "older-normal", "old-normal"), buildBoard(items, today).overdue.map { it.id })
  }

  @Test
  fun upcomingIsOrderedByDate() {
    val items = listOf(task(id = "c", due = "2026-11-02"), task(id = "a", due = "2026-10-22"), task(id = "b", due = "2026-10-30"))
    assertEquals(listOf("a", "b", "c"), buildBoard(items, today).upcoming.map { it.id })
  }

  @Test
  fun inboxShowsTheNewestFirstAndUnknownCreationLast() {
    val items =
      listOf(
        task(id = "unknown", title = "A"),
        task(id = "old", createdAt = "2026-10-01T10:00:00Z"),
        task(id = "new", createdAt = "2026-10-20T10:00:00Z"),
        task(id = "tie-b", title = "b", createdAt = "2026-10-10T10:00:00Z"),
        task(id = "tie-a", title = "A", createdAt = "2026-10-10T10:00:00Z"),
      )
    assertEquals(listOf("new", "tie-a", "tie-b", "old", "unknown"), buildBoard(items, today).inbox.map { it.id })
  }

  @Test
  fun editingTheDateThroughTheFormCountsPostponementAndKeepsInternalKeys() {
    val existing = task(due = "2026-10-20", data = mapOf(POSTPONED_KEY to "2", PRIORITY_KEY to "high"))
    val values = mapOf(TITLE_KEY to "Tarefa", DUE_KEY to "2026-10-22", PRIORITY_KEY to "high")
    val built = buildItem(spec, values, existing)
    assertEquals("3", built.data[POSTPONED_KEY])
    assertEquals("high", built.data[PRIORITY_KEY])
    assertTrue(isZombie(built))
  }

  @Test
  fun savingAMonthlyTaskThroughTheFormStoresTheAnchor() {
    val values = mapOf(TITLE_KEY to "Aluguel", DUE_KEY to "2026-10-31", REPEAT_KEY to "monthly")
    val built = buildItem(spec, values, null)
    assertEquals(ItemRepeat.MONTHLY, built.repeat)
    assertEquals("31", built.data[ANCHOR_DAY_KEY])
  }
}
