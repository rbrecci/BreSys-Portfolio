package com.saker.bresys.feature.insights

import com.saker.bresys.core.data.GithubDay
import java.time.DayOfWeek
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WeekdayProductivityTest {
  private val today = LocalDate.of(2026, 10, 15)

  private fun series(daysBack: Int, count: (LocalDate) -> Int): List<GithubDay> =
    (1..daysBack).map { today.minusDays(it.toLong()) }.map { GithubDay(it, count(it)) }

  private fun ready(result: WeekdayProductivity) = result as WeekdayProductivity.Ready

  @Test
  fun `menos de 56 dias distintos devolve Insufficient`() {
    val result = weekdayProductivity(series(55) { 3 }, today)

    assertEquals(WeekdayProductivity.Insufficient(daysAvailable = 55, daysNeeded = 56), result)
  }

  @Test
  fun `56 dias exatos ja devolve Ready`() {
    val result = weekdayProductivity(series(56) { 3 }, today)

    assertTrue(result is WeekdayProductivity.Ready)
  }

  @Test
  fun `calcula amostras media e fracao de dias ativos por dia da semana`() {
    // 8 semanas completas terminando ontem. Segunda: 0,2,4,0,2,4,0,2 (soma 14, cinco dias ativos).
    val mondayCounts = ArrayDeque(listOf(0, 2, 4, 0, 2, 4, 0, 2))
    val days = series(56) { date -> if (date.dayOfWeek == DayOfWeek.MONDAY) mondayCounts.removeFirst() else 1 }

    val stats = ready(weekdayProductivity(days, today)).stats

    assertEquals(DayOfWeek.entries, stats.map { it.dayOfWeek })
    val monday = stats.first { it.dayOfWeek == DayOfWeek.MONDAY }
    assertEquals(8, monday.samples)
    assertEquals(14.0 / 8, monday.average, 1e-9)
    assertEquals(5.0 / 8, monday.activeShare, 1e-9)
    val tuesday = stats.first { it.dayOfWeek == DayOfWeek.TUESDAY }
    assertEquals(1.0, tuesday.average, 1e-9)
    assertEquals(1.0, tuesday.activeShare, 1e-9)
  }

  @Test
  fun `best traz o dia de maior media`() {
    val days = series(56) { date -> if (date.dayOfWeek == DayOfWeek.FRIDAY) 9 else 2 }

    assertEquals(listOf(DayOfWeek.FRIDAY), ready(weekdayProductivity(days, today)).best)
  }

  @Test
  fun `empate de media entra com os dois dias`() {
    val days = series(56) { date ->
      when (date.dayOfWeek) {
        DayOfWeek.TUESDAY, DayOfWeek.SATURDAY -> 5
        else -> 1
      }
    }

    assertEquals(
      listOf(DayOfWeek.TUESDAY, DayOfWeek.SATURDAY),
      ready(weekdayProductivity(days, today)).best,
    )
  }

  @Test
  fun `serie toda zerada devolve best vazio`() {
    val result = ready(weekdayProductivity(series(56) { 0 }, today))

    assertEquals(emptyList<DayOfWeek>(), result.best)
    assertTrue(result.stats.all { it.average == 0.0 && it.activeShare == 0.0 })
  }

  @Test
  fun `dia da semana sem amostra aparece zerado e nao concorre a best`() {
    val days = series(70) { 2 }.filter { it.day.dayOfWeek != DayOfWeek.SUNDAY }

    val result = ready(weekdayProductivity(days, today))

    val sunday = result.stats.first { it.dayOfWeek == DayOfWeek.SUNDAY }
    assertEquals(0, sunday.samples)
    assertEquals(0.0, sunday.average, 0.0)
    assertTrue(DayOfWeek.SUNDAY !in result.best)
  }

  @Test
  fun `hoje fica fora do calculo`() {
    val days = series(56) { 1 } + GithubDay(today, 500)

    val result = ready(weekdayProductivity(days, today))

    val thursday = result.stats.first { it.dayOfWeek == today.dayOfWeek }
    assertEquals(1.0, thursday.average, 1e-9)
    assertEquals(8, thursday.samples)
  }

  @Test
  fun `dias alem da janela de 364 nao entram`() {
    val days = series(364) { 1 } + GithubDay(today.minusDays(365), 900)

    val result = ready(weekdayProductivity(days, today))

    assertEquals(364, result.stats.sumOf { it.samples })
    assertTrue(result.stats.all { it.average == 1.0 })
  }

  @Test
  fun `hoje e dias antigos nao contam para o portao de 56`() {
    val days = series(55) { 3 } + GithubDay(today, 3) + GithubDay(today.minusDays(400), 3)

    assertEquals(WeekdayProductivity.Insufficient(55, 56), weekdayProductivity(days, today))
  }
}
