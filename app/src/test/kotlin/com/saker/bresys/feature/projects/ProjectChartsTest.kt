package com.saker.bresys.feature.projects

import com.saker.bresys.core.data.GithubCommitHour
import com.saker.bresys.core.data.GithubDay
import com.saker.bresys.core.data.GithubRepository
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectChartsTest {

  @Test
  fun convertsUtcCommitHoursToLocalHoursAcrossDateBoundary() {
    val counts = localCommitHourCounts(
      listOf(GithubCommitHour(LocalDate.parse("2026-10-12"), 2, 3)),
      ZoneId.of("America/Sao_Paulo"),
    )

    assertEquals(3, counts[23])
    assertEquals(24, counts.size)
  }

  @Test
  fun convertsUtcCommitHoursForHalfHourOffset() {
    val counts = localCommitHourCounts(
      listOf(GithubCommitHour(LocalDate.parse("2026-10-12"), 10, 2)),
      ZoneId.of("Asia/Kolkata"),
    )

    assertEquals(2, counts[15])
  }

  @Test
  fun emptyCommitHoursProduceTwentyFourZeroes() {
    assertEquals(List(24) { 0 }, localCommitHourCounts(emptyList(), ZoneId.of("UTC")))
  }

  @Test
  fun repositoryAtStoppedLimitIsIncludedAndRecentRepositoryIsExcluded() {
    val now = Instant.parse("2026-10-12T12:00:00Z")
    val repositories = listOf(
      repository("limit", now.minusSeconds(14 * 24 * 60 * 60L)),
      repository("recent", now.minusSeconds(13 * 24 * 60 * 60L)),
    )

    val result = stoppedRepositories(repositories, now)

    assertEquals(listOf("limit"), result.map { it.repository.nameWithOwner })
    assertTrue(result.single().isStopped)
    assertEquals("Parado há 14 dias", result.single().label)
  }

  @Test
  fun repositoriesWithoutCommitsAreLabeledAndSortedAfterStoppedRepositories() {
    val now = Instant.parse("2026-10-12T12:00:00Z")
    val repositories = listOf(
      repository("less-stale", now.minusSeconds(20 * 24 * 60 * 60L)),
      repository("never", null),
      repository("more-stale", now.minusSeconds(90 * 24 * 60 * 60L)),
    )

    val result = stoppedRepositories(repositories, now)

    assertEquals(listOf("more-stale", "less-stale", "never"), result.map { it.repository.nameWithOwner })
    assertEquals("Sem commits", result.last().label)
    assertFalse(result.last().isStopped)
  }

  @Test
  fun emptyHeatmapHasNoWeeks() {
    assertTrue(buildHeatmapGrid(emptyList()).isEmpty())
  }

  @Test
  fun heatmapAlignsFirstDateToSundayAndFillsMissingDaysWithZero() {
    val grid = buildHeatmapGrid(
      listOf(
        GithubDay(LocalDate.parse("2026-10-12"), 2),
        GithubDay(LocalDate.parse("2026-10-14"), 1),
      ),
    )

    assertEquals(1, grid.size)
    assertEquals(7, grid.single().size)
    assertEquals(LocalDate.parse("2026-10-12"), grid[0][1]?.date)
    assertEquals(0, grid[0][2]?.count)
    assertEquals(LocalDate.parse("2026-10-14"), grid[0][3]?.date)
  }

  @Test
  fun heatmapKeepsEqualActiveDaysAtOneIntensityLevel() {
    val grid = buildHeatmapGrid(
      listOf(
        GithubDay(LocalDate.parse("2026-10-12"), 4),
        GithubDay(LocalDate.parse("2026-10-13"), 4),
        GithubDay(LocalDate.parse("2026-10-14"), 4),
      ),
    )
    val activeLevels = grid.flatten().filterNotNull().filter { it.count > 0 }.map { it.level }

    assertEquals(listOf(1, 1, 1), activeLevels)
  }

  @Test
  fun heatmapSeparatesCountsAcrossQuartileThresholdsAndSpansWeeks() {
    val firstSunday = LocalDate.parse("2026-10-11")
    val counts = listOf(1, 2, 5, 40).flatMap { count -> List(4) { count } }
    val grid = buildHeatmapGrid(
      counts.mapIndexed { index, count -> GithubDay(firstSunday.plusDays(index.toLong()), count) },
    )
    val activeDays = grid.flatten().filterNotNull().filter { it.count > 0 }

    assertTrue(grid.size > 1)
    assertEquals(firstSunday, grid.first().first()?.date)
    assertEquals(listOf(1, 2, 5, 40), activeDays.map { it.count }.distinct())
    assertEquals(setOf(1, 2, 3), activeDays.map { it.level }.toSet())
    assertEquals(List(4) { 1 } + List(4) { 1 } + List(4) { 2 } + List(4) { 3 }, activeDays.map { it.level })
  }

  @Test
  fun singleActiveHeatmapDayUsesLowestQuartile() {
    val grid = buildHeatmapGrid(listOf(GithubDay(LocalDate.parse("2026-10-12"), 1)))

    assertEquals(1, grid.flatten().filterNotNull().single().level)
  }

  @Test
  fun paginatesInPagesOfFive() {
    val second = paginate((1..12).toList(), pageIndex = 1)

    assertEquals(listOf(6, 7, 8, 9, 10), second.items)
    assertEquals(1, second.index)
    assertEquals(3, second.pageCount)
  }

  @Test
  fun lastPageKeepsOnlyTheRemainder() {
    val last = paginate((1..12).toList(), pageIndex = 2)

    assertEquals(listOf(11, 12), last.items)
    assertEquals(3, last.pageCount)
  }

  @Test
  fun pageIndexBeyondTheEndIsClampedToTheLastPage() {
    val page = paginate((1..6).toList(), pageIndex = 4)

    assertEquals(1, page.index)
    assertEquals(listOf(6), page.items)
  }

  @Test
  fun negativePageIndexIsClampedToTheFirstPage() {
    val page = paginate((1..6).toList(), pageIndex = -3)

    assertEquals(0, page.index)
    assertEquals(listOf(1, 2, 3, 4, 5), page.items)
  }

  @Test
  fun emptyListIsOneEmptyPage() {
    val page = paginate(emptyList<Int>(), pageIndex = 2)

    assertEquals(0, page.index)
    assertEquals(1, page.pageCount)
    assertTrue(page.items.isEmpty())
  }

  @Test
  fun exactMultipleOfPageSizeHasNoExtraPage() {
    assertEquals(2, paginate((1..10).toList(), pageIndex = 0).pageCount)
  }

  private fun repository(name: String, lastCommitAt: Instant?) =
    GithubRepository(name, false, null, null, lastCommitAt)
}
