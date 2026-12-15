package com.saker.bresys.core.notify

import com.saker.bresys.core.data.Reminder
import com.saker.bresys.core.data.ReminderKind
import com.saker.bresys.core.data.ReminderLog
import com.saker.bresys.core.data.ReminderLogRepository
import com.saker.bresys.core.data.ReminderSchedule
import com.saker.bresys.core.data.SilentWindow
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventType
import com.saker.bresys.feature.FakeEventRepository
import com.saker.bresys.feature.FakeReminderRepository
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Anota a ordem das chamadas, que e o que esta em jogo aqui. O `closeStaleSlots`
 * fecha todo slot vencido em aberto, e o slot que esta disparando sempre esta
 * vencido, porque o alarme e inexato e chega atrasado.
 */
private class RecordingLogRepository : ReminderLogRepository {
  val calls = mutableListOf<String>()
  val registeredAtSeen = mutableListOf<Instant?>()

  override suspend fun planSlot(reminderId: String, scheduledAt: Instant): String {
    calls += "planSlot"
    return "slot"
  }

  override suspend fun markFired(reminderId: String, scheduledAt: Instant, firedAt: Instant) {
    calls += "markFired"
  }

  override suspend fun markActed(reminderId: String, actedAt: Instant, eventId: String): Boolean {
    calls += "markActed"
    return true
  }

  override suspend fun discardOpenSlotsFrom(reminderId: String, from: Instant) {
    calls += "discardOpenSlotsFrom"
  }

  override suspend fun closeStaleSlots(now: Instant) {
    calls += "closeStaleSlots"
  }

  override suspend fun clearFutureLocalExpectations(reminderId: String, from: Instant) = Unit

  override suspend fun consecutiveIgnored(reminderId: String, registeredAt: Instant?): Int {
    calls += "consecutiveIgnored"
    registeredAtSeen += registeredAt
    return 0
  }

  override fun observeRecent(reminderId: String?, window: Duration): Flow<List<ReminderLog>> =
    flowOf(emptyList())
}

private class RecordingNotifier : Notifier {
  var notified = 0

  override fun ensureChannel(reminder: Reminder) = Unit

  override fun notifyReminder(reminder: Reminder, scheduledAt: Instant, escalation: EscalationLevel) {
    notified++
  }

  override fun cancelReminder(reminderId: String) = Unit

  override fun channelVibrationEnabled(reminder: Reminder): Boolean = true
}

private class RecordingScheduler : ReminderScheduler {
  var scheduled = 0

  override suspend fun schedule(reminder: Reminder, from: Instant) {
    scheduled++
  }

  override suspend fun cancel(reminderId: String) = Unit

  override suspend fun rescheduleAll() = Unit

  override suspend fun restoreSchedules() = Unit
}

class ReminderFireTest {

  private val scheduledAt = Instant.parse("2026-10-06T21:05:00Z")

  /** O atraso de 100 segundos e o que foi medido no Redmi, nao um numero inventado. */
  private val firedAt = Instant.parse("2026-10-06T21:06:40Z")

  private val reminder =
    Reminder(
      id = "water",
      name = "Agua",
      kind = ReminderKind.WATER,
      schedule = ReminderSchedule(everyMinutes = 5),
      escalate = true,
      stepQuantity = 500.0,
      stepUnit = "ml",
      dailyTarget = 2_000.0,
    )

  private val logs = RecordingLogRepository()
  private val notifier = RecordingNotifier()
  private val scheduler = RecordingScheduler()

  private suspend fun fire() =
    handleReminderFire(
      reminders = FakeReminderRepository(listOf(reminder)),
      logs = logs,
      events = FakeEventRepository(),
      notifier = notifier,
      scheduler = scheduler,
      reminderId = "water",
      scheduledAt = scheduledAt,
      now = firedAt,
    )

  @Test
  fun `o disparo e registrado antes de fechar os slots vencidos`() = runTest {
    fire()

    val fired = logs.calls.indexOf("markFired")
    val closed = logs.calls.indexOf("closeStaleSlots")
    assertTrue("markFired nao foi chamado", fired >= 0)
    assertTrue("closeStaleSlots nao foi chamado", closed >= 0)
    assertTrue(
      "markFired precisa vir antes de closeStaleSlots, senao o slot que esta " +
        "vibrando e fechado como missed. Ordem observada: ${logs.calls}",
      fired < closed,
    )
  }

  @Test
  fun `a escalada so consulta a sequencia de ignorados depois de fechar os slots`() = runTest {
    fire()

    val closed = logs.calls.indexOf("closeStaleSlots")
    val counted = logs.calls.indexOf("consecutiveIgnored")
    assertTrue(
      "consecutiveIgnored precisa vir depois de closeStaleSlots, senao a escalada " +
        "decide com o desfecho do disparo anterior ainda em aberto. Ordem observada: ${logs.calls}",
      closed < counted,
    )
  }

  @Test
  fun `o disparo notifica e reagenda uma vez`() = runTest {
    fire()

    assertEquals(1, notifier.notified)
    assertEquals(1, scheduler.scheduled)
  }

