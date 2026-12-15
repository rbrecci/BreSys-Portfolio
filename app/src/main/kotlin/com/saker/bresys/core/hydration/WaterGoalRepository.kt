package com.saker.bresys.core.hydration

import com.saker.bresys.core.body.projectWeight
import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.data.EventRepository
import com.saker.bresys.core.data.Reminder
import com.saker.bresys.core.data.ReminderKind
import com.saker.bresys.core.data.ReminderRepository
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.events.TimelineFilter
import com.saker.bresys.core.weather.WeatherPreferences
import com.saker.bresys.core.weather.WeatherState
import java.time.Clock
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow

data class WaterGoalState(
  val goal: WaterGoal,
  val lastWeight: Event? = null,
  val adaptiveEnabled: Boolean = true,
  val weather: WeatherState = WeatherState(),
)

class WaterGoalRepository(
  events: EventRepository,
  reminders: ReminderRepository,
  private val preferences: Flow<WeatherPreferences>,
  private val weather: Flow<WeatherState>,
  private val readWeather: suspend () -> WeatherState,
  private val clock: Clock,
) {
  private val waterReminders = reminders.observeAll()
  private val weights = events.observeTimeline(
    TimelineFilter(types = setOf(EventType.WEIGHT), statuses = setOf(EventStatus.CONFIRMED)),
    limit = Int.MAX_VALUE,
  )

  fun observe(): Flow<WaterGoalState> = combine(
    waterReminders, weights, preferences, weather, dayChanges(),
  ) { reminders, events, prefs, currentWeather, _ ->
    project(reminders, events, prefs, currentWeather, clock.instant())
  }.distinctUntilChanged()

  suspend fun readSnapshot(): WaterGoalState = project(
    waterReminders.first(), weights.first(), preferences.first(), readWeather(), clock.instant(),
  )

  private fun project(
    reminders: List<Reminder>,
    events: List<Event>,
    prefs: WeatherPreferences,
    currentWeather: WeatherState,
    now: Instant,
  ): WaterGoalState {
    val lastWeight = projectWeight(events, now).latestWeight
    val cache = prefs.cache
    val selectedWeather = if (currentWeather.city?.id == prefs.city?.id) currentWeather else {
      WeatherState(online = currentWeather.online)
    }
    val weatherState = selectedWeather.copy(
      city = prefs.city,
      cache = cache,
      validForCalculation = selectedWeather.online && !selectedWeather.lastFailure && prefs.city != null &&
        cache != null && cache.cityId == prefs.city.id && cache.day == now.atZone(APP_ZONE).toLocalDate() &&
        cache.maxCelsius.isFinite(),
    )
    val goal = calculateWaterGoal(
      baseMl = reminders.firstOrNull { it.kind == ReminderKind.WATER }?.dailyTarget,
      adaptiveEnabled = prefs.adaptiveEnabled,
      lastWeightKg = lastWeight?.quantity,
      cityId = prefs.city?.id,
      isOnline = weatherState.online,
      weather = cache?.let { WaterGoalWeather(it.cityId, it.day, it.maxCelsius, "°C") },
      lastUpdateFailed = weatherState.lastFailure,
      now = now,
    )
    return WaterGoalState(goal, lastWeight, prefs.adaptiveEnabled, weatherState)
  }

  private fun dayChanges(): Flow<Unit> = flow {
    while (true) {
      emit(Unit)
      val now = clock.instant()
      val midnight = now.atZone(APP_ZONE).toLocalDate().plusDays(1).atStartOfDay(APP_ZONE).toInstant()
      delay(Duration.between(now, midnight).toMillis().coerceAtLeast(1))
    }
  }
}
