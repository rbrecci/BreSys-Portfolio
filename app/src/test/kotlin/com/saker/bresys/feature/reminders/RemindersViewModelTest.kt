package com.saker.bresys.feature.reminders

import com.saker.bresys.core.data.REMINDER_ID_KEY
import com.saker.bresys.core.data.Reminder
import com.saker.bresys.core.data.ReminderKind
import com.saker.bresys.core.data.ReminderLog
import com.saker.bresys.core.data.ReminderLogRepository
import com.saker.bresys.core.data.ReminderOutcome
import com.saker.bresys.core.data.ReminderRepository
import com.saker.bresys.core.data.ReminderSchedule
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.notify.ReminderScheduler
import com.saker.bresys.feature.FakeEventRepository
import com.saker.bresys.feature.FakeReminderLogRepository
import com.saker.bresys.feature.FakeReminderRepository
import com.saker.bresys.feature.RecordingNotifier
import com.saker.bresys.feature.RecordingScheduler
import com.saker.bresys.feature.water.VibrationPreset
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RemindersViewModelTest {

  @Before
  fun setUp() {
    Dispatchers.setMain(UnconfinedTestDispatcher())
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  private fun medicine(id: String) =
    Reminder(id = id, name = "Remédio $id", kind = ReminderKind.MEDICINE, schedule = ReminderSchedule(everyMinutes = 60))

  private val now = Instant.parse("2026-10-20T15:00:00Z")

  private fun check(id: String, reminderId: String, at: Instant = now.minusSeconds(3_600)) =
    Event(
      id = id,
      occurredAt = at,
      type = EventType.HABIT_CHECK,
      source = EventSource.REMINDER,
      metadata = mapOf(REMINDER_ID_KEY to reminderId),
    )

  private fun slot(
    id: String,
    reminderId: String,
    at: Instant = now.minusSeconds(3_600),
    outcome: ReminderOutcome? = ReminderOutcome.IGNORED,
    eventId: String? = null,
    localAlarmExpected: Boolean = true,
  ) = ReminderLog(
    id = id,
    reminderId = reminderId,
    scheduledAt = at,
    firedAt = if (outcome == ReminderOutcome.MISSED || outcome == null) null else at,
    actedAt = if (outcome == ReminderOutcome.ACTED) at.plusSeconds(1) else null,
    outcome = outcome,
    eventId = eventId,
    localAlarmExpected = localAlarmExpected,
  )

  private fun faithfulLogs(backing: FakeReminderLogRepository): ReminderLogRepository =
    object : ReminderLogRepository by backing {
      override suspend fun consecutiveIgnored(reminderId: String, registeredAt: Instant?): Int {
        var streak = 0
        for (entry in backing.logs.value.filter { it.reminderId == reminderId && it.localAlarmExpected }
          .sortedByDescending { it.scheduledAt }) {
          if (registeredAt != null && entry.scheduledAt.isBefore(registeredAt)) return streak
          when (entry.outcome) {
            ReminderOutcome.ACTED -> return streak
            ReminderOutcome.IGNORED -> streak++
            else -> Unit
          }
        }
        return streak
      }
    }

  @Test
  fun `apagar cancela o alarme antes do DELETE`() = runTest {
    val order = mutableListOf<String>()
    val backing = FakeReminderRepository(listOf(medicine("med-a")))
    val repository =
      object : ReminderRepository by backing {
        override suspend fun delete(id: String) {
          order += "delete"
          backing.delete(id)
        }
      }
    val scheduler =
      object : ReminderScheduler by RecordingScheduler() {
        override suspend fun cancel(reminderId: String) {
          order += "cancel"
        }
      }
    val viewModel = RemindersViewModel(
      repository, scheduler, RecordingNotifier(), FakeReminderLogRepository(), FakeEventRepository(), Clock.fixed(now, ZoneId.of("UTC")),
      scope = backgroundScope,
    )
    runCurrent()

    viewModel.delete("med-a")
    runCurrent()

    assertEquals(listOf("cancel", "delete"), order)
    assertTrue(backing.reminders.value.isEmpty())
  }

  @Test
  fun `a lista traz a agua primeiro e o resto por nome`() = runTest {
    val water = Reminder(id = "water", name = "Agua", kind = ReminderKind.WATER, schedule = ReminderSchedule(everyMinutes = 60))
    val viewModel =
      RemindersViewModel(
        FakeReminderRepository(listOf(medicine("b"), medicine("a"), water)),
        RecordingScheduler(),
        RecordingNotifier(),
        FakeReminderLogRepository(),
        FakeEventRepository(),
        Clock.fixed(now, ZoneId.of("UTC")),
        scope = backgroundScope,
      )

    val listed = viewModel.uiState.first { it.isNotEmpty() }

    assertEquals(listOf("water", "a", "b"), listed.map { it.id })
  }

  @Test
  fun `lista sem remedios nao inventa adesao`() = runTest {
    val reminders = FakeReminderRepository(listOf(medicine("stretch").copy(kind = ReminderKind.STRETCH)))
    val viewModel = RemindersViewModel(
      reminders, RecordingScheduler(), RecordingNotifier(), FakeReminderLogRepository(), FakeEventRepository(),
      Clock.fixed(now, ZoneId.of("UTC")), scope = backgroundScope,
    )
    backgroundScope.launch { viewModel.medicineAdherence.collect {} }
    runCurrent()
    assertTrue(viewModel.medicineAdherence.value.isEmpty())

    reminders.reminders.value = emptyList()
    runCurrent()
    assertTrue(viewModel.medicineAdherence.value.isEmpty())
  }

  @Test
  fun `remedios de mesmo nome mantem adesao por id e excluem outros checks`() = runTest {
    val reminders = listOf(medicine("a").copy(name = "Vitamina"), medicine("b").copy(name = "Vitamina"))
    val events = FakeEventRepository(listOf(
      check("correct", "a"),
      check("stretch-check", "stretch"),
      check("other-type", "a").copy(type = EventType.WATER),
      check("manual", "a").copy(metadata = mapOf("item_id" to "a")),
    ))
    val logs = FakeReminderLogRepository(listOf(
      slot("a1", "a", eventId = "correct", outcome = ReminderOutcome.ACTED),
      slot("a2", "a", at = now.minusSeconds(3_000), eventId = "stretch-check", outcome = ReminderOutcome.ACTED),
      slot("a3", "a", at = now.minusSeconds(2_400), eventId = "other-type", outcome = ReminderOutcome.ACTED),
      slot("a4", "a", at = now.minusSeconds(1_800), eventId = "manual", outcome = ReminderOutcome.ACTED),
      slot("b1", "b", eventId = "correct", outcome = ReminderOutcome.ACTED),
    ))
    val viewModel = RemindersViewModel(
      FakeReminderRepository(reminders), RecordingScheduler(), RecordingNotifier(), logs, events,
      Clock.fixed(now, ZoneId.of("UTC")), scope = backgroundScope,
    )
    backgroundScope.launch { viewModel.medicineAdherence.collect {} }
    runCurrent()

    val adherence = viewModel.medicineAdherence.value
    assertEquals(setOf("a", "b"), adherence.keys)
    assertEquals(4, adherence.getValue("a").adherence.firedCount)
    assertEquals(1, adherence.getValue("a").adherence.registeredCount)
    assertEquals(25, adherence.getValue("a").adherence.percentage)
    assertEquals(0, adherence.getValue("b").adherence.registeredCount)
  }

  @Test
  fun `adesao nao perde registro depois dos primeiros quinhentos checks`() = runTest {
    val events = FakeEventRepository(
      List(501) { check("stretch-$it", "stretch", now.minusSeconds(600L + it)) } + check("medicine-check", "a"),
    )
    val viewModel = RemindersViewModel(
      FakeReminderRepository(listOf(medicine("a"))), RecordingScheduler(), RecordingNotifier(),
      FakeReminderLogRepository(listOf(slot("acted", "a", outcome = ReminderOutcome.ACTED, eventId = "medicine-check"))),
      events, Clock.fixed(now, ZoneId.of("UTC")), scope = backgroundScope,
    )
    backgroundScope.launch { viewModel.medicineAdherence.collect {} }
    runCurrent()

    assertEquals(100, viewModel.medicineAdherence.value.getValue("a").adherence.percentage)
    assertEquals(setOf(EventType.HABIT_CHECK), events.lastFilter?.types)
    assertEquals(now.minus(Duration.ofDays(7)), events.lastFilter?.from)
  }

  @Test
  fun `descartar evento confirmado recalcula a adesao sem alterar disparos`() = runTest {
    val events = FakeEventRepository(listOf(check("acted", "a")))
    val viewModel = RemindersViewModel(
      FakeReminderRepository(listOf(medicine("a"))), RecordingScheduler(), RecordingNotifier(),
      FakeReminderLogRepository(listOf(slot("slot", "a", outcome = ReminderOutcome.ACTED, eventId = "acted"))),
      events, Clock.fixed(now, ZoneId.of("UTC")), scope = backgroundScope,
    )
    backgroundScope.launch { viewModel.medicineAdherence.collect {} }
    runCurrent()
    assertEquals(100, viewModel.medicineAdherence.value.getValue("a").adherence.percentage)

    events.update(events.events.value.single().copy(status = EventStatus.DISMISSED))
    runCurrent()

    val adherence = viewModel.medicineAdherence.value.getValue("a").adherence
    assertEquals(1, adherence.firedCount)
    assertEquals(0, adherence.registeredCount)
    assertEquals(1, adherence.unregisteredCount)
    assertEquals(0, adherence.percentage)
  }

  @Test
  fun `excluir lembrete remove sua adesao mesmo com logs ainda emitidos`() = runTest {
    val reminders = FakeReminderRepository(listOf(medicine("a"), medicine("b")))
    val scheduler = RecordingScheduler()
    val notifier = RecordingNotifier()
    val viewModel = RemindersViewModel(
      reminders, scheduler, notifier, FakeReminderLogRepository(listOf(slot("a1", "a"), slot("b1", "b"))),
      FakeEventRepository(), Clock.fixed(now, ZoneId.of("UTC")), scope = backgroundScope,
    )
    backgroundScope.launch { viewModel.medicineAdherence.collect {} }
    runCurrent()
    assertEquals(setOf("a", "b"), viewModel.medicineAdherence.value.keys)

    viewModel.delete("a")
    runCurrent()

    assertEquals(setOf("b"), viewModel.medicineAdherence.value.keys)
    assertEquals(listOf("a"), scheduler.cancelled)
    assertEquals(listOf("a"), notifier.cancelled)
  }

  @Test
  fun `sem alarme disparado nao calcula percentual e exclui logs recuperados`() = runTest {
    val viewModel = RemindersViewModel(
      FakeReminderRepository(listOf(medicine("a"))), RecordingScheduler(), RecordingNotifier(),
      FakeReminderLogRepository(listOf(
        slot("missed", "a", outcome = ReminderOutcome.MISSED),
        slot("recovered", "a", at = now.minusSeconds(1_800), localAlarmExpected = false),
      )),
      FakeEventRepository(), Clock.fixed(now, ZoneId.of("UTC")), scope = backgroundScope,
    )
    backgroundScope.launch { viewModel.medicineAdherence.collect {} }
    runCurrent()

    val adherence = viewModel.medicineAdherence.value.getValue("a").adherence
    assertNull(adherence.percentage)
    assertEquals(0, adherence.firedCount)
    assertEquals(1, adherence.notFiredCount)
    assertEquals(1, adherence.recoveredExcludedCount)
  }

  @Test
  fun `pausa usa ignorados locais por id e desligar preserva adesao`() = runTest {
    val reminder = medicine("a").copy(skipAfterIgnored = 2)
    val reminders = FakeReminderRepository(listOf(reminder, medicine("b").copy(skipAfterIgnored = 1)))
    val logs = FakeReminderLogRepository(listOf(
      slot("ignored1", "a", at = now.minusSeconds(3_600)),
      slot("missed", "a", at = now.minusSeconds(3_000), outcome = ReminderOutcome.MISSED),
      slot("ignored2", "a", at = now.minusSeconds(2_400)),
      slot("recovered", "b", localAlarmExpected = false),
    ))
    val viewModel = RemindersViewModel(
      reminders, RecordingScheduler(), RecordingNotifier(), faithfulLogs(logs), FakeEventRepository(),
      Clock.fixed(now, ZoneId.of("UTC")), scope = backgroundScope,
    )
    backgroundScope.launch { viewModel.medicineAdherence.collect {} }
    runCurrent()
    val original = viewModel.medicineAdherence.value.getValue("a").adherence
    assertTrue(viewModel.medicineAdherence.value.getValue("a").pausedByIgnored)
    assertFalse(viewModel.medicineAdherence.value.getValue("b").pausedByIgnored)

    reminders.setEnabled("a", false)
    runCurrent()
    assertFalse(viewModel.medicineAdherence.value.getValue("a").pausedByIgnored)
    assertEquals(original, viewModel.medicineAdherence.value.getValue("a").adherence)

    reminders.upsert(reminder.copy(skipAfterIgnored = 3))
    runCurrent()
    assertFalse(viewModel.medicineAdherence.value.getValue("a").pausedByIgnored)
    reminders.upsert(reminder)
    runCurrent()
    assertTrue(viewModel.medicineAdherence.value.getValue("a").pausedByIgnored)
  }

  @Test
  fun `novos logs e registros recalculam pausa sem confundir outros habitos`() = runTest {
    val logs = FakeReminderLogRepository(listOf(slot("first", "a")))
    val events = FakeEventRepository()
    val viewModel = RemindersViewModel(
      FakeReminderRepository(listOf(medicine("a").copy(skipAfterIgnored = 2))), RecordingScheduler(), RecordingNotifier(),
      faithfulLogs(logs), events, Clock.fixed(now, ZoneId.of("UTC")), scope = backgroundScope,
    )
    backgroundScope.launch { viewModel.medicineAdherence.collect {} }
    runCurrent()
    assertFalse(viewModel.medicineAdherence.value.getValue("a").pausedByIgnored)

    logs.logs.value = logs.logs.value + slot("second", "a", at = now.minusSeconds(1_800))
    runCurrent()
    assertTrue(viewModel.medicineAdherence.value.getValue("a").pausedByIgnored)
    assertEquals(2, viewModel.medicineAdherence.value.getValue("a").adherence.firedCount)

    events.record(check("stretch", "stretch", now.minusSeconds(600)))
    runCurrent()
    assertTrue(viewModel.medicineAdherence.value.getValue("a").pausedByIgnored)
    events.record(check("medicine", "a", now.minusSeconds(600)))
    runCurrent()
    assertFalse(viewModel.medicineAdherence.value.getValue("a").pausedByIgnored)

    events.dismiss("medicine")
    runCurrent()
    assertTrue(viewModel.medicineAdherence.value.getValue("a").pausedByIgnored)
  }

  @Test
  fun `tick de um minuto vence tolerancia de cinco minutos sem novo log`() = runTest {
    val clock = MutableClock(now)
    val viewModel = RemindersViewModel(
      FakeReminderRepository(listOf(medicine("a"))), RecordingScheduler(), RecordingNotifier(),
      FakeReminderLogRepository(listOf(slot("recent", "a", at = now.minusSeconds(241)))),
      FakeEventRepository(), clock, scope = backgroundScope,
    )
    backgroundScope.launch { viewModel.medicineAdherence.collect {} }
    runCurrent()
    assertNull(viewModel.medicineAdherence.value.getValue("a").adherence.percentage)

    clock.current = now.plusSeconds(60)
    advanceTimeBy(60_000)
    runCurrent()

    assertEquals(1, viewModel.medicineAdherence.value.getValue("a").adherence.firedCount)
  }

  @Test
  fun `tick renova janela de sete dias e remove slot que envelheceu`() = runTest {
    val clock = MutableClock(now)
    val events = FakeEventRepository()
    val viewModel = RemindersViewModel(
      FakeReminderRepository(listOf(medicine("a"))), RecordingScheduler(), RecordingNotifier(),
      FakeReminderLogRepository(listOf(slot("old", "a", at = now.minus(Duration.ofDays(7)).plusSeconds(30)))),
      events, clock, scope = backgroundScope,
    )
    backgroundScope.launch { viewModel.medicineAdherence.collect {} }
    runCurrent()
    assertEquals(1, viewModel.medicineAdherence.value.getValue("a").adherence.firedCount)

    clock.current = now.plusSeconds(60)
    advanceTimeBy(60_000)
    runCurrent()

    assertEquals(0, viewModel.medicineAdherence.value.getValue("a").adherence.firedCount)
    assertNull(viewModel.medicineAdherence.value.getValue("a").adherence.percentage)
    assertEquals(clock.current.minus(Duration.ofDays(7)), events.lastFilter?.from)
  }

  @Test
  fun `mudanca de flow usa horario atual antes do proximo tick`() = runTest {
    val clock = MutableClock(now)
    val logs = FakeReminderLogRepository(listOf(slot("recent", "a", at = now.minusSeconds(241))))
    val viewModel = RemindersViewModel(
      FakeReminderRepository(listOf(medicine("a"))), RecordingScheduler(), RecordingNotifier(),
      logs, FakeEventRepository(), clock, scope = backgroundScope,
    )
    backgroundScope.launch { viewModel.medicineAdherence.collect {} }
    runCurrent()
    assertEquals(0, viewModel.medicineAdherence.value.getValue("a").adherence.firedCount)

    clock.current = now.plusSeconds(60)
    logs.logs.value = logs.logs.value + slot("other", "other")
    runCurrent()

    assertEquals(1, viewModel.medicineAdherence.value.getValue("a").adherence.firedCount)
  }

  private class MutableClock(var current: Instant) : Clock() {
    override fun instant(): Instant = current
    override fun getZone(): ZoneId = ZoneId.of("UTC")
    override fun withZone(zone: ZoneId): Clock = Clock.fixed(current, zone)
  }

  @Test
  fun `criar grava com id UUID, cria o canal e agenda na hora`() = runTest {
    val reminders = FakeReminderRepository()
    val scheduler = RecordingScheduler()
    val notifier = RecordingNotifier()
    val viewModel = ReminderEditViewModel(reminders, scheduler, notifier, reminderId = null)
    advanceUntilIdle()

    viewModel.setName("  Alongar  ")
    viewModel.setEveryMinutes(90)
    viewModel.setVibration(VibrationPreset.ONE_LONG)
    viewModel.setSkipAfterIgnored(2)
    viewModel.save()
    advanceUntilIdle()

    val saved = reminders.reminders.value.single()
    UUID.fromString(saved.id)
    assertEquals("Alongar", saved.name)
    assertEquals(ReminderKind.STRETCH, saved.kind)
    assertEquals(90, saved.schedule.everyMinutes)
    assertEquals("stretch_one_long", saved.channelId)
    assertEquals(VibrationPreset.ONE_LONG.pattern, saved.vibrationPattern)
    assertEquals(2, saved.skipAfterIgnored)
    assertEquals(listOf(saved), scheduler.scheduled)
    assertEquals(listOf(saved), notifier.channelsEnsured)
    assertTrue(viewModel.uiState.value.saved)
  }

  @Test
  fun `horario fixo grava sem intervalo`() = runTest {
    val reminders = FakeReminderRepository()
    val viewModel = ReminderEditViewModel(reminders, RecordingScheduler(), RecordingNotifier(), reminderId = null)
    advanceUntilIdle()

    viewModel.setName("Remédio")
    viewModel.setKind(ReminderKind.MEDICINE)
    viewModel.setEveryMinutes(60)
    viewModel.addTime(LocalTime.of(20, 0))
    viewModel.addTime(LocalTime.of(8, 0))
    viewModel.save()
    advanceUntilIdle()

    val saved = reminders.reminders.value.single()
    assertEquals(listOf(LocalTime.of(8, 0), LocalTime.of(20, 0)), saved.schedule.atTimes)
    assertNull(saved.schedule.everyMinutes)
    assertEquals("medicine_two_short", saved.channelId)
  }

  @Test
  fun `sem horario e sem intervalo o salvar nao grava nada`() = runTest {
    val reminders = FakeReminderRepository()
    val scheduler = RecordingScheduler()
    val viewModel = ReminderEditViewModel(reminders, scheduler, RecordingNotifier(), reminderId = null)
    advanceUntilIdle()

    viewModel.setName("Alongar")
    viewModel.setEveryMinutes(null)
    viewModel.save()
    advanceUntilIdle()

    assertTrue(reminders.reminders.value.isEmpty())
    assertTrue(scheduler.scheduled.isEmpty())
  }

  @Test
  fun `editar abre com o gravado e salva no mesmo id`() = runTest {
    val existing = medicine("med-a").copy(escalate = true, skipAfterIgnored = 4)
    val reminders = FakeReminderRepository(listOf(existing))
    val viewModel = ReminderEditViewModel(reminders, RecordingScheduler(), RecordingNotifier(), reminderId = "med-a")
    advanceUntilIdle()

    assertEquals("Remédio med-a", viewModel.uiState.value.name)
    assertEquals(4, viewModel.uiState.value.skipAfterIgnored)

    viewModel.setName("Remédio novo")
    viewModel.save()
    advanceUntilIdle()

    val saved = reminders.reminders.value.single()
    assertEquals("med-a", saved.id)
    assertEquals("Remédio novo", saved.name)
    assertTrue(saved.escalate)
  }
}
