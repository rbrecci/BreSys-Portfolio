package com.saker.bresys.core.hydration

import com.saker.bresys.core.data.APP_ZONE
import java.time.Instant
import java.time.LocalDate
import kotlin.math.ceil

data class WaterGoalWeather(
  val cityId: Long,
  val day: LocalDate,
  val maxCelsius: Double?,
  val unit: String,
)

enum class WaterGoalReason { DISABLED, NO_CITY, OFFLINE, NO_CURRENT_WEATHER, INVALID_BASE, ADAPTIVE }

data class WaterGoal(
  val baseMl: Double?,
  val weightAdjustmentMl: Double,
  val heatAdjustmentMl: Double,
  val effectiveMl: Double?,
  val reason: WaterGoalReason,
)

fun calculateWaterGoal(
  baseMl: Double?,
  adaptiveEnabled: Boolean,
  lastWeightKg: Double?,
  cityId: Long?,
  isOnline: Boolean,
  weather: WaterGoalWeather?,
  lastUpdateFailed: Boolean,
  now: Instant,
): WaterGoal {
  if (baseMl == null || !baseMl.isFinite() || baseMl <= 0) {
    return WaterGoal(baseMl, 0.0, 0.0, null, WaterGoalReason.INVALID_BASE)
  }
  val maximum = weather?.maxCelsius
  val reason = when {
    !adaptiveEnabled -> WaterGoalReason.DISABLED
    cityId == null -> WaterGoalReason.NO_CITY
    !isOnline -> WaterGoalReason.OFFLINE
    lastUpdateFailed || weather == null || weather.cityId != cityId ||
      weather.day != now.atZone(APP_ZONE).toLocalDate() || weather.unit != "°C" ||
      maximum == null || !maximum.isFinite() -> WaterGoalReason.NO_CURRENT_WEATHER
    else -> WaterGoalReason.ADAPTIVE
  }
  if (reason != WaterGoalReason.ADAPTIVE) {
    return WaterGoal(baseMl, 0.0, 0.0, baseMl, reason)
  }
  val weightTarget = lastWeightKg?.takeIf { it.isFinite() && it > 0 }?.let { 35 * it } ?: baseMl
  val weightAdjustment = maxOf(0.0, weightTarget - baseMl)
  val heatAdjustment = when {
    maximum!! >= 35 -> 500.0
    maximum >= 30 -> 250.0
    else -> 0.0
  }
  val effective = ceil((baseMl + weightAdjustment + heatAdjustment) / 50) * 50
  return WaterGoal(baseMl, weightAdjustment, heatAdjustment, effective, WaterGoalReason.ADAPTIVE)
}
