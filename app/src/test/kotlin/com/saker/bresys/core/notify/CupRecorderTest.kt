package com.saker.bresys.core.notify

import com.saker.bresys.core.data.Reminder
import com.saker.bresys.core.data.ReminderKind
import com.saker.bresys.core.data.ReminderLog
import com.saker.bresys.core.data.ReminderSchedule
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.hydration.WaterGoalRepository
import com.saker.bresys.core.weather.WeatherCache
import com.saker.bresys.core.weather.WeatherCity
import com.saker.bresys.core.weather.WeatherPreferences
import com.saker.bresys.core.weather.WeatherRepository
import com.saker.bresys.feature.FakeEventRepository
import com.saker.bresys.feature.FakeReminderLogRepository
import com.saker.bresys.feature.FakeReminderRepository
import com.saker.bresys.feature.RecordingNotifier
import com.saker.bresys.feature.RecordingScheduler
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import java.time.Duration
import org.junit.Test

class CupRecorderTest {

  private val zone = ZoneId.of("America/Sao_Paulo")
  private val now: Instant = Instant.parse("2026-10-05T15:00:00Z")
  private val clock: Clock = Clock.fixed(now, zone)

  private val waterReminder =
    Reminder(
      id = "water",
      name = "Agua",
      kind = ReminderKind.WATER,
      schedule = ReminderSchedule(everyMinutes = 60),
      stepQuantity = 250.0,
      stepUnit = "ml",
      dailyTarget = 2_000.0,
    )

  private val stretchReminder =
    Reminder(
      id = "stretch",
      name = "Alongar",
      kind = ReminderKind.STRETCH,
      schedule = ReminderSchedule(everyMinutes = 90),
    )

  private val events = FakeEventRepository(emptyList(), zone)
  private val notifier = RecordingNotifier()
  private val scheduler = RecordingScheduler()

  private fun recorder(
    reminders: List<Reminder> = listOf(waterReminder),
    logs: List<ReminderLog> = emptyList(),
  ): Pair<CupRecorder, FakeReminderLogRepository> {
    val logRepository = FakeReminderLogRepository(logs)
    val recorder =
      CupRecorder(events, FakeReminderRepository(reminders), logRepository, notifier, scheduler, clock)
    return recorder to logRepository
  }

  private fun openSlot(reminderId: String = "water") =
    ReminderLog(
      id = "slot-a",
      reminderId = reminderId,
      scheduledAt = Instant.parse("2026-10-05T14:00:00Z"),
      firedAt = Instant.parse("2026-10-05T14:00:05Z"),
    )

  @Test
  fun `grava o copo com a quantidade e a unidade do lembrete de agua`() = runTest {
    val (recorder, _) = recorder()

    val event = recorder.recordCup()

    assertEquals(listOf(event), events.events.value)
    assertEquals(EventType.WATER, event.type)
    assertEquals(EventSource.MANUAL, event.source)
    assertEquals(EventStatus.CONFIRMED, event.status)
    assertEquals("Copo de agua", event.title)
    assertEquals(250.0, event.quantity!!, 0.001)
    assertEquals("ml", event.unit)
    assertEquals(now, event.occurredAt)
  }

  @Test
  fun `sem lembrete de agua grava 500 ml e nao mexe em alarme nem em notificacao`() = runTest {
    val (recorder, logs) = recorder(reminders = listOf(stretchReminder))

    val event = recorder.recordCup()

    assertEquals(500.0, event.quantity!!, 0.001)
    assertEquals("ml", event.unit)
    assertTrue(scheduler.scheduled.isEmpty())
    assertTrue(notifier.cancelled.isEmpty())
    assertTrue(logs.logs.value.isEmpty())
  }

  @Test
  fun `com slot aberto o slot fica agido com o id do evento gravado`() = runTest {
    val (recorder, logs) = recorder(logs = listOf(openSlot()))

    val event = recorder.recordCup()

    val slot = logs.logs.value.single()
    assertEquals(now, slot.actedAt)
    assertEquals(event.id, slot.eventId)
  }

  @Test
  fun `sem slot aberto o copo e gravado do mesmo jeito`() = runTest {
    val (recorder, logs) = recorder()

    val event = recorder.recordCup()

    assertEquals(listOf(event.id), events.events.value.map { it.id })
    assertTrue(logs.logs.value.isEmpty())
  }

