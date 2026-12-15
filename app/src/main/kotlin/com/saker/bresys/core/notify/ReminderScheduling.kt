package com.saker.bresys.core.notify

import com.saker.bresys.core.data.EventRepository
import com.saker.bresys.core.data.Reminder
import com.saker.bresys.core.data.ReminderLogRepository
import com.saker.bresys.core.data.ReminderRepository
import com.saker.bresys.core.data.RestorePhase
import com.saker.bresys.core.data.lastRegistrationAt
import java.time.Clock
import java.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class ReminderScheduling(
  private val reminders: ReminderRepository,
  private val logs: ReminderLogRepository,
  private val events: EventRepository,
  private val calculator: NextFireCalculator,
  private val notifier: Notifier,
  private val clock: Clock,
  private val cancelAlarm: suspend (String) -> Unit,
  private val registerAlarm: suspend (String, Instant) -> Unit,
) : ReminderScheduler {
  private val mutex = Mutex()

  override suspend fun schedule(reminder: Reminder, from: Instant) = mutex.withLock {
    scheduleLocked(reminder, from)
  }

  private suspend fun scheduleLocked(reminder: Reminder, from: Instant) {
    cancelAlarm(reminder.id)
    logs.discardOpenSlotsFrom(reminder.id, from)
    registerNext(reminder, from)
  }

  override suspend fun cancel(reminderId: String) = mutex.withLock {
    cancelAlarm(reminderId)
    logs.discardOpenSlotsFrom(reminderId, clock.instant())
  }

  override suspend fun rescheduleAll() = mutex.withLock {
    val now = clock.instant()
    reminders.observeEnabled().first().forEach { scheduleLocked(it, now) }
  }

  override suspend fun restoreSchedules() = mutex.withLock {
    val now = clock.instant()
    reminders.observeAll().first().forEach { reminder ->
      notifier.ensureChannel(reminder)
      cancelAlarm(reminder.id)
      logs.clearFutureLocalExpectations(reminder.id, now)
      registerNext(reminder, now)
    }
  }

  private suspend fun registerNext(reminder: Reminder, from: Instant) {
    if (!reminder.enabled) return
    val registeredAt = events.lastRegistrationAt(reminder)
    val next = calculator.next(reminder, from, logs.consecutiveIgnored(reminder.id, registeredAt)) ?: return
    logs.planSlot(reminder.id, next)
    registerAlarm(reminder.id, next)
  }
}

internal suspend fun rescheduleAfterBoot(restorePhase: String?, scheduler: ReminderScheduler) {
  if (restorePhase == RestorePhase.SCHEDULING) scheduler.restoreSchedules() else scheduler.rescheduleAll()
}