  @Test
  fun `alarme atrasado que chega dentro do silencio nao notifica, descarta o slot e reagenda`() = runTest {
    // 21:06:40Z sao 18:06 em Sao Paulo, dentro do silencio das 18h as 22h.
    val silenced = reminder.copy(silentWindows = listOf(SilentWindow(LocalTime.of(18, 0), LocalTime.of(22, 0))))

    handleReminderFire(
      reminders = FakeReminderRepository(listOf(silenced)),
      logs = logs,
      events = FakeEventRepository(),
      notifier = notifier,
      scheduler = scheduler,
      reminderId = "water",
      scheduledAt = scheduledAt,
      now = firedAt,
    )

    assertEquals(0, notifier.notified)
    assertEquals(1, scheduler.scheduled)
    // Marcar como disparado faria o slot virar ignorado e contar para a pausa.
    assertTrue("o slot calado nao pode contar como disparo: ${logs.calls}", "markFired" !in logs.calls)
    assertTrue("o slot calado precisa sair do log: ${logs.calls}", "discardOpenSlotsFrom" in logs.calls)
  }

  @Test
  fun `lembrete apagado entre o agendamento e o disparo nao notifica nem reagenda`() = runTest {
    handleReminderFire(
      reminders = FakeReminderRepository(emptyList()),
      logs = logs,
      events = FakeEventRepository(),
      notifier = notifier,
      scheduler = scheduler,
      reminderId = "water",
      scheduledAt = scheduledAt,
      now = firedAt,
    )

    assertEquals(emptyList<String>(), logs.calls)
    assertEquals(0, notifier.notified)
    assertEquals(0, scheduler.scheduled)
  }

  private fun medicine(id: String) =
    Reminder(id = id, name = id, kind = ReminderKind.MEDICINE, schedule = ReminderSchedule(everyMinutes = 5), escalate = true)

  private fun habitCheck(reminderId: String, at: Instant) =
    Event(
      id = "event-$reminderId",
      occurredAt = at,
      type = EventType.HABIT_CHECK,
      source = EventSource.REMINDER,
      metadata = mapOf("reminder_id" to reminderId),
    )

  private suspend fun fireOf(target: Reminder, others: List<Reminder>, events: List<Event>) =
    handleReminderFire(
      reminders = FakeReminderRepository(listOf(target) + others),
      logs = logs,
      events = FakeEventRepository(events),
      notifier = notifier,
      scheduler = scheduler,
      reminderId = target.id,
      scheduledAt = scheduledAt,
      now = firedAt,
    )

  @Test
  fun `registrar um lembrete de remedio nao zera a contagem de ignorados do outro`() = runTest {
    val medA = medicine("med-a")
    val medB = medicine("med-b")
    val registeredA = habitCheck("med-a", Instant.parse("2026-10-06T20:00:00Z"))

    fireOf(medB, listOf(medA), listOf(registeredA))

    assertEquals(listOf<Instant?>(null), logs.registeredAtSeen)
  }

  @Test
  fun `o lembrete de remedio conta a partir do proprio registro`() = runTest {
    val medA = medicine("med-a")
    val medB = medicine("med-b")
    val registeredA = Instant.parse("2026-10-06T19:00:00Z")
    val events = listOf(habitCheck("med-a", registeredA), habitCheck("med-b", Instant.parse("2026-10-06T20:00:00Z")))

    fireOf(medA, listOf(medB), events)

    assertEquals(listOf<Instant?>(registeredA), logs.registeredAtSeen)
  }

  @Test
  fun `a agua continua contando pelo tipo, entao o copo manual tambem levanta a pausa`() = runTest {
    val cup = Instant.parse("2026-10-06T20:30:00Z")
    val manualCup = Event(id = "cup", occurredAt = cup, type = EventType.WATER, source = EventSource.MANUAL)

    fireOf(reminder, emptyList(), listOf(manualCup))

    assertEquals(listOf<Instant?>(cup), logs.registeredAtSeen)
  }

  @Test
  fun `lembrete sem nenhum evento conta como nunca registrado`() = runTest {
    fireOf(medicine("med-a"), emptyList(), emptyList())

    assertNull(logs.registeredAtSeen.single())
  }

  @Test
  fun `o botao de um lembrete que nao e agua grava o reminder_id e nao grava o copo padrao`() {
    val event = reminderActionEvent(medicine("med-a"), "event-1", firedAt)

    assertEquals(EventType.HABIT_CHECK, event.type)
    assertEquals(mapOf("reminder_id" to "med-a"), event.metadata)
    assertNull(event.quantity)
    assertNull(event.unit)
  }

  @Test
  fun `o botao do lembrete de agua grava o passo configurado e nao leva reminder_id`() {
    val event = reminderActionEvent(reminder, "event-1", firedAt)

    assertEquals(EventType.WATER, event.type)
    assertEquals(500.0, event.quantity!!, 0.0)
    assertEquals("ml", event.unit)
    assertEquals(emptyMap<String, String>(), event.metadata)
  }
}
