package com.saker.bresys.feature.insights

import com.saker.bresys.core.data.GithubDay
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import java.time.LocalDate
import java.time.ZoneId

data class SleepGroup(val nights: Int, val averageContributions: Double, val averageHours: Double)

sealed interface SleepVsContributions {
  data class Insufficient(val pairedNights: Int, val needed: Int) : SleepVsContributions

  data class NoContrast(val pairedNights: Int) : SleepVsContributions

  data class Ready(
    val medianHours: Double,
    val lessSleep: SleepGroup,
    val moreSleep: SleepGroup,
    val pairedNights: Int,
  ) : SleepVsContributions
}

fun sleepVsContributions(
  sleep: List<Event>,
  days: List<GithubDay>,
  zone: ZoneId,
  today: LocalDate,
): SleepVsContributions {
  val contributionsByDay = days.associate { it.day to it.count }
  val nights = sleep
    .filter { it.type == EventType.SLEEP && it.status == EventStatus.CONFIRMED && (it.quantity ?: 0.0) > 0.0 }
    .groupBy { it.occurredAt.atZone(zone).toLocalDate() }
    .filterKeys { it.isBefore(today) && it in contributionsByDay }
    .map { (day, events) -> Night(events.sumOf { it.quantity ?: 0.0 }, contributionsByDay.getValue(day)) }
  if (nights.size < MIN_NIGHTS) return SleepVsContributions.Insufficient(nights.size, MIN_NIGHTS)

  val sortedHours = nights.map { it.hours }.sorted()
  val middle = sortedHours.size / 2
  val median =
    if (sortedHours.size % 2 == 1) sortedHours[middle] else (sortedHours[middle - 1] + sortedHours[middle]) / 2
  val (less, more) = nights.partition { it.hours <= median }
  if (less.size < MIN_GROUP || more.size < MIN_GROUP) return SleepVsContributions.NoContrast(nights.size)

  return SleepVsContributions.Ready(median, less.toGroup(), more.toGroup(), nights.size)
}

private const val MIN_NIGHTS = 14
private const val MIN_GROUP = 5

private class Night(val hours: Double, val contributions: Int)

private fun List<Night>.toGroup() =
  SleepGroup(size, sumOf { it.contributions }.toDouble() / size, sumOf { it.hours } / size)
