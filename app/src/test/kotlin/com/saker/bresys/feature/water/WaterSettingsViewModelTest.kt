package com.saker.bresys.feature.water

import androidx.lifecycle.ViewModelStore
import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.data.Reminder
import com.saker.bresys.core.data.ReminderKind
import com.saker.bresys.core.data.ReminderSchedule
import com.saker.bresys.core.data.SilentWindow
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.hydration.WaterGoalRepository
import com.saker.bresys.core.hydration.WaterGoalReason
import com.saker.bresys.core.weather.WeatherCache
import com.saker.bresys.core.weather.WeatherCity
import com.saker.bresys.core.weather.WeatherPreferences
import com.saker.bresys.core.weather.WeatherRepository
import com.saker.bresys.feature.FakeEventRepository
import com.saker.bresys.feature.FakeReminderRepository
import com.saker.bresys.feature.RecordingNotifier
import com.saker.bresys.feature.RecordingScheduler
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WaterSettingsViewModelTest {
  private val stores = mutableListOf<ViewModelStore>()
  private val now = Instant.parse("2026-10-20T15:00:00Z")
  private val today = LocalDate.of(2026, 10, 20)
  private val city = WeatherCity(10, "São Carlos", "São Paulo", "Brasil", -22.01, -47.89, APP_ZONE.id)
  private val cache = WeatherCache(city.id, today, 32.0, now)


  @Before
  fun setUp() {
    Dispatchers.setMain(UnconfinedTestDispatcher())
  }

  @After
  fun tearDown() {
    stores.forEach { it.clear() }
    Dispatchers.resetMain()
  }

  @Test
  fun `salvar grava o lembrete e reagenda`() = runTest {
    val reminders = FakeReminderRepository()
    val scheduler = RecordingScheduler()
    val notifier = RecordingNotifier()
    val viewModel = fixture(reminders = reminders, scheduler = scheduler, notifier = notifier).viewModel
    runCurrent()

    viewModel.setEveryMinutes(45)
    viewModel.setFrom(LocalTime.of(7, 30))
    viewModel.setTo(LocalTime.of(23, 0))
    viewModel.setVibration(VibrationPreset.ONE_LONG)
    viewModel.setCupSize(300.0)
    viewModel.setDailyTarget(2_400.0)
    viewModel.setEscalate(true)
    viewModel.setSkipAfterIgnored(2)
    viewModel.addSilentWindow(SilentWindow(LocalTime.of(23, 30), LocalTime.of(6, 30)))
    viewModel.save()
    runCurrent()

    val saved = reminders.reminders.value.single()
    assertEquals(WaterSettingsViewModel.WATER_REMINDER_ID, saved.id)
    assertEquals(ReminderKind.WATER, saved.kind)
    assertEquals(45, saved.schedule.everyMinutes)
    assertEquals(LocalTime.of(7, 30), saved.schedule.from)
    assertEquals(LocalTime.of(23, 0), saved.schedule.to)
    assertEquals(VibrationPreset.ONE_LONG.pattern, saved.vibrationPattern)
    assertEquals("water_one_long", saved.channelId)
    assertEquals(300.0, saved.stepQuantity, 0.001)
    assertEquals("ml", saved.stepUnit)
    assertEquals(2_400.0, saved.dailyTarget!!, 0.001)
    assertTrue(saved.escalate)
    assertEquals(2, saved.skipAfterIgnored)
    assertEquals(1, saved.silentWindows.size)
    assertEquals(listOf(saved), scheduler.scheduled)
    // O canal tem que nascer no salvar: o id dele muda com o padrao de vibracao.
    assertEquals(listOf(saved), notifier.channelsEnsured)
  }

  @Test
  fun `lembrete existente abre a tela com os valores gravados`() = runTest {
    val existing =
      Reminder(
        id = WaterSettingsViewModel.WATER_REMINDER_ID,
        name = "Agua",
        kind = ReminderKind.WATER,
        enabled = false,
        schedule = ReminderSchedule(everyMinutes = 90, from = LocalTime.of(9, 0), to = LocalTime.of(21, 0)),
        vibrationPattern = VibrationPreset.SOFT_PULSE.pattern,
        silentWindows = listOf(SilentWindow(LocalTime.of(22, 0), LocalTime.of(6, 0))),
        stepQuantity = 200.0,
        stepUnit = "ml",
        dailyTarget = 1_800.0,
      )
    val viewModel = fixture(reminders = FakeReminderRepository(listOf(existing))).viewModel
    runCurrent()

    val state = viewModel.uiState.value
    assertEquals(false, state.enabled)
    assertEquals(90, state.everyMinutes)
    assertEquals(VibrationPreset.SOFT_PULSE, state.vibration)
    assertEquals(200.0, state.cupSizeMl, 0.001)
    assertEquals(1_800.0, state.dailyTargetMl, 0.001)
    assertEquals(1, state.silentWindows.size)
  }

  @Test
  fun `remover janela de silencio tira so a escolhida`() = runTest {
    val viewModel = fixture().viewModel
    runCurrent()

    viewModel.addSilentWindow(SilentWindow(LocalTime.of(13, 0), LocalTime.of(14, 0)))
    viewModel.addSilentWindow(SilentWindow(LocalTime.of(23, 0), LocalTime.of(7, 0)))
    viewModel.removeSilentWindow(0)

    assertEquals(
      listOf(SilentWindow(LocalTime.of(23, 0), LocalTime.of(7, 0))),
      viewModel.uiState.value.silentWindows,
    )
  }

  @Test
  fun `intervalo fora da faixa util e limitado`() = runTest {
    val viewModel = fixture().viewModel
    runCurrent()

    viewModel.setEveryMinutes(1)
    assertEquals(5, viewModel.uiState.value.everyMinutes)

    viewModel.setEveryMinutes(9_999)
    assertEquals(480, viewModel.uiState.value.everyMinutes)
  }

  @Test
  fun `relogio fixo permite esvaziar fila sem avancar dias indefinidamente`() = runTest {
    val fixture = fixture(preferences = WeatherPreferences(city, cache))
    runCurrent()
    assertEquals(WaterGoalReason.ADAPTIVE, fixture.viewModel.uiState.value.hydration!!.goal.reason)
    val currentTime = testScheduler.currentTime

    advanceUntilIdle()

    assertEquals(currentTime, testScheduler.currentTime)
    assertEquals(2700.0, fixture.viewModel.uiState.value.hydration!!.goal.effectiveMl!!, 0.0)
    fixture.viewModel.setEveryMinutes(45)
    fixture.viewModel.save()
    runCurrent()
    assertEquals(45, fixture.reminders.reminders.value.single().schedule.everyMinutes)
  }

  @Test
  fun `relogio virtual invalida clima na virada com tela aberta`() = runTest {
    val clock = object : Clock() {
      override fun instant(): Instant = now.plusMillis(testScheduler.currentTime)
      override fun getZone(): ZoneId = APP_ZONE
      override fun withZone(zone: ZoneId): Clock = Clock.fixed(instant(), zone)
    }
    val fixture = fixture(preferences = WeatherPreferences(city, cache), clock = clock)
    runCurrent()
    assertEquals(WaterGoalReason.ADAPTIVE, fixture.viewModel.uiState.value.hydration!!.goal.reason)

    advanceTimeBy(12 * 60 * 60 * 1000L)
    runCurrent()

    val hydration = fixture.viewModel.uiState.value.hydration!!
    assertEquals(WaterGoalReason.NO_CURRENT_WEATHER, hydration.goal.reason)
    assertEquals(2000.0, hydration.goal.effectiveMl!!, 0.0)
    assertFalse(hydration.weather.validForCalculation)
    assertEquals(cache, hydration.weather.cache)
    assertEquals(0, fixture.fetches)
    val currentTime = testScheduler.currentTime
    advanceUntilIdle()
    assertEquals(currentTime, testScheduler.currentTime)
  }

  @Test
  fun `abrir mostra dados locais enquanto atualiza e salvar preserva a base`() = runTest {
    val response = CompletableDeferred<Double>()
    val fixture = fixture(preferences = WeatherPreferences(city), fetch = { _, _ -> response.await() })
    runCurrent()
    assertEquals(2000.0, fixture.viewModel.uiState.value.dailyTargetMl, 0.0)
    assertEquals(city, fixture.viewModel.uiState.value.hydration?.weather?.city)
    assertTrue(fixture.viewModel.uiState.value.hydration!!.weather.loading)

    response.complete(32.0)
    runCurrent()
    assertEquals(2700.0, fixture.viewModel.uiState.value.hydration!!.goal.effectiveMl!!, 0.0)
    fixture.viewModel.save()
    runCurrent()
    assertEquals(2000.0, fixture.reminders.reminders.value.single().dailyTarget!!, 0.0)
    assertTrue(fixture.viewModel.uiState.value.saved)
  }

  @Test
  fun `preferencias sobrevivem reabertura e desligar conserva cidade e cache`() = runTest {
    val fixture = fixture(preferences = WeatherPreferences(city, cache, false))
    runCurrent()
    assertFalse(fixture.viewModel.uiState.value.hydration!!.adaptiveEnabled)
    assertEquals(0, fixture.fetches)
    fixture.viewModel.setAdaptiveEnabled(true)
    runCurrent()
    assertTrue(fixture.preferences.value.adaptiveEnabled)
    assertEquals(WaterGoalReason.ADAPTIVE, fixture.viewModel.uiState.value.hydration!!.goal.reason)
    fixture.viewModel.setAdaptiveEnabled(false)
    runCurrent()
    assertFalse(fixture.preferences.value.adaptiveEnabled)
    assertEquals(city, fixture.preferences.value.city)
    assertEquals(cache, fixture.preferences.value.cache)
    assertEquals(0, fixture.fetches)
  }

  @Test
  fun `buscar exige botao e selecao explicita e remover limpa cidade e cache`() = runTest {
    val fixture = fixture(search = { listOf(city, city.copy(id = 20, admin1 = null)) })
    runCurrent()
    fixture.viewModel.setCityQuery(" São Carlos ")
    assertEquals(0, fixture.searches)
    fixture.viewModel.searchCities()
    runCurrent()
    assertEquals(2, fixture.viewModel.uiState.value.citySearch.results.size)
    assertNull(fixture.preferences.value.city)
    fixture.viewModel.selectCity(fixture.viewModel.uiState.value.citySearch.results[1])
    runCurrent()
    assertEquals(20L, fixture.preferences.value.city!!.id)
    assertEquals(1, fixture.fetches)
    fixture.viewModel.removeCity()
    runCurrent()
    assertNull(fixture.preferences.value.city)
    assertNull(fixture.preferences.value.cache)
    assertEquals(WaterGoalReason.NO_CITY, fixture.viewModel.uiState.value.hydration!!.goal.reason)
  }

  @Test
  fun `busca curta vazia ou falha nao apaga cidade escolhida`() = runTest {
    var fail = false
    val fixture = fixture(preferences = WeatherPreferences(city, cache), search = {
      if (fail) throw IOException("falha")
      emptyList()
    })
    runCurrent()
    fixture.viewModel.setCityQuery(" a ")
    fixture.viewModel.searchCities()
    runCurrent()
    assertEquals(0, fixture.searches)
    fixture.viewModel.setCityQuery("Cidade ausente")
    fixture.viewModel.searchCities()
    runCurrent()
    assertTrue(fixture.viewModel.uiState.value.citySearch.results.isEmpty())
    assertEquals(city, fixture.preferences.value.city)
    fail = true
    fixture.viewModel.searchCities()
    runCurrent()
    assertTrue(fixture.viewModel.uiState.value.citySearch.error != null)
    assertEquals(city, fixture.preferences.value.city)
  }

  @Test
  fun `resposta antiga nao substitui busca mais nova`() = runTest {
    val old = CompletableDeferred<List<WeatherCity>>()
    val fixture = fixture(search = { query -> if (query == "Antiga") old.await() else listOf(city) })
    runCurrent()
    fixture.viewModel.setCityQuery("Antiga")
    fixture.viewModel.searchCities()
    runCurrent()
    fixture.viewModel.setCityQuery("Nova")
    fixture.viewModel.searchCities()
    runCurrent()
    old.complete(listOf(city.copy(id = 99)))
    runCurrent()
    assertEquals("Nova", fixture.viewModel.uiState.value.citySearch.query)
    assertEquals(listOf(city), fixture.viewModel.uiState.value.citySearch.results)
  }

  @Test
  fun `selecionar offline ou com ajuste desligado nao consulta clima`() = runTest {
    val fixture = fixture(preferences = WeatherPreferences(adaptiveEnabled = false))
    runCurrent()
    fixture.viewModel.selectCity(city)
    runCurrent()
    assertEquals(0, fixture.fetches)
    fixture.online.value = false
    fixture.viewModel.setAdaptiveEnabled(true)
    runCurrent()
    assertEquals(0, fixture.fetches)
    assertEquals(WaterGoalReason.OFFLINE, fixture.viewModel.uiState.value.hydration!!.goal.reason)
  }

  @Test
  fun `atualizar forca consulta e falha mantem cache com meta base`() = runTest {
    val fixture = fixture(preferences = WeatherPreferences(city, cache), fetch = { _, _ -> throw IOException("falha") })
    runCurrent()
    assertEquals(0, fixture.fetches)
    fixture.viewModel.refreshWeather()
    runCurrent()
    assertEquals(1, fixture.fetches)
    assertEquals(cache, fixture.viewModel.uiState.value.hydration!!.weather.cache)
    assertTrue(fixture.viewModel.uiState.value.hydration!!.weather.error != null)
    assertEquals(2000.0, fixture.viewModel.uiState.value.hydration!!.goal.effectiveMl!!, 0.0)
  }

  @Test
  fun `sem lembrete e base zero nao geram meta e restaurar atualiza formulario`() = runTest {
    val fixture = fixture(reminders = FakeReminderRepository(), preferences = WeatherPreferences(city, cache))
    runCurrent()
    assertNull(fixture.viewModel.uiState.value.hydration!!.goal.effectiveMl)
    fixture.reminders.upsert(waterReminder(0.0))
    runCurrent()
    assertEquals(0.0, fixture.viewModel.uiState.value.dailyTargetMl, 0.0)
    assertNull(fixture.viewModel.uiState.value.hydration!!.goal.effectiveMl)
    fixture.reminders.upsert(waterReminder(3000.0))
    runCurrent()
    assertEquals(3000.0, fixture.viewModel.uiState.value.dailyTargetMl, 0.0)
    assertEquals(3250.0, fixture.viewModel.uiState.value.hydration!!.goal.effectiveMl!!, 0.0)
  }

  private fun waterReminder(base: Double = 2000.0) = Reminder(
    id = WaterSettingsViewModel.WATER_REMINDER_ID,
    name = "Água",
    kind = ReminderKind.WATER,
    schedule = ReminderSchedule(everyMinutes = 60),
    dailyTarget = base,
  )

  private class Fixture(
    val viewModel: WaterSettingsViewModel,
    val reminders: FakeReminderRepository,
    val preferences: MutableStateFlow<WeatherPreferences>,
    val online: MutableStateFlow<Boolean>,
  ) {
    var fetches = 0
    var searches = 0
  }

  private fun TestScope.fixture(
    reminders: FakeReminderRepository = FakeReminderRepository(listOf(waterReminder())),
    scheduler: RecordingScheduler = RecordingScheduler(),
    notifier: RecordingNotifier = RecordingNotifier(),
    preferences: WeatherPreferences = WeatherPreferences(),
    fetch: suspend (WeatherCity, LocalDate) -> Double = { _, _ -> 32.0 },
    search: suspend (String) -> List<WeatherCity> = { emptyList() },
    clock: Clock = Clock.fixed(now, APP_ZONE),
  ): Fixture {
    val prefs = MutableStateFlow(preferences)
    val online = MutableStateFlow(true)
    var fetches = 0
    var searches = 0
    var fixture: Fixture? = null
    val weather = WeatherRepository(
      preferences = prefs,
      saveCity = { prefs.value = prefs.value.copy(city = it, cache = null) },
      saveCache = { value -> prefs.value = prefs.value.copy(cache = value); true },
      fetchWeather = { selected, day -> fetches++; fixture?.fetches = fetches; fetch(selected, day) },
      searchCities = { query -> searches++; fixture?.searches = searches; search(query) },
      connectivity = online,
      scope = backgroundScope,
      clock = clock,
    )
    val goals = WaterGoalRepository(
      events = FakeEventRepository(listOf(Event("weight", now.minusSeconds(864000), EventType.WEIGHT,
        EventSource.MANUAL, quantity = 70.0, unit = "kg"))),
      reminders = reminders,
      preferences = prefs,
      weather = weather.observe(),
      readWeather = weather::readSnapshot,
      clock = clock,
    )
    val viewModel = WaterSettingsViewModel(reminders, scheduler, notifier, goals, weather,
      saveAdaptiveEnabled = { prefs.value = prefs.value.copy(adaptiveEnabled = it) },
      scope = backgroundScope)
    stores += ViewModelStore().also { it.put("water", viewModel) }
    return Fixture(viewModel, reminders, prefs, online).also {
      fixture = it
      it.fetches = fetches
      it.searches = searches
    }
  }

}
