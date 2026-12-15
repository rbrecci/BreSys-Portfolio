package com.saker.bresys.core.hydration

import com.saker.bresys.core.data.EventRepository
import com.saker.bresys.core.data.Reminder
import com.saker.bresys.core.data.ReminderKind
import com.saker.bresys.core.data.ReminderSchedule
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.events.TimelineFilter
import com.saker.bresys.core.weather.WeatherCache
import com.saker.bresys.core.weather.WeatherCity
import com.saker.bresys.core.weather.WeatherPreferences
import com.saker.bresys.core.weather.WeatherRepository
import com.saker.bresys.core.weather.WeatherState
import com.saker.bresys.feature.FakeEventRepository
import com.saker.bresys.feature.FakeReminderRepository
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WaterGoalRepositoryTest {
  private val now = Instant.parse("2026-10-21T01:00:00Z")
  private val today = LocalDate.of(2026, 10, 20)
  private val city = WeatherCity(10, "São Carlos", "São Paulo", "Brasil", -22.01, -47.89, "America/Sao_Paulo")
  private val cache = WeatherCache(city.id, today, 32.0, now.minusSeconds(60))
  private val water = Reminder("water", "Água", ReminderKind.WATER, schedule = ReminderSchedule(), dailyTarget = 2000.0)
  private val weight = Event("weight", now.minusSeconds(30 * 86400L), EventType.WEIGHT, EventSource.MANUAL,
    quantity = 70.0, unit = "kg")

  @Test
  fun `old weight is queried without date or default limit and calculation never saves target`() = runTest {
    val fixture = Fixture()
    val state = fixture.repository.readSnapshot()

    assertEquals(setOf(EventType.WEIGHT), fixture.events.lastFilter!!.types)
    assertEquals(setOf(EventStatus.CONFIRMED), fixture.events.lastFilter!!.statuses)
    assertNull(fixture.events.lastFilter!!.from)
    assertNull(fixture.events.lastFilter!!.to)
    assertEquals(Int.MAX_VALUE, fixture.requestedLimit)
    assertEquals(weight, state.lastWeight)
    assertEquals(WaterGoal(2000.0, 450.0, 250.0, 2700.0, WaterGoalReason.ADAPTIVE), state.goal)
    assertEquals(water, fixture.reminders.reminders.value.single())
  }

  @Test
  fun `no reminder zero and absent base have no effective goal`() = runTest {
    val fixture = Fixture()
    for (target in listOf(0.0, null)) {
      fixture.reminders.upsert(water.copy(dailyTarget = target))
      assertEquals(WaterGoalReason.INVALID_BASE, fixture.repository.readSnapshot().goal.reason)
      assertNull(fixture.repository.readSnapshot().goal.effectiveMl)
    }
    fixture.reminders.delete(water.id)
    assertNull(fixture.repository.readSnapshot().goal.effectiveMl)
  }

  @Test
  fun `measurement pending dismissed invalid and future weights do not replace latest valid weight`() = runTest {
    val fixture = Fixture()
    fixture.events.events.value += listOf(
      weight.copy(id = "measurement", occurredAt = now, quantity = null, unit = null,
        metadata = mapOf("waist_cm" to "90")),
      weight.copy(id = "pending", occurredAt = now, quantity = 100.0, status = EventStatus.PENDING),
      weight.copy(id = "dismissed", occurredAt = now, quantity = 100.0, status = EventStatus.DISMISSED),
      weight.copy(id = "invalid", occurredAt = now, quantity = Double.NaN),
      weight.copy(id = "future", occurredAt = now.plusSeconds(3600), quantity = 100.0),
    )
    assertEquals(weight, fixture.repository.readSnapshot().lastWeight)
    fixture.events.delete(weight.id)
    assertNull(fixture.repository.readSnapshot().lastWeight)
    assertEquals(2250.0, fixture.repository.readSnapshot().goal.effectiveMl!!, 0.0)
  }

  @Test
  fun `observed weight correction dismissal and new base recalculate immediately`() = runTest {
    val fixture = Fixture()
    var state: WaterGoalState? = null
    backgroundScope.launch { fixture.repository.observe().collect { state = it } }
    runCurrent()
    assertEquals(2700.0, state!!.goal.effectiveMl!!, 0.0)
    fixture.events.update(weight.copy(quantity = 80.0))
    runCurrent()
    assertEquals(3050.0, state!!.goal.effectiveMl!!, 0.0)
    fixture.events.dismiss(weight.id)
    runCurrent()
    assertNull(state!!.lastWeight)
    assertEquals(2250.0, state!!.goal.effectiveMl!!, 0.0)
    fixture.reminders.upsert(water.copy(dailyTarget = 3000.0))
    runCurrent()
    assertEquals(3250.0, state!!.goal.effectiveMl!!, 0.0)
    assertEquals(3000.0, state!!.goal.baseMl!!, 0.0)
  }

  @Test
  fun `observed preferences connectivity city and refresh failure fall back to base`() = runTest {
    val fixture = Fixture()
    var state: WaterGoalState? = null
    backgroundScope.launch { fixture.repository.observe().collect { state = it } }
    runCurrent()
    fixture.weather.value = fixture.weather.value.copy(online = false)
    runCurrent()
    assertEquals(WaterGoalReason.OFFLINE, state!!.goal.reason)
    assertEquals(2000.0, state!!.goal.effectiveMl!!, 0.0)
    fixture.weather.value = fixture.weather.value.copy(online = true)
    runCurrent()
    assertEquals(WaterGoalReason.ADAPTIVE, state!!.goal.reason)
    fixture.weather.value = fixture.weather.value.copy(online = true, lastFailure = true)
    runCurrent()
    assertEquals(WaterGoalReason.NO_CURRENT_WEATHER, state!!.goal.reason)
    fixture.preferences.value = fixture.preferences.value.copy(adaptiveEnabled = false)
    runCurrent()
    assertEquals(WaterGoalReason.DISABLED, state!!.goal.reason)
    assertFalse(state!!.adaptiveEnabled)
    fixture.preferences.value = fixture.preferences.value.copy(adaptiveEnabled = true, city = null, cache = null)
    runCurrent()
    assertEquals(WaterGoalReason.NO_CITY, state!!.goal.reason)
    fixture.preferences.value = WeatherPreferences(city.copy(id = 20), cache)
    runCurrent()
    assertEquals(WaterGoalReason.NO_CURRENT_WEATHER, state!!.goal.reason)
  }

  @Test
  fun `snapshot and observation use weather locally without refresh or search`() = runTest {
    val fixture = Fixture()
    var requests = 0
    val weather = WeatherRepository(
      preferences = fixture.preferences,
      saveCity = { error("Unexpected preference write") },
      saveCache = { error("Unexpected preference write") },
      fetchWeather = { _, _ -> requests++; error("Unexpected HTTP") },
      searchCities = { requests++; error("Unexpected HTTP") },
      connectivity = MutableStateFlow(true),
      scope = backgroundScope,
      clock = fixture.clock,
    )
    val repository = WaterGoalRepository(fixture.events, fixture.reminders, fixture.preferences,
      weather.observe(), weather::readSnapshot, fixture.clock)
    assertEquals(WaterGoalReason.ADAPTIVE, repository.readSnapshot().goal.reason)
    assertEquals(WaterGoalReason.ADAPTIVE, repository.observe().first().goal.reason)
    assertEquals(0, requests)
  }

  @Test
  fun `midnight while observed invalidates cache in app zone without new input`() = runTest {
    val fixture = Fixture(MutableClock(Instant.parse("2026-10-21T02:59:59Z")))
    var state: WaterGoalState? = null
    backgroundScope.launch { fixture.repository.observe().collect { state = it } }
    runCurrent()
    assertEquals(WaterGoalReason.ADAPTIVE, state!!.goal.reason)
    fixture.clock.current = Instant.parse("2026-10-21T03:00:00Z")
    advanceTimeBy(1000)
    runCurrent()
    assertEquals(WaterGoalReason.NO_CURRENT_WEATHER, state!!.goal.reason)
    assertFalse(state!!.weather.validForCalculation)
    assertEquals(cache, state!!.weather.cache)
  }

  @Test
  fun `snapshot checks current clock and never accepts future or stale cache flag`() = runTest {
    val fixture = Fixture()
    assertEquals(WaterGoalReason.ADAPTIVE, fixture.repository.readSnapshot().goal.reason)
    fixture.clock.current = Instant.parse("2026-10-21T03:00:00Z")
    assertEquals(WaterGoalReason.NO_CURRENT_WEATHER, fixture.repository.readSnapshot().goal.reason)
    fixture.clock.current = now.minusSeconds(86400)
    assertEquals(WaterGoalReason.NO_CURRENT_WEATHER, fixture.repository.readSnapshot().goal.reason)
    assertFalse(fixture.repository.readSnapshot().weather.validForCalculation)
    fixture.clock.current = now
    assertEquals(WaterGoalReason.ADAPTIVE, fixture.repository.readSnapshot().goal.reason)
  }

  @Test
  fun `reopened provider reads saved disabled preference city and cache without requests`() = runTest {
    val fixture = Fixture()
    fixture.preferences.value = fixture.preferences.value.copy(adaptiveEnabled = false)
    val reopened = WaterGoalRepository(fixture.events, fixture.reminders, fixture.preferences, fixture.weather,
      { fixture.weather.value }, fixture.clock)
    val state = reopened.observe().first()
    assertEquals(WaterGoalReason.DISABLED, state.goal.reason)
    assertEquals(city, state.weather.city)
    assertEquals(cache, state.weather.cache)
    assertFalse(state.adaptiveEnabled)
    assertTrue(fixture.events.events.value.contains(weight))
  }

  private inner class Fixture(val clock: MutableClock = MutableClock(now)) {
    val events = FakeEventRepository(listOf(weight))
    val reminders = FakeReminderRepository(listOf(water))
    val preferences = MutableStateFlow(WeatherPreferences(city, cache))
    val weather = MutableStateFlow(WeatherState(city, cache, online = true, validForCalculation = true))
    var requestedLimit: Int? = null
    private val observedEvents = object : EventRepository by events {
      override fun observeTimeline(filter: TimelineFilter, limit: Int): Flow<List<Event>> {
        requestedLimit = limit
        return events.observeTimeline(filter, limit)
      }
    }
    val repository = WaterGoalRepository(observedEvents, reminders, preferences, weather, { weather.value }, clock)
  }

  private class MutableClock(var current: Instant) : Clock() {
    override fun instant(): Instant = current
    override fun getZone(): ZoneId = ZoneId.of("UTC")
    override fun withZone(zone: ZoneId): Clock = Clock.fixed(current, zone)
  }
}
