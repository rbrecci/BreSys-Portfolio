package com.saker.bresys.feature.insights

import com.saker.bresys.core.data.GithubDay
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SleepVsContributionsTest {
  private val zone = ZoneId.of("America/Sao_Paulo")
  private val today = LocalDate.of(2026, 10, 15)

  private fun night(
    date: LocalDate,
    hours: Double?,
    status: EventStatus = EventStatus.CONFIRMED,
    type: EventType = EventType.SLEEP,
    id: String = "sleep-$date-$hours-$status",
  ) = Event(
    id = id,
    occurredAt = date.atTime(10, 0).atZone(zone).toInstant(),
    type = type,
    source = EventSource.MANUAL,
    quantity = hours,
    unit = "hour",
    status = status,
  )

  private fun daysBack(n: Int) = (1..n).map { today.minusDays(it.toLong()) }

  private fun ready(result: SleepVsContributions) = result as SleepVsContributions.Ready

  @Test
  fun `menos de 14 noites emparelhadas devolve Insufficient`() {
    val dates = daysBack(13)
    val sleep = dates.mapIndexed { i, d -> night(d, 5.0 + i) }
    val days = dates.map { GithubDay(it, 1) }

    assertEquals(SleepVsContributions.Insufficient(pairedNights = 13, needed = 14), sleepVsContributions(sleep, days, zone, today))
  }

  @Test
  fun `14 noites exatas passam do portao`() {
    val dates = daysBack(14)
    val sleep = dates.mapIndexed { i, d -> night(d, if (i % 2 == 0) 6.0 else 8.0) }
    val days = dates.map { GithubDay(it, 1) }

    assertEquals(14, ready(sleepVsContributions(sleep, days, zone, today)).pairedNights)
  }

  @Test
  fun `divide na mediana e calcula as medias de cada grupo`() {
    val dates = daysBack(16)
    val sleep = dates.mapIndexed { i, d -> night(d, if (i < 8) 6.0 else 8.0) }
    val days = dates.mapIndexed { i, d -> GithubDay(d, if (i < 8) 2 else 6) }

    val result = ready(sleepVsContributions(sleep, days, zone, today))

    assertEquals(7.0, result.medianHours, 1e-9)
    assertEquals(SleepGroup(nights = 8, averageContributions = 2.0, averageHours = 6.0), result.lessSleep)
    assertEquals(SleepGroup(nights = 8, averageContributions = 6.0, averageHours = 8.0), result.moreSleep)
    assertEquals(16, result.pairedNights)
  }

  @Test
  fun `mediana de quantidade impar e a noite do meio e ela fica no grupo de menos sono`() {
    val dates = daysBack(15)
    val sleep = dates.mapIndexed { i, d -> night(d, (i + 1).toDouble()) }
    val days = dates.mapIndexed { i, d -> GithubDay(d, i + 1) }

    val result = ready(sleepVsContributions(sleep, days, zone, today))

    assertEquals(8.0, result.medianHours, 1e-9)
    assertEquals(8, result.lessSleep.nights)
    assertEquals(4.5, result.lessSleep.averageContributions, 1e-9)
    assertEquals(7, result.moreSleep.nights)
    assertEquals(12.0, result.moreSleep.averageContributions, 1e-9)
  }

  @Test
  fun `mediana de quantidade par e a media dos dois do meio`() {
    val dates = daysBack(16)
    val sleep = dates.mapIndexed { i, d -> night(d, (i + 1).toDouble()) }
    val days = dates.map { GithubDay(it, 1) }

    val result = ready(sleepVsContributions(sleep, days, zone, today))

    assertEquals(8.5, result.medianHours, 1e-9)
    assertEquals(8, result.lessSleep.nights)
    assertEquals(8, result.moreSleep.nights)
  }

  @Test
  fun `evento as 01h30 UTC de 10 de outubro conta no dia 9 em Sao Paulo`() {
    val others = (1..13).map { today.minusDays(it.toLong() + 10) }
    val fusoDay = LocalDate.of(2026, 10, 9)
    val fusoEvent = Event(
      id = "fuso",
      occurredAt = Instant.parse("2026-10-10T01:30:00Z"),
      type = EventType.SLEEP,
      source = EventSource.MANUAL,
      quantity = 8.0,
      unit = "hour",
    )
    val sleep = others.mapIndexed { i, d -> night(d, if (i < 7) 6.0 else 8.0) } + fusoEvent
    // Sem linha para o dia 10: se o evento fosse contado em UTC ele seria descartado e restariam 13 pares.
    val days = (others + fusoDay).map { GithubDay(it, 3) }

    val result = ready(sleepVsContributions(sleep, days, zone, today))

    assertEquals(14, result.pairedNights)
    assertEquals(7, result.moreSleep.nights)
  }

  @Test
  fun `evento pendente ou dispensado e ignorado`() {
    val dates = daysBack(14)
    val sleep = dates.mapIndexed { i, d -> night(d, if (i % 2 == 0) 6.0 else 8.0) } +
      night(today.minusDays(20), 7.0, status = EventStatus.PENDING) +
      night(today.minusDays(21), 7.0, status = EventStatus.DISMISSED)
    val days = (dates + today.minusDays(20) + today.minusDays(21)).map { GithubDay(it, 1) }

    assertEquals(14, ready(sleepVsContributions(sleep, days, zone, today)).pairedNights)
  }

  @Test
  fun `evento de outro tipo e quantidade vazia ou nao positiva sao ignorados`() {
    val dates = daysBack(13)
    val extra = today.minusDays(14)
    val sleep = dates.mapIndexed { i, d -> night(d, if (i % 2 == 0) 6.0 else 8.0) } +
      night(extra, 7.0, type = EventType.WATER) +
      night(extra, null, id = "sem-quantidade") +
      night(extra, 0.0, id = "zero")
    val days = (dates + extra).map { GithubDay(it, 1) }

    assertEquals(SleepVsContributions.Insufficient(13, 14), sleepVsContributions(sleep, days, zone, today))
  }

  @Test
  fun `duas entradas no mesmo dia somam`() {
    val dates = daysBack(14)
    val sleep = dates.drop(1).mapIndexed { i, d -> night(d, if (i < 6) 6.0 else 10.0) } +
      night(dates.first(), 4.0, id = "noite") +
      night(dates.first(), 4.0, id = "soneca")
    val days = dates.map { GithubDay(it, 1) }

    val result = ready(sleepVsContributions(sleep, days, zone, today))

    // Soma do dia: 8 h. Mediana (8 + 10) / 2 = 9, e o 8 entra no grupo de menos sono: (6 * 6 + 8) / 7.
    assertEquals(14, result.pairedNights)
    assertEquals(9.0, result.medianHours, 1e-9)
    assertEquals(44.0 / 7, result.lessSleep.averageHours, 1e-9)
  }

  @Test
  fun `noite sem linha do GitHub e descartada`() {
    val dates = daysBack(14)
    val sleep = dates.mapIndexed { i, d -> night(d, if (i % 2 == 0) 6.0 else 8.0) }
    val days = dates.drop(1).map { GithubDay(it, 1) }

    assertEquals(SleepVsContributions.Insufficient(13, 14), sleepVsContributions(sleep, days, zone, today))
  }

  @Test
  fun `noite de hoje e posteriores ficam fora`() {
    val dates = daysBack(13)
    val sleep = dates.mapIndexed { i, d -> night(d, if (i % 2 == 0) 6.0 else 8.0) } +
      night(today, 7.0, id = "hoje") +
      night(today.plusDays(1), 7.0, id = "amanha")
    val days = (dates + today + today.plusDays(1)).map { GithubDay(it, 1) }

    assertEquals(SleepVsContributions.Insufficient(13, 14), sleepVsContributions(sleep, days, zone, today))
  }

  @Test
  fun `todas as noites com a mesma duracao dao NoContrast`() {
    val dates = daysBack(20)
    val sleep = dates.map { night(it, 7.0) }
    val days = dates.map { GithubDay(it, 2) }

    assertEquals(SleepVsContributions.NoContrast(20), sleepVsContributions(sleep, days, zone, today))
  }

  @Test
  fun `grupo com menos de 5 noites devolve NoContrast`() {
    val dates = daysBack(14)
    val sleep = dates.mapIndexed { i, d -> night(d, if (i < 10) 7.0 else 9.0) }
    val days = dates.map { GithubDay(it, 2) }

    assertEquals(SleepVsContributions.NoContrast(14), sleepVsContributions(sleep, days, zone, today))
  }

  @Test
  fun `grupo com exatamente 5 noites passa`() {
    val dates = daysBack(14)
    val sleep = dates.mapIndexed { i, d -> night(d, if (i < 9) 7.0 else 9.0) }
    val days = dates.map { GithubDay(it, 2) }

    val result = sleepVsContributions(sleep, days, zone, today)

    assertTrue(result is SleepVsContributions.Ready)
    assertEquals(5, (result as SleepVsContributions.Ready).moreSleep.nights)
  }
}