  @Test
  fun `slot de outro lembrete nao e reivindicado`() = runTest {
    val (recorder, logs) = recorder(logs = listOf(openSlot(reminderId = "stretch")))

    recorder.recordCup()

    assertEquals(null, logs.logs.value.single().actedAt)
  }

  @Test
  fun `cancela a notificacao do lembrete de agua`() = runTest {
    val (recorder, _) = recorder()

    recorder.recordCup()

    assertEquals(listOf("water"), notifier.cancelled)
  }

  /**
   * Pausado por ignorados o lembrete nao dispara nem notifica, entao nenhum dos outros
   * caminhos que chamam o agendador roda. Registrar levanta a contagem, mas so
   * reagendar rearma o alarme.
   */
  @Test
  fun `reagenda o lembrete de agua depois de gravar`() = runTest {
    val (recorder, _) = recorder()

    recorder.recordCup()

    assertEquals(listOf(waterReminder), scheduler.scheduled)
  }

  @Test
  fun `avisa quem escuta uma vez e so depois de o copo estar gravado`() = runTest {
    val seenAtCallback = mutableListOf<Int>()
    val recorder =
      CupRecorder(
        events,
        FakeReminderRepository(listOf(waterReminder)),
        FakeReminderLogRepository(emptyList()),
        notifier,
        scheduler,
        clock,
        onRecorded = { seenAtCallback += events.events.value.size },
      )

    recorder.recordCup()

    assertEquals(listOf(1), seenAtCallback)
  }

  @Test
  fun `usa o primeiro lembrete de agua mesmo com outros tipos cadastrados`() = runTest {
    val (recorder, _) = recorder(reminders = listOf(stretchReminder, waterReminder))

    recorder.recordCup()

    assertEquals(listOf(waterReminder), scheduler.scheduled)
    assertEquals(listOf("water"), notifier.cancelled)
  }

  @Test
  fun `progresso do dia soma so a agua confirmada de hoje contra a meta do lembrete`() = runTest {
    events.events.value =
      listOf(
        cup("a", "2026-10-05T11:00:00Z", 250.0),
        cup("b", "2026-10-05T12:00:00Z", 500.0),
        cup("ontem", "2026-10-04T12:00:00Z", 500.0),
        cup("pendente", "2026-10-05T13:00:00Z", 500.0, EventStatus.PENDING),
      )
    val (recorder, _) = recorder()

    val progress = recorder.todayProgress()

    assertEquals(CupProgress(total = 750.0, target = 2_000.0, unit = "ml"), progress)
  }

  @Test
  fun `progresso sem lembrete cai em ml e sem meta`() = runTest {
    val (recorder, _) = recorder(reminders = emptyList())

    assertEquals(CupProgress(total = 0.0, target = null, unit = "ml"), recorder.todayProgress())
  }

  @Test
  fun `progresso compartilha a meta adaptativa e volta para a base offline sem consultar rede`() = runTest {
    val fixture = GoalFixture(backgroundScope)

    val adaptive = fixture.recorder.todayProgress()

    assertEquals(CupProgress(500.0, 2700.0, "ml"), adaptive)
    assertEquals("500 de 2700 ml", adaptive.subtitle())
    assertEquals(18, progressPercent(adaptive.total, adaptive.target))

    fixture.online.value = false
    val offline = fixture.recorder.todayProgress()

    assertEquals(CupProgress(500.0, 2000.0, "ml"), offline)
    assertEquals("500 de 2000 ml", offline.subtitle())
    assertEquals(25, progressPercent(offline.total, offline.target))
    assertEquals(0, fixture.networkRequests)
  }

  @Test
  fun `progresso com provedor sem lembrete ou com base zero nao tem meta`() = runTest {
    val fixture = GoalFixture(backgroundScope)
    fixture.reminders.upsert(waterReminder.copy(dailyTarget = 0.0))

    assertEquals(CupProgress(500.0, null, "ml"), fixture.recorder.todayProgress())

    fixture.reminders.delete(waterReminder.id)

    assertEquals(CupProgress(500.0, null, "ml"), fixture.recorder.todayProgress())
    assertEquals(0, fixture.networkRequests)
  }

  @Test
  fun `progresso online sem cache usa a base sem consultar rede`() = runTest {
    val fixture = GoalFixture(backgroundScope, cached = false)

    assertEquals(CupProgress(500.0, 2000.0, "ml"), fixture.recorder.todayProgress())
    assertEquals(0, fixture.networkRequests)
  }

