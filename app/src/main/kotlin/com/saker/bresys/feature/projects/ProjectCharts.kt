package com.saker.bresys.feature.projects

import com.saker.bresys.core.data.GithubCommitHour
import com.saker.bresys.core.data.GithubDay
import com.saker.bresys.core.data.GithubRepository
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

const val STOPPED_REPOSITORY_DAYS = 14L

data class StoppedRepository(
  val repository: GithubRepository,
  val daysSinceLastCommit: Long?,
  val isStopped: Boolean,
  val label: String,
)

data class HeatmapDay(val date: LocalDate, val count: Int, val level: Int)

data class Page<T>(val items: List<T>, val index: Int, val pageCount: Int)

/** O indice e encaixado no intervalo valido porque a lista pode encolher depois de um refresh. */
fun <T> paginate(items: List<T>, pageIndex: Int, pageSize: Int = 5): Page<T> {
  val pageCount = ((items.size + pageSize - 1) / pageSize).coerceAtLeast(1)
  val index = pageIndex.coerceIn(0, pageCount - 1)
  return Page(items.drop(index * pageSize).take(pageSize), index, pageCount)
}

fun localCommitHourCounts(commitHours: List<GithubCommitHour>, zone: ZoneId): List<Int> {
  val counts = MutableList(24) { 0 }
  commitHours.forEach { commitHour ->
    val localHour =
      commitHour.day
        .atTime(commitHour.hourUtc, 0)
        .toInstant(ZoneOffset.UTC)
        .atZone(zone)
        .hour
    counts[localHour] += commitHour.count
  }
  return counts
}

fun stoppedRepositories(repositories: List<GithubRepository>, now: Instant): List<StoppedRepository> =
  repositories
    .mapNotNull { repository ->
      val lastCommitAt = repository.lastCommitAt
      if (lastCommitAt == null) {
        StoppedRepository(repository, null, false, "Sem commits")
      } else {
        val days = Duration.between(lastCommitAt, now).toDays()
        if (days < STOPPED_REPOSITORY_DAYS) return@mapNotNull null
        StoppedRepository(repository, days, true, "Parado há $days dias")
      }
    }
    .sortedWith { first, second ->
      when {
        first.daysSinceLastCommit == null && second.daysSinceLastCommit == null -> 0
        first.daysSinceLastCommit == null -> 1
        second.daysSinceLastCommit == null -> -1
        else -> second.daysSinceLastCommit.compareTo(first.daysSinceLastCommit)
      }
    }

fun buildHeatmapGrid(days: List<GithubDay>): List<List<HeatmapDay?>> {
  if (days.isEmpty()) return emptyList()

  val countsByDate = days.associate { it.day to it.count }
  val firstDate = countsByDate.keys.minOrNull() ?: return emptyList()
  val lastDate = countsByDate.keys.maxOrNull() ?: return emptyList()
  val activeCounts = countsByDate.values.filter { it > 0 }.sorted()
  val quartileThresholds = if (activeCounts.isEmpty()) {
    emptyList()
  } else {
    (1..3).map { quartile -> activeCounts[activeCounts.size * quartile / 4] }
  }
  val startOffset = firstDate.dayOfWeek.value % 7
  val dayCount = (lastDate.toEpochDay() - firstDate.toEpochDay() + 1).toInt()
  val weekCount = (startOffset + dayCount + 6) / 7

  return List(weekCount) { week ->
    List(7) { weekday ->
      val date = firstDate.minusDays(startOffset.toLong()).plusDays((week * 7 + weekday).toLong())
      if (date.isBefore(firstDate) || date.isAfter(lastDate)) {
        null
      } else {
        val count = countsByDate[date] ?: 0
        HeatmapDay(date, count, intensityLevel(count, quartileThresholds))
      }
    }
  }
}

private fun intensityLevel(count: Int, quartileThresholds: List<Int>): Int {
  if (count <= 0 || quartileThresholds.isEmpty()) return 0
  return 1 + quartileThresholds.count { count > it }
}
