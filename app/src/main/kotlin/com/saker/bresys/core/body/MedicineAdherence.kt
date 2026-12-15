package com.saker.bresys.core.body

import com.saker.bresys.core.data.REMINDER_ID_KEY
import com.saker.bresys.core.data.Reminder
import com.saker.bresys.core.data.ReminderKind
import com.saker.bresys.core.data.ReminderLog
import com.saker.bresys.core.data.ReminderOutcome
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import java.time.Duration
import java.time.Instant
import kotlin.math.roundToInt

data class MedicineAdherence(
  val firedCount: Int,
  val registeredCount: Int,
  val notFiredCount: Int,
  val recoveredExcludedCount: Int,
) {
  val unregisteredCount: Int get() = firedCount - registeredCount
  val percentage: Int? get() = if (firedCount == 0) null else (100.0 * registeredCount / firedCount).roundToInt()
}

fun calculateMedicineAdherence(
  reminder: Reminder,
  logs: List<ReminderLog>,
  events: List<Event>,
  now: Instant,
): MedicineAdherence {
  require(reminder.kind == ReminderKind.MEDICINE) { "O lembrete precisa ser do tipo remédio." }
  val start = now.minus(Duration.ofDays(7))
  val end = now.minus(Duration.ofMinutes(5))
  val slots = logs.filter {
    it.reminderId == reminder.id && !it.scheduledAt.isBefore(start) && !it.scheduledAt.isAfter(end)
  }.groupBy { it.scheduledAt }.values.map { duplicates ->
    duplicates.filter { it.localAlarmExpected }.minByOrNull { it.id } ?: duplicates.minBy { it.id }
  }
  val local = slots.filter { it.localAlarmExpected }
  val fired = local.filter { it.firedAt != null && !it.firedAt.isAfter(now) }
  val confirmedEventIds = events.filter {
    it.type == EventType.HABIT_CHECK && it.status == EventStatus.CONFIRMED &&
      it.metadata[REMINDER_ID_KEY] == reminder.id
  }.mapTo(mutableSetOf()) { it.id }
  val registered = fired.count {
    it.outcome == ReminderOutcome.ACTED && it.actedAt != null && !it.actedAt.isAfter(now) &&
      it.eventId in confirmedEventIds
  }
  return MedicineAdherence(
    firedCount = fired.size,
    registeredCount = registered,
    notFiredCount = local.size - fired.size,
    recoveredExcludedCount = slots.size - local.size,
  )
}