  @Test
  fun `gravar copo ou agua pronta nao consulta a meta efetiva`() = runTest {
    val recorder = CupRecorder(
      events, FakeReminderRepository(listOf(waterReminder)), FakeReminderLogRepository(),
      notifier, scheduler, clock, readWaterTarget = { error("Unexpected goal read") },
    )

    recorder.recordCup()
    recorder.recordWater(spokenWater(now))

    assertEquals(2, events.events.value.size)
    assertEquals(listOf(waterReminder, waterReminder), scheduler.scheduled)
  }

  private inner class GoalFixture(scope: CoroutineScope, cached: Boolean = true) {
    val reminders = FakeReminderRepository(listOf(waterReminder))
    val online = MutableStateFlow(true)
    var networkRequests = 0
    private val city = WeatherCity(10, "São Carlos", "São Paulo", "Brasil", -22.01, -47.89, zone.id)
    private val preferences = MutableStateFlow(WeatherPreferences(
      city, if (cached) WeatherCache(city.id, LocalDate.now(clock), 32.0, now.minusSeconds(60)) else null,
    ))
    private val weather = WeatherRepository(
      preferences = preferences,
      saveCity = { error("Unexpected city write") },
      saveCache = { error("Unexpected cache write") },
      fetchWeather = { _, _ -> networkRequests++; 32.0 },
      searchCities = { networkRequests++; emptyList() },
      connectivity = online,
      scope = scope,
      clock = clock,
    )
    private val goals = WaterGoalRepository(
      events, reminders, preferences, weather.observe(), weather::readSnapshot, clock,
    )
    val recorder = CupRecorder(
      events, reminders, FakeReminderLogRepository(), notifier, scheduler, clock,
      readWaterTarget = { goals.readSnapshot().goal.effectiveMl },
    )

    init {
      events.events.value = listOf(
        cup("water", now.toString(), 500.0),
        Event("weight", now.minusSeconds(60), EventType.WEIGHT, EventSource.MANUAL,
          quantity = 70.0, unit = "kg"),
      )
    }
  }

  @Test
  fun `subtitulo mostra total e meta`() {
    assertEquals("1000 de 2000 ml", CupProgress(1_000.0, 2_000.0, "ml").subtitle())
  }

  @Test
  fun `subtitulo sem meta mostra so o total`() {
    assertEquals("750 ml", CupProgress(750.0, null, "ml").subtitle())
  }

  @Test
  fun `subtitulo preserva fracao quando a quantidade nao e inteira`() {
    assertEquals("1.5 de 8 cup", CupProgress(1.5, 8.0, "cup").subtitle())
  }

  @Test
  fun `o evento gravado e o que o progresso soma`() = runTest {
    val (recorder, _) = recorder()

    recorder.recordCup()
    recorder.recordCup()

    assertEquals(500.0, recorder.todayProgress().total, 0.001)
  }

  private fun cup(id: String, at: String, quantity: Double, status: EventStatus = EventStatus.CONFIRMED) =
    Event(
      id = id,
      occurredAt = Instant.parse(at),
      type = EventType.WATER,
      source = EventSource.MANUAL,
      title = "Copo",
      quantity = quantity,
      unit = "ml",
      status = status,
    )

  private fun spokenWater(at: Instant) =
    Event(
      id = "spoken",
      occurredAt = at,
      type = EventType.WATER,
      source = EventSource.VOICE,
      quantity = 250.0,
      unit = "ml",
      status = EventStatus.CONFIRMED,
    )

  @Test
  fun `agua registrada fora do botao responde ao slot, cancela a notificacao e rearma o alarme`() = runTest {
    val (recorder, logs) = recorder(logs = listOf(openSlot()))

    recorder.recordWater(spokenWater(now))

    assertEquals(listOf("spoken"), events.events.value.map { it.id })
    assertEquals("spoken", logs.logs.value.single().eventId)
    assertEquals(listOf("water"), notifier.cancelled)
    assertEquals(listOf(waterReminder), scheduler.scheduled)
  }

  @Test
  fun `agua de antes do intervalo do lembrete rearma o alarme sem responder ao slot aberto`() = runTest {
    val (recorder, logs) = recorder(logs = listOf(openSlot()))

    recorder.recordWater(spokenWater(now.minus(Duration.ofDays(1))))

    assertEquals(null, logs.logs.value.single().actedAt)
    assertTrue(notifier.cancelled.isEmpty())
    assertEquals(listOf(waterReminder), scheduler.scheduled)
    assertEquals(1, events.events.value.size)
  }
}
