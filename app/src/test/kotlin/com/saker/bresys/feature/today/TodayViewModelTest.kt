package com.saker.bresys.feature.today

import com.saker.bresys.core.data.Reminder
import com.saker.bresys.core.data.ReminderKind
import com.saker.bresys.core.data.ReminderSchedule
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.hydration.WaterGoalReason
import com.saker.bresys.core.hydration.WaterGoalRepository
import com.saker.bresys.core.notify.CupRecorder
import com.saker.bresys.core.weather.WeatherCache
import com.saker.bresys.core.weather.WeatherCity
import com.saker.bresys.core.weather.WeatherPreferences
import com.saker.bresys.core.weather.WeatherRepository
import com.saker.bresys.core.weather.WeatherState
import com.saker.bresys.feature.FakeEventRepository
import com.saker.bresys.feature.FakeReminderLogRepository
import com.saker.bresys.feature.FakeReminderRepository
import com.saker.bresys.feature.FakeSyncQueue
import com.saker.bresys.feature.RecordingNotifier
import com.saker.bresys.feature.RecordingScheduler
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TodayViewModelTest {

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

  private val scheduler = RecordingScheduler()

  @Before
  fun setUp() {
    Dispatchers.setMain(UnconfinedTestDispatcher())
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  private fun TestScope.viewModel(
    events: FakeEventRepository,
    reminders: FakeReminderRepository = FakeReminderRepository(listOf(waterReminder)),
    syncQueue: FakeSyncQueue = FakeSyncQueue(),
    clock: Clock = this@TodayViewModelTest.clock,
    onTaskConfirmed: suspend (Event) -> Unit = {},
  ) =
    TodayViewModel(
      events,
      reminders,
      syncQueue,
      CupRecorder(events, reminders, FakeReminderLogRepository(), RecordingNotifier(), scheduler, clock),
      clock,
      zone,
      waterGoals = WaterGoalRepository(events, reminders, flowOf(WeatherPreferences()),
        flowOf(WeatherState()), { WeatherState() }, clock),
      refreshWeather = {},
      onTaskConfirmed = onTaskConfirmed,
      scope = backgroundScope,
    )

  private fun waterEvent(id: String, hourUtc: Int, quantity: Double = 250.0) =
    Event(
      id = id,
      occurredAt = Instant.parse("2026-10-05T%02d:00:00Z".format(hourUtc)),
      type = EventType.WATER,
      source = EventSource.MANUAL,
      title = "Copo",
      quantity = quantity,
      unit = "ml",
    )

  @Test
  fun `progresso e a soma do dia contra a meta do lembrete`() = runTest {
    val events =
      FakeEventRepository(
        listOf(waterEvent("a", 11), waterEvent("b", 12), waterEvent("c", 13)),
        zone,
      )
    val viewModel = viewModel(events)

    val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }
    runCurrent()

    val state = viewModel.uiState.value
    assertEquals(750.0, state.waterTotal, 0.001)
    assertEquals(2_000.0, state.waterTarget!!, 0.001)
    assertEquals(0.375f, state.waterFraction, 0.001f)
    assertEquals(1_250.0, state.waterRemaining, 0.001)
    job.cancel()
  }

  @Test
  fun `fracao nao passa de um quando a meta e superada`() = runTest {
    val events = FakeEventRepository(List(12) { waterEvent("e$it", 11) }, zone)
    val viewModel = viewModel(events)

    val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }
    runCurrent()

    assertEquals(1f, viewModel.uiState.value.waterFraction, 0.001f)
    assertEquals(0.0, viewModel.uiState.value.waterRemaining, 0.001)
    job.cancel()
  }

  @Test
  fun `pendencia do dia aparece separada da contagem por tipo`() = runTest {
    val pending =
      Event(
        id = "p1",
        occurredAt = Instant.parse("2026-10-05T14:00:00Z"),
        type = EventType.EXPENSE,
        source = EventSource.VOICE,
        title = "Padaria",
        amountCents = 1_250,
        status = EventStatus.PENDING,
      )
    val events = FakeEventRepository(listOf(waterEvent("a", 11), waterEvent("b", 12), pending), zone)
    val viewModel = viewModel(events)

    val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }
    runCurrent()

    val state = viewModel.uiState.value
    assertEquals(listOf("p1"), state.pending.map { it.id })
    assertEquals(listOf(TypeCount(EventType.WATER, 2)), state.countsByType)
    job.cancel()
  }

  @Test
  fun `confirmar tira o evento da lista de pendencia`() = runTest {
    val pending =
      Event(
        id = "p1",
        occurredAt = Instant.parse("2026-10-05T14:00:00Z"),
        type = EventType.NOTE,
        source = EventSource.VOICE,
        title = "Ideia",
        status = EventStatus.PENDING,
      )
    val events = FakeEventRepository(listOf(pending), zone)
    val viewModel = viewModel(events)

    val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }
    runCurrent()
    viewModel.confirm("p1")
    runCurrent()

    assertTrue(viewModel.uiState.value.pending.isEmpty())
    assertEquals(listOf(TypeCount(EventType.NOTE, 1)), viewModel.uiState.value.countsByType)
    job.cancel()
  }

  private fun pendingTask(id: String = "t1", type: EventType = EventType.TASK) =
    Event(
      id = id,
      occurredAt = Instant.parse("2026-10-05T14:00:00Z"),
      type = type,
      source = EventSource.VOICE,
      title = "Ligar para o dentista",
      status = EventStatus.PENDING,
    )

  @Test
  fun `confirmar tarefa chama o gancho antes de confirmar o evento`() = runTest {
    val events = FakeEventRepository(listOf(pendingTask()), zone)
    val seen = mutableListOf<Pair<String, EventStatus?>>()
    val viewModel =
      viewModel(events, onTaskConfirmed = { seen += it.id to events.byId(it.id)?.status })

    val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }
    runCurrent()
    viewModel.confirm("t1")
    runCurrent()

    assertEquals(listOf("t1" to EventStatus.PENDING), seen)
    assertEquals(EventStatus.CONFIRMED, events.byId("t1")!!.status)
    job.cancel()
  }

  @Test
  fun `descartar tarefa pendente nao chama o gancho`() = runTest {
    val events = FakeEventRepository(listOf(pendingTask()), zone)
    var calls = 0
    val viewModel = viewModel(events, onTaskConfirmed = { calls++ })

    val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }
    runCurrent()
    viewModel.dismiss("t1")
    runCurrent()

    assertEquals(0, calls)
    assertEquals(EventStatus.DISMISSED, events.byId("t1")!!.status)
    job.cancel()
  }

  @Test
  fun `registrar copo grava o tamanho configurado e soma no progresso`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val viewModel = viewModel(events)

    val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }
    runCurrent()
    viewModel.recordCup()
    runCurrent()

    val recorded = events.events.value.single()
    assertEquals(EventType.WATER, recorded.type)
    assertEquals(EventSource.MANUAL, recorded.source)
    assertEquals(EventStatus.CONFIRMED, recorded.status)
    assertEquals(250.0, recorded.quantity!!, 0.001)
    assertEquals("ml", recorded.unit)
    assertEquals(250.0, viewModel.uiState.value.waterTotal, 0.001)
    job.cancel()
  }

  @Test
  fun `sem lembrete de agua nao existe meta e o copo cai no padrao`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val viewModel = viewModel(events, FakeReminderRepository())

    val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }
    runCurrent()

    assertEquals(null, viewModel.uiState.value.waterTarget)
    assertEquals(0f, viewModel.uiState.value.waterFraction, 0.001f)
    job.cancel()
  }

  /**
   * O lembrete pausado por ignorados nao tem disparo nem notificacao, entao nenhum
   * dos caminhos que rearmam o alarme roda. Sem isto o registro levanta a contagem
   * e o lembrete continua mudo para sempre.
   */
  @Test
  fun `registrar copo rearma o lembrete de agua`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val viewModel = viewModel(events)

    val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }
    runCurrent()
    viewModel.recordCup()
    runCurrent()

    assertEquals(listOf(waterReminder), scheduler.scheduled)
    job.cancel()
  }

  @Test
  fun `fila de sincronizacao pendente chega ao estado`() = runTest {
    val viewModel =
      viewModel(FakeEventRepository(emptyList(), zone), syncQueue = FakeSyncQueue(pending = 4))

    val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }
    runCurrent()

    assertEquals(4, viewModel.uiState.value.syncPending)
    job.cancel()
  }

  @Test
  fun `voltar a tela depois da meia noite mostra o dia novo sem recriar o viewmodel`() = runTest {
    // 02:59Z de 06/10 ainda sao 23:59 de 05/10 em Sao Paulo.
    val clock = MutableClock(Instant.parse("2026-10-06T02:59:00Z"), zone)
    val events = FakeEventRepository(listOf(waterEvent("ontem", 15)), zone)
    val viewModel = viewModel(events, clock = clock)

    val evening = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }
    runCurrent()
    assertEquals(LocalDate.of(2026, 10, 5), viewModel.uiState.value.date)
    assertEquals(250.0, viewModel.uiState.value.waterTotal, 0.001)
    evening.cancel()
    advanceTimeBy(6_000)

    clock.current = Instant.parse("2026-10-06T11:00:00Z")
    val morning = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }
    runCurrent()

    assertEquals(LocalDate.of(2026, 10, 6), viewModel.uiState.value.date)
    assertEquals(0.0, viewModel.uiState.value.waterTotal, 0.001)
    morning.cancel()
  }

  @Test
  fun `meta efetiva reage a rede peso clima cidade e ativacao sem alterar o copo`() = runTest {
    val fixture = HydrationFixture(backgroundScope)
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { fixture.viewModel.uiState.collect {} }
    runCurrent()

    val adjusted = fixture.viewModel.uiState.value
    assertEquals(500.0, adjusted.waterTotal, 0.0)
    assertEquals(2700.0, adjusted.waterTarget!!, 0.0)
    assertEquals(2200.0, adjusted.waterRemaining, 0.0)
    assertEquals((500.0 / 2700.0).toFloat(), adjusted.waterFraction, 0.0001f)
    assertEquals(WaterGoalReason.ADAPTIVE, adjusted.waterGoalReason)
    assertEquals(250.0, adjusted.stepQuantity, 0.0)
    assertEquals(0, fixture.requests)

    fixture.online.value = false
    runCurrent()
    val offline = fixture.viewModel.uiState.value
    assertEquals(2000.0, offline.waterTarget!!, 0.0)
    assertEquals(1500.0, offline.waterRemaining, 0.0)
    assertEquals(0.25f, offline.waterFraction, 0.0f)
    assertEquals(WaterGoalReason.OFFLINE, offline.waterGoalReason)

    fixture.online.value = true
    fixture.events.update(fixture.weight.copy(quantity = 80.0))
    runCurrent()
    assertEquals(3050.0, fixture.viewModel.uiState.value.waterTarget!!, 0.0)
    fixture.preferences.value = fixture.preferences.value.copy(cache = fixture.cache.copy(maxCelsius = 35.0))
    runCurrent()
    assertEquals(3300.0, fixture.viewModel.uiState.value.waterTarget!!, 0.0)

    fixture.preferences.value = fixture.preferences.value.copy(adaptiveEnabled = false)
    runCurrent()
    assertEquals(2000.0, fixture.viewModel.uiState.value.waterTarget!!, 0.0)
    assertEquals(WaterGoalReason.DISABLED, fixture.viewModel.uiState.value.waterGoalReason)
    fixture.preferences.value = fixture.preferences.value.copy(adaptiveEnabled = true, city = null, cache = null)
    runCurrent()
    assertEquals(WaterGoalReason.NO_CITY, fixture.viewModel.uiState.value.waterGoalReason)
    assertEquals(2000.0, fixture.viewModel.uiState.value.waterTarget!!, 0.0)
    assertEquals(2000.0, fixture.reminders.reminders.value.single().dailyTarget!!, 0.0)
    assertEquals(0, fixture.requests)
  }

  @Test
  fun `meta zero nao apresenta meta nem divide por zero`() = runTest {
    val events = FakeEventRepository(listOf(waterEvent("cup", 11, 500.0)), zone)
    val viewModel = viewModel(events, FakeReminderRepository(listOf(waterReminder.copy(dailyTarget = 0.0))))
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }
    runCurrent()

    assertEquals(null, viewModel.uiState.value.waterTarget)
    assertEquals(0f, viewModel.uiState.value.waterFraction, 0.0f)
    assertEquals(0.0, viewModel.uiState.value.waterRemaining, 0.0)
    assertEquals(WaterGoalReason.INVALID_BASE, viewModel.uiState.value.waterGoalReason)
  }

  @Test
  fun `entrar no Hoje atualiza clima sem esperar para mostrar dados locais e permite nova entrada`() = runTest {
    val fixture = HydrationFixture(backgroundScope, cached = false)
    fixture.fetchGate = CompletableDeferred()
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { fixture.viewModel.uiState.collect {} }
    runCurrent()
    assertEquals(0, fixture.requests)
    fixture.viewModel.onEnter()
    runCurrent()

    assertEquals(1, fixture.requests)
    assertEquals(500.0, fixture.viewModel.uiState.value.waterTotal, 0.0)
    assertEquals(2000.0, fixture.viewModel.uiState.value.waterTarget!!, 0.0)
    fixture.fetchGate!!.complete(Unit)
    runCurrent()
    assertEquals(2700.0, fixture.viewModel.uiState.value.waterTarget!!, 0.0)

    fixture.preferences.value = fixture.preferences.value.copy(cache = null)
    fixture.viewModel.onEnter()
    runCurrent()
    assertEquals(2, fixture.requests)
  }

  @Test
  fun `entrar com ajuste desligado nao consulta clima e reler preferencia permite atualizar`() = runTest {
    val fixture = HydrationFixture(backgroundScope, adaptiveEnabled = false, cached = false)
    fixture.viewModel.onEnter()
    runCurrent()
    assertEquals(0, fixture.requests)

    fixture.preferences.value = fixture.preferences.value.copy(adaptiveEnabled = true)
    fixture.viewModel.onEnter()
    runCurrent()
    assertEquals(1, fixture.requests)
  }

  private inner class HydrationFixture(
    scope: CoroutineScope,
    adaptiveEnabled: Boolean = true,
    cached: Boolean = true,
  ) {
    val city = WeatherCity(10, "São Carlos", "São Paulo", "Brasil", -22.01, -47.89, zone.id)
    val cache = WeatherCache(city.id, LocalDate.now(clock), 32.0, now)
    val weight = Event("weight", now.minusSeconds(86400), EventType.WEIGHT, EventSource.MANUAL,
      quantity = 70.0, unit = "kg")
    val events = FakeEventRepository(listOf(waterEvent("cup", 11, 500.0), weight), zone)
    val reminders = FakeReminderRepository(listOf(waterReminder))
    val preferences = MutableStateFlow(WeatherPreferences(city, cache.takeIf { cached }, adaptiveEnabled))
    val online = MutableStateFlow(true)
    var requests = 0
    var fetchGate: CompletableDeferred<Unit>? = null
    val weather = WeatherRepository(
      preferences = preferences,
      saveCity = { error("Unexpected city write") },
      saveCache = { preferences.value = preferences.value.copy(cache = it); true },
      fetchWeather = { _, _ -> requests++; fetchGate?.await(); 32.0 },
      searchCities = { error("Unexpected city search") },
      connectivity = online,
      scope = scope,
      clock = clock,
    )
    val goals = WaterGoalRepository(events, reminders, preferences, weather.observe(), weather::readSnapshot, clock)
    val viewModel = TodayViewModel(
      events = events,
      reminders = reminders,
      syncQueue = FakeSyncQueue(),
      cupRecorder = CupRecorder(events, reminders, FakeReminderLogRepository(), RecordingNotifier(), scheduler, clock),
      clock = clock,
      zone = zone,
      waterGoals = goals,
      refreshWeather = { weather.refresh() },
      scope = scope,
    )
  }

  private class MutableClock(var current: Instant, private val currentZone: ZoneId) : Clock() {
    override fun instant(): Instant = current
    override fun getZone(): ZoneId = currentZone
    override fun withZone(zone: ZoneId): Clock = Clock.fixed(current, zone)
  }
}
