package com.saker.bresys.core.items

import com.saker.bresys.core.data.Item
import com.saker.bresys.core.data.ItemRepeat
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgendaPlannerTest {
  private fun date(text: String) = LocalDate.parse(text)

  private fun item(
    id: String,
    dueOn: String?,
    repeat: ItemRepeat = ItemRepeat.NONE,
    repeatEvery: Int? = null,
    notifyDaysBefore: Int? = null,
    archived: Boolean = false,
  ) =
    Item(
      id = id,
      kind = "document",
      title = "Item $id",
      dueOn = dueOn?.let(::date),
      repeat = repeat,
      repeatEvery = repeatEvery,
      notifyDaysBefore = notifyDaysBefore,
      archivedAt = if (archived) Instant.parse("2026-01-01T00:00:00Z") else null,
    )

  private fun summary(notices: List<AgendaNotice>) =
    notices.map { Triple(it.item.id, it.occurrence.toString(), it.daysUntil) }

  private fun noticesOf(item: Item, today: String) = summary(AgendaPlanner.notices(listOf(item), date(today)))

  private fun healthRecord(id: String, type: String, dueOn: String?, performedOn: String? = null): Item {
    val spec = ItemKinds.first { it.kind == "health_record" }
    val raw = buildMap {
      put(TITLE_KEY, "Registro $id")
      put("record_type", type)
      dueOn?.let { put(DUE_KEY, it) }
      performedOn?.let { put("performed_on", it) }
    }
    val result = validateForm(spec, raw)
    assertTrue(result.errors.toString(), result.isValid)
    return buildItem(spec, result.values, existing = null).copy(id = id)
  }

  @Test
  fun healthRecordWithoutNextDateNeverEntersAgendaEvenWithPerformedDate() {
    val today = date("2026-10-20")
    val records =
      listOf(
        healthRecord("undated", "appointment", null),
        healthRecord("performed", "exam", null, performedOn = "2026-10-20"),
        healthRecord("performed-lead", "vaccine", null, performedOn = "2026-10-27"),
      )
    assertTrue(AgendaPlanner.notices(records, today).isEmpty())
    assertTrue(AgendaPlanner.upcoming(records, today).isEmpty())
  }

  @Test
  fun everyHealthRecordTypeNotifiesSevenDaysBeforeAndOnNextDateOnly() {
    listOf("appointment", "exam", "vaccine").forEach { type ->
      val record = healthRecord(type, type, "2026-10-27", performedOn = "2026-10-19")
      assertEquals(listOf(Triple(type, "2026-10-27", 7)), noticesOf(record, "2026-10-20"))
      assertEquals(listOf(Triple(type, "2026-10-27", 0)), noticesOf(record, "2026-10-27"))
      assertTrue(noticesOf(record, "2026-10-19").isEmpty())
      assertTrue(noticesOf(record, "2026-10-21").isEmpty())
      assertEquals(
        listOf("$type:2026-10-27:0"),
        AgendaPlanner.dedupe(
          AgendaPlanner.notices(listOf(record), date("2026-10-27")),
          setOf("$type:2026-10-27:7"),
          date("2026-10-27"),
        ).fresh.map { it.key },
      )
    }
  }

  @Test
  fun healthRecordNoticeIsRetriedUntilRecordedAndTwoDeliveredSweepsDoNotDuplicate() {
    val today = date("2026-10-20")
    val record = healthRecord("health", "appointment", "2026-10-27")
    val candidates = AgendaPlanner.notices(listOf(record), today)
    val first = AgendaPlanner.dedupe(candidates, emptySet(), today)
    assertEquals(listOf("health:2026-10-27:7"), first.fresh.map { it.key })
    assertEquals(first.fresh, AgendaPlanner.dedupe(candidates, first.kept, today).fresh)
    val delivered = first.kept + first.fresh.map { it.key }
    assertTrue(AgendaPlanner.dedupe(candidates, delivered, today).fresh.isEmpty())
  }

  @Test
  fun healthRecordOverdueNoticeStopsAfterSixtyDaysAndUsesOneLateStage() {
    val record = healthRecord("health", "vaccine", "2026-10-20")
    val today = record.dueOn!!.plusDays(60)
    val notices = AgendaPlanner.notices(listOf(record), today)
    assertEquals(listOf(Triple("health", "2026-10-20", -60)), summary(notices))
    assertEquals(listOf("health:2026-10-20:late"), notices.map { it.key })
    assertTrue(AgendaPlanner.notices(listOf(record), today.plusDays(1)).isEmpty())
    assertTrue(AgendaPlanner.upcoming(listOf(record), today).isEmpty())
    assertTrue(AgendaPlanner.dedupe(notices, setOf("health:2026-10-20:late"), today).fresh.isEmpty())
    assertTrue(AgendaPlanner.dedupe(notices, setOf("health:2026-10-20:0"), today).fresh.isEmpty())
  }

  @Test
  fun healthRecordUpcomingUsesNextDateWithinSevenDaysAndIgnoresArchived() {
    val today = date("2026-10-20")
    val archived = healthRecord("archived", "exam", "2026-10-20").copy(archivedAt = Instant.parse("2026-10-19T12:00:00Z"))
    val records =
      listOf(
        healthRecord("seven", "vaccine", "2026-10-27", performedOn = "2026-01-01"),
        healthRecord("eight", "exam", "2026-10-28", performedOn = "2026-10-20"),
        healthRecord("today", "appointment", "2026-10-20"),
        healthRecord("overdue", "exam", "2026-10-19"),
        archived,
      )
    assertEquals(
      listOf(Triple("today", "2026-10-20", 0), Triple("seven", "2026-10-27", 7)),
      summary(AgendaPlanner.upcoming(records, today)),
    )
    assertTrue(AgendaPlanner.notices(listOf(archived), today).isEmpty())
    val reopened = archived.copy(archivedAt = null)
    assertEquals(date("2026-10-20"), AgendaPlanner.nextOccurrence(reopened, today.plusDays(1)))
    assertEquals(listOf(Triple("archived", "2026-10-20", -1)), summary(AgendaPlanner.notices(listOf(reopened), today.plusDays(1))))
  }

  @Test
  fun yearlyNoticesOnTheLeadDayAndOnTheDay() {
    val birthday = item("b", "2000-03-10", ItemRepeat.YEARLY, notifyDaysBefore = 7)

    assertEquals(listOf(Triple("b", "2026-03-10", 7)), noticesOf(birthday, "2026-03-03"))
    assertEquals(listOf(Triple("b", "2026-03-10", 0)), noticesOf(birthday, "2026-03-10"))
    assertTrue(noticesOf(birthday, "2026-03-04").isEmpty())
    assertTrue(noticesOf(birthday, "2026-03-11").isEmpty())
  }

  @Test
  fun yearlyLeapDayFallsOnFebruary28InCommonYears() {
    val leapling = item("l", "2000-02-29", ItemRepeat.YEARLY, notifyDaysBefore = 7)

    assertEquals(listOf(Triple("l", "2027-02-28", 7)), noticesOf(leapling, "2027-02-21"))
    assertEquals(listOf(Triple("l", "2028-02-29", 0)), noticesOf(leapling, "2028-02-29"))
  }

  @Test
  fun yearlyAfterTheDateRollsToNextYear() {
    val birthday = item("b", "2000-03-10", ItemRepeat.YEARLY, notifyDaysBefore = 7)

    assertEquals(listOf(Triple("b", "2027-03-10", 7)), noticesOf(birthday, "2027-03-03"))
  }

  @Test
  fun monthlyOnDay31FallsOnTheLastDayOfShortMonths() {
    val bill = item("m", "2026-01-31", ItemRepeat.MONTHLY)

    assertEquals(listOf(Triple("m", "2026-02-28", 0)), noticesOf(bill, "2026-02-28"))
    assertEquals(listOf(Triple("m", "2026-03-31", 0)), noticesOf(bill, "2026-03-31"))
    assertEquals(listOf(Triple("m", "2026-04-30", 0)), noticesOf(bill, "2026-04-30"))
    assertEquals(listOf(Triple("m", "2028-02-29", 0)), noticesOf(bill, "2028-02-29"))
    assertTrue(noticesOf(bill, "2026-02-27").isEmpty())
  }

  @Test
  fun monthlyBeforeTheFirstDueDateUsesTheDueDate() {
    val bill = item("m", "2026-05-15", ItemRepeat.MONTHLY, notifyDaysBefore = 3)

    assertEquals(listOf(Triple("m", "2026-05-15", 3)), noticesOf(bill, "2026-05-12"))
  }

  @Test
  fun everyNDaysCountsFromTheDueDate() {
    val dose = item("d", "2026-10-01", ItemRepeat.DAYS, repeatEvery = 10, notifyDaysBefore = 2)

    assertEquals(listOf(Triple("d", "2026-10-21", 2)), noticesOf(dose, "2026-10-19"))
    assertEquals(listOf(Triple("d", "2026-10-21", 0)), noticesOf(dose, "2026-10-21"))
    assertEquals(listOf(Triple("d", "2026-10-01", 0)), noticesOf(dose, "2026-10-01"))
    assertEquals(listOf(Triple("d", "2026-10-01", 2)), noticesOf(dose, "2026-09-29"))
    assertTrue(noticesOf(dose, "2026-10-15").isEmpty())
  }

  @Test
  fun nullLeadDaysNoticesOnlyOnTheDay() {
    val doc = item("x", "2026-12-01", notifyDaysBefore = null)

    assertTrue(noticesOf(doc, "2026-11-24").isEmpty())
    assertTrue(noticesOf(doc, "2026-11-30").isEmpty())
    assertEquals(listOf(Triple("x", "2026-12-01", 0)), noticesOf(doc, "2026-12-01"))
  }

  @Test
  fun archivedAndUndatedItemsAreIgnored() {
    val archived = item("a", "2026-12-01", archived = true)
    val undated = item("u", null)

    assertTrue(AgendaPlanner.notices(listOf(archived, undated), date("2026-12-01")).isEmpty())
  }

  @Test
  fun overdueNeverNoticedFiresOnceAndDoesNotRepeat() {
    val doc = item("o", "2026-10-10", notifyDaysBefore = 30)
    val today = date("2026-10-15")

    val firstSweep = AgendaPlanner.notices(listOf(doc), today)
    assertEquals(listOf(Triple("o", "2026-10-10", -5)), summary(firstSweep))

    val first = AgendaPlanner.dedupe(firstSweep, emptySet(), today)
    assertEquals(1, first.fresh.size)
    val notified = first.kept + first.fresh.map { it.key }

    val nextDay = date("2026-10-16")
    assertTrue(AgendaPlanner.dedupe(AgendaPlanner.notices(listOf(doc), nextDay), notified, nextDay).fresh.isEmpty())
    val weekLater = date("2026-10-22")
    assertTrue(AgendaPlanner.dedupe(AgendaPlanner.notices(listOf(doc), weekLater), notified, weekLater).fresh.isEmpty())
  }

  @Test
  fun overdueIsSkippedWhenTheDayZeroNoticeAlreadyWent() {
    val doc = item("o", "2026-10-10")
    val today = date("2026-10-11")

    val selection = AgendaPlanner.dedupe(AgendaPlanner.notices(listOf(doc), today), setOf("o:2026-10-10:0"), today)

    assertTrue(selection.fresh.isEmpty())
  }

  @Test
  fun overdueStillFiresWhenOnlyTheLeadNoticeWent() {
    val doc = item("o", "2026-10-10", notifyDaysBefore = 7)
    val today = date("2026-10-12")

    val selection = AgendaPlanner.dedupe(AgendaPlanner.notices(listOf(doc), today), setOf("o:2026-10-10:7"), today)

    assertEquals(listOf(Triple("o", "2026-10-10", -2)), summary(selection.fresh))
  }

  @Test
  fun overdueOlderThanTheRetentionWindowIsNotNoticed() {
    val doc = item("o", "2026-01-01")

    assertTrue(noticesOf(doc, "2026-03-03").isEmpty())
    assertEquals(1, noticesOf(doc, "2026-03-02").size)
  }

  @Test
  fun twoSweepsOnTheSameDayDoNotDuplicate() {
    val doc = item("x", "2026-12-01", notifyDaysBefore = 7)
    val today = date("2026-11-24")

    val first = AgendaPlanner.dedupe(AgendaPlanner.notices(listOf(doc), today), emptySet(), today)
    assertEquals(1, first.fresh.size)
    val notified = first.kept + first.fresh.map { it.key }

    val second = AgendaPlanner.dedupe(AgendaPlanner.notices(listOf(doc), today), notified, today)
    assertTrue(second.fresh.isEmpty())
  }

  @Test
  fun leadAndDayNoticesAreDistinctStages() {
    val doc = item("x", "2026-12-01", notifyDaysBefore = 7)
    val today = date("2026-12-01")

    val onTheDay = AgendaPlanner.dedupe(AgendaPlanner.notices(listOf(doc), today), setOf("x:2026-12-01:7"), today)

    assertEquals(listOf(Triple("x", "2026-12-01", 0)), summary(onTheDay.fresh))
  }

  @Test
  fun dedupePrunesOccurrencesOlderThanSixtyDays() {
    val today = date("2026-10-19")
    val notified = setOf(
      "old:2026-08-19:0",
      "edge:2026-08-20:7",
      "recent:2026-10-01:0",
      "future:2026-11-01:7",
      "broken",
    )

    val selection = AgendaPlanner.dedupe(emptyList(), notified, today)

    assertEquals(setOf("edge:2026-08-20:7", "recent:2026-10-01:0", "future:2026-11-01:7"), selection.kept)
  }

  @Test
  fun upcomingListsTheNextSevenDaysInOrder() {
    val items = listOf(
      item("late", "2026-10-18"),
      item("seven", "2026-10-26"),
      item("eight", "2026-10-27"),
      item("today", "2026-10-19"),
      item("yearly", "2000-10-22", ItemRepeat.YEARLY),
      item("archived", "2026-10-20", archived = true),
    )

    assertEquals(
      listOf(Triple("today", "2026-10-19", 0), Triple("yearly", "2026-10-22", 3), Triple("seven", "2026-10-26", 7)),
      summary(AgendaPlanner.upcoming(items, date("2026-10-19"))),
    )
  }

  private fun goal(id: String, target: String, saved: String?, dueOn: String? = "2026-10-26", archived: Boolean = false) =
    Item(
      id = id,
      kind = "savings_goal",
      title = "Meta $id",
      data = buildMap {
        put("target", target)
        saved?.let { put("saved", it) }
      },
      dueOn = dueOn?.let(::date),
      notifyDaysBefore = 7,
      archivedAt = if (archived) Instant.parse("2026-01-01T00:00:00Z") else null,
    )

  @Test
  fun reachedSavingsGoalIsSilentInNoticesAndUpcoming() {
    val today = date("2026-10-19")
    val equal = goal("equal", "50000", "50000")
    val above = goal("above", "50000", "80000")
    val open = goal("open", "50000", "10000")

    assertEquals(listOf(Triple("open", "2026-10-26", 7)), summary(AgendaPlanner.notices(listOf(equal, above, open), today)))
    assertEquals(listOf("open"), AgendaPlanner.upcoming(listOf(equal, above, open), today).map { it.item.id })
  }

  @Test
  fun reachedSavingsGoalIsSilentOnTheDueDayAndWhenOverdue() {
    val reached = goal("r", "50000", "50000")

    assertTrue(AgendaPlanner.notices(listOf(reached), date("2026-10-26")).isEmpty())
    assertTrue(AgendaPlanner.notices(listOf(reached), date("2026-10-30")).isEmpty())
  }

  @Test
  fun savingsGoalBackBelowTheTargetNoticesTheDeadlineAgain() {
    val today = date("2026-10-19")
    val reached = goal("g", "50000", "50000")
    val reduced = goal("g", "50000", "49999")

    assertTrue(AgendaPlanner.notices(listOf(reached), today).isEmpty())
    assertEquals(listOf(Triple("g", "2026-10-26", 7)), summary(AgendaPlanner.notices(listOf(reduced), today)))
    assertEquals(listOf("g"), AgendaPlanner.upcoming(listOf(reduced), today).map { it.item.id })
  }

  @Test
  fun savingsGoalWithoutDeadlineNeverEntersTheAgenda() {
    val noDue = goal("n", "50000", "10000", dueOn = null)

    assertTrue(AgendaPlanner.notices(listOf(noDue), date("2026-10-19")).isEmpty())
    assertTrue(AgendaPlanner.upcoming(listOf(noDue), date("2026-10-19")).isEmpty())
  }

  @Test
  fun savingsGoalWithBrokenTargetStaysInTheAgenda() {
    val broken = goal("b", "abc", "0")

    assertEquals(listOf(Triple("b", "2026-10-26", 7)), summary(AgendaPlanner.notices(listOf(broken), date("2026-10-19"))))
  }

  @Test
  fun sweepIsStaleAfterTwentySixHoursOrWhenNeverRan() {
    val now = Instant.parse("2026-10-19T12:00:00Z")

    assertTrue(AgendaPlanner.sweepIsStale(null, now))
    assertFalse(AgendaPlanner.sweepIsStale(now.minusSeconds(60), now))
    assertFalse(AgendaPlanner.sweepIsStale(now.minusSeconds(26 * 3600), now))
    assertTrue(AgendaPlanner.sweepIsStale(now.minusSeconds(26 * 3600 + 1), now))
  }
}
