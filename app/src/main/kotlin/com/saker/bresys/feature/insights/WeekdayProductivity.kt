package com.saker.bresys.feature.insights

import com.saker.bresys.core.data.GithubDay
import java.time.DayOfWeek
import java.time.LocalDate

data class WeekdayStat(val dayOfWeek: DayOfWeek, val samples: Int, val average: Double, val activeShare: Double)

sealed interface WeekdayProductivity {
  data class Insufficient(val daysAvailable: Int, val daysNeeded: Int) : WeekdayProductivity

  data class Ready(val stats: List<WeekdayStat>, val best: List<DayOfWeek>) : WeekdayProductivity
}

private const val WINDOW_DAYS = 364L
private const val MIN_DAYS = 56
private const val TIE_EPSILON = 1e-9

fun weekdayProductivity(days: List<GithubDay>, today: LocalDate): WeekdayProductivity {
  val windowStart = today.minusDays(WINDOW_DAYS)
  val inWindow = days.filter { !it.day.isBefore(windowStart) && it.day.isBefore(today) }
  val daysAvailable = inWindow.map { it.day }.distinct().size
  if (daysAvailable < MIN_DAYS) return WeekdayProductivity.Insufficient(daysAvailable, MIN_DAYS)

  val byWeekday = inWindow.groupBy { it.day.dayOfWeek }
  val stats = DayOfWeek.entries.map { weekday ->
    val samples = byWeekday[weekday].orEmpty()
    WeekdayStat(
      dayOfWeek = weekday,
      samples = samples.size,
      average = if (samples.isEmpty()) 0.0 else samples.sumOf { it.count }.toDouble() / samples.size,
      activeShare = if (samples.isEmpty()) 0.0 else samples.count { it.count > 0 }.toDouble() / samples.size,
    )
  }
  val top = stats.filter { it.samples > 0 }.maxOf { it.average }
  val best = if (top <= 0.0) emptyList() else stats.filter { it.samples > 0 && top - it.average < TIE_EPSILON }.map { it.dayOfWeek }
  return WeekdayProductivity.Ready(stats, best)
}
