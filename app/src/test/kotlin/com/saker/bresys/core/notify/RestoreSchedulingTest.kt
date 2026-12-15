package com.saker.bresys.core.notify

import com.saker.bresys.core.data.FakeReminderLogDao
import com.saker.bresys.core.data.Reminder
import com.saker.bresys.core.data.ReminderKind
import com.saker.bresys.core.data.ReminderLogEntity
import com.saker.bresys.core.data.ReminderSchedule
import com.saker.bresys.core.data.RestoreLogQueue
import com.saker.bresys.core.data.RestorePhase
import com.saker.bresys.core.data.RoomReminderLogRepository
import com.saker.bresys.core.data.SilentWindow
import com.saker.bresys.core.data.SyncOperation
import com.saker.bresys.feature.FakeEventRepository
import com.saker.bresys.feature.FakeReminderRepository
import java.time.Clock
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RestoreSchedulingTest {
  private val now = Instant.parse("2026-10-17T15:00:00Z")
  private val next = now.plusSeconds(1_800)
  private val reminder = Reminder("water", "Água", ReminderKind.WATER,
    schedule = ReminderSchedule(atTimes = listOf(LocalTime.of(15, 30))))

  private fun slot(id: String, at: Instant, expected: Boolean = true) = ReminderLogEntity(
    id, "water", at, null, null, null, null, updatedAt = now.minusSeconds(60), localAlarmExpected = expected,
  )

  private inner class Fixture(
    initial: List<ReminderLogEntity> = emptyList(),
    reminders: List<Reminder> = listOf(reminder),
  ) {
    val dao = FakeReminderLogDao(slots = initial)
    val queue = RestoreLogQueue()
    val logs = RoomReminderLogRepository(dao, queue, Clock.fixed(now, ZoneOffset.UTC)) { it() }
    val reminders = FakeReminderRepository(reminders)
    val calls = mutableListOf<String>()
    val alarms = linkedMapOf("water" to now.minusSeconds(600))
    var register: suspend (String, Instant) -> Unit = { _, _ -> }
    val notifier = object : Notifier {
      override fun ensureChannel(reminder: Reminder) { calls += "channel:${reminder.id}" }
      override fun notifyReminder(reminder: Reminder, scheduledAt: Instant, escalation: EscalationLevel): Unit =
        error("Restauração não dispara notificação atrasada")
      override fun cancelReminder(reminderId: String) = Unit
      override fun channelVibrationEnabled(reminder: Reminder): Boolean = true
    }

    fun scheduler() = ReminderScheduling(
      reminders = reminders, logs = logs, events = FakeEventRepository(),
      calculator = DefaultNextFireCalculator(ZoneOffset.UTC), notifier = notifier,
      clock = Clock.fixed(now, ZoneOffset.UTC),
      cancelAlarm = { id -> calls += "cancel:$id"; alarms.remove(id); Unit },
      registerAlarm = { id, at ->
        assertTrue("Canal deve existir antes do registro", "channel:$id" in calls)
        assertFalse("O PendingIntent anterior deve ter sido cancelado", id in alarms)
        assertTrue("Slot precisa existir antes do alarme", dao.slots.any {
          it.reminderId == id && it.scheduledAt == at && it.localAlarmExpected
        })
        calls += "register:$id:$at"
        alarms[id] = at
        register(id, at)
      },
    )

    fun assertNoDestructiveCalls() {
      assertEquals(0, dao.discardCalls)
      assertEquals(0, dao.deleteCalls)
      assertTrue(queue.operations.none { it == SyncOperation.DELETE })
    }
  }

  @Test
  fun enabledReminderCancelsPreviousAlarmAndClearsOnlyFutureOpenExpectations() = runTest {
    val past = slot("past", now.minusSeconds(600))
    val future = slot("old-future", now.plusSeconds(3_600))
    val fired = slot("fired", now.plusSeconds(4_000)).copy(firedAt = now, outcome = "fired")
    val acted = slot("acted", now.plusSeconds(4_100)).copy(actedAt = now, outcome = "acted")
    val closed = slot("closed", now.plusSeconds(4_200)).copy(outcome = "missed")
    val other = slot("other", now.plusSeconds(4_300)).copy(reminderId = "other")
    val initial = listOf(past, future, fired, acted, closed, other)
    val f = Fixture(initial)

    f.scheduler().restoreSchedules()

    assertEquals(next, f.alarms["water"])
    assertEquals(listOf("channel:water", "cancel:water", "register:water:$next"), f.calls)
    assertEquals(initial.map { if (it.id == future.id) it.copy(localAlarmExpected = false) else it },
      f.dao.slots.filter { it.id in initial.map { row -> row.id } })
    assertEquals(1, f.dao.slots.count { it.scheduledAt == next && it.localAlarmExpected })
    assertEquals(initial.size + 1, f.dao.slots.size)
    f.assertNoDestructiveCalls()
  }

  @Test
  fun disabledReminderCancelsOldAlarmWithoutRegisteringAnother() = runTest {
    val old = slot("future", next)
    val f = Fixture(listOf(old), listOf(reminder.copy(enabled = false)))

    f.scheduler().restoreSchedules()

    assertTrue(f.alarms.isEmpty())
    assertEquals(listOf("channel:water", "cancel:water"), f.calls)
    assertEquals(listOf(old.copy(localAlarmExpected = false)), f.dao.slots)
    assertTrue(f.queue.operations.isEmpty())
    f.assertNoDestructiveCalls()
  }

  @Test
  fun silentWindowUsesExistingCalculatorAndSkipsSilencedTime() = runTest {
    val silenced = reminder.copy(
      schedule = ReminderSchedule(atTimes = listOf(LocalTime.of(15, 30), LocalTime.of(16, 30))),
      silentWindows = listOf(SilentWindow(LocalTime.of(15, 15), LocalTime.of(16, 0))),
    )
    val f = Fixture(reminders = listOf(silenced))

    f.scheduler().restoreSchedules()

    assertEquals(now.plusSeconds(5_400), f.alarms["water"])
    assertFalse(f.dao.slots.any { it.scheduledAt == next })
    f.assertNoDestructiveCalls()
  }

  @Test
  fun pastTimeIsPreservedAsHistoryAndOnlyTomorrowIsScheduled() = runTest {
    val past = slot("imported-past", now.minusSeconds(3_600), expected = false)
    val f = Fixture(listOf(past), listOf(reminder.copy(
      schedule = ReminderSchedule(atTimes = listOf(LocalTime.of(14, 0))),
    )))

    f.scheduler().restoreSchedules()

    assertEquals(Instant.parse("2026-10-18T14:00:00Z"), f.alarms["water"])
    assertEquals(past, f.dao.slots.single { it.id == past.id })
    assertTrue(f.calls.filter { it.startsWith("register:") }.all { it.endsWith("2026-10-18T14:00:00Z") })
    f.assertNoDestructiveCalls()
  }

  @Test
  fun coincidentImportedSlotKeepsIdentityAndBecomesLocalExpectationWithoutDuplication() = runTest {
    val imported = slot("remote-id", next, expected = false)
    val f = Fixture(listOf(imported))

    f.scheduler().restoreSchedules()

    assertEquals(1, f.dao.slots.size)
    assertEquals("remote-id", f.dao.slots.single().id)
    assertEquals(next, f.dao.slots.single().scheduledAt)
    assertTrue(f.dao.slots.single().localAlarmExpected)
    assertEquals(next, f.alarms["water"])
    f.assertNoDestructiveCalls()
  }

  @Test
  fun replayAfterDeathFollowingAlarmRegistrationKeepsHistoryAndSingleSlot() = runTest {
    val history = slot("history", now.minusSeconds(600), expected = false).copy(outcome = "ignored", firedAt = now.minusSeconds(590))
    val imported = slot("next", next, expected = false)
    val f = Fixture(listOf(history, imported))
    f.register = { _, _ -> throw SchedulingDeath() }

    try {
      f.scheduler().restoreSchedules()
      fail("Morte simulada foi consumida")
    } catch (_: SchedulingDeath) {
      assertEquals(next, f.alarms["water"])
    }
    f.register = { _, _ -> }
    f.scheduler().restoreSchedules()

    assertEquals(history, f.dao.slots.single { it.id == "history" })
    assertEquals(2, f.dao.slots.size)
    assertEquals("next", f.dao.slots.single { it.scheduledAt == next }.id)
    assertTrue(f.dao.slots.single { it.scheduledAt == next }.localAlarmExpected)
    assertEquals(2, f.calls.count { it.startsWith("register:") })
    f.assertNoDestructiveCalls()
  }

  @Test
  fun ordinaryScheduleWaitsForRestoreOnTheSameSchedulerInstance() = runTest {
    val f = Fixture()
    val entered = CompletableDeferred<Unit>()
    val release = CompletableDeferred<Unit>()
    var registrations = 0
    f.register = { _, _ -> if (++registrations == 1) { entered.complete(Unit); release.await() } }
    val scheduler = f.scheduler()
    val restore = async { scheduler.restoreSchedules() }
    entered.await()
    val before = f.calls.toList()
    val normal = async { scheduler.schedule(reminder, now.plusSeconds(1_800)) }
    runCurrent()
    assertEquals(before, f.calls)
    assertEquals(0, f.dao.discardCalls)
    assertFalse(normal.isCompleted)
    release.complete(Unit)

    restore.await()
    normal.await()
    assertEquals(2, registrations)
    assertEquals(Instant.parse("2026-10-18T15:30:00Z"), f.alarms["water"])
  }

  @Test
  fun cancelWaitsForRestoreOnTheSameSchedulerInstance() = runTest {
    val f = Fixture()
    val entered = CompletableDeferred<Unit>()
    val release = CompletableDeferred<Unit>()
    f.register = { _, _ -> entered.complete(Unit); release.await() }
    val scheduler = f.scheduler()
    val restore = async { scheduler.restoreSchedules() }
    entered.await()
    val before = f.calls.toList()
    val cancel = async { scheduler.cancel("water") }
    runCurrent()
    assertEquals(before, f.calls)
    assertFalse(cancel.isCompleted)
    release.complete(Unit)

    restore.await()
    cancel.await()
    assertTrue(f.alarms.isEmpty())
  }

  @Test
  fun importedIgnoredHistoryDoesNotPauseNewDevice() = runTest {
    val history = List(4) { index -> slot("imported-$index", now.minusSeconds(600L + index * 600), false)
      .copy(firedAt = now.minusSeconds(300), outcome = "ignored") }
    val f = Fixture(history)

    f.scheduler().restoreSchedules()

    assertEquals(next, f.alarms["water"])
    assertEquals(history, f.dao.slots.filter { it.id.startsWith("imported-") })
    f.assertNoDestructiveCalls()
  }

  @Test
  fun channelIsConfirmedBeforeAnyAlarmIsRegistered() = runTest {
    val second = reminder.copy(id = "medicine", name = "Remédio")
    val f = Fixture(reminders = listOf(reminder, second))
    f.scheduler().restoreSchedules()
    for (id in listOf("water", "medicine")) {
      assertTrue(f.calls.indexOf("channel:$id") >= 0)
      assertTrue(f.calls.indexOf("channel:$id") < f.calls.indexOf("register:$id:$next"))
      assertEquals(next, f.alarms[id])
    }
    f.assertNoDestructiveCalls()
  }

  @Test
  fun bootWithSchedulingPhaseUsesRecoveryBeforeAllowingNormalBootFlow() = runTest {
    val calls = mutableListOf<String>()
    val scheduler = bootScheduler(calls)
    rescheduleAfterBoot(RestorePhase.SCHEDULING, scheduler)
    assertEquals(listOf("restore"), calls)

    rescheduleAfterBoot(RestorePhase.COMPLETE, scheduler)
    assertEquals(listOf("restore", "normal"), calls)
  }

  @Test
  fun ordinaryBootKeepsExistingRescheduleFlow() = runTest {
    for (phase in listOf(null, RestorePhase.PENDING, RestorePhase.SKIPPED, RestorePhase.PARTIAL)) {
      val calls = mutableListOf<String>()
      rescheduleAfterBoot(phase, bootScheduler(calls))
      assertEquals(listOf("normal"), calls)
    }
  }

  private fun bootScheduler(calls: MutableList<String>) = object : ReminderScheduler {
    override suspend fun schedule(reminder: Reminder, from: Instant): Unit = error("Boot não agenda individualmente")
    override suspend fun cancel(reminderId: String): Unit = error("Boot não cancela individualmente")
    override suspend fun rescheduleAll() { calls += "normal" }
    override suspend fun restoreSchedules() { calls += "restore" }
  }
}

private class SchedulingDeath : Error("Morte depois do registro do alarme")
