package com.saker.bresys.core.notify

import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.data.Reminder
import com.saker.bresys.core.data.ReminderSchedule
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * Regra do proximo disparo. Nao fala com Android, so com `java.time`, porque e a
 * parte do modulo que precisa de teste de verdade.
 *
 * Ordem de decisao:
 *
 * 1. Ignorou `skipAfterIgnored` disparos seguidos, retorna `null` e o lembrete
 *    pausa. Nada de fila de copo atrasado esperando no app, que so gera culpa.
 * 2. `atTimes` ganha de `everyMinutes` quando os dois estao preenchidos, porque
 *    horario fixo e declaracao mais especifica que intervalo.
 * 3. Candidato dentro de janela de silencio e descartado, e a busca segue para o
 *    proximo. Janela com `from` maior que `to` atravessa a meia noite.
 */
class DefaultNextFireCalculator(
  private val zone: ZoneId = APP_ZONE,
) : NextFireCalculator {

  override fun next(reminder: Reminder, from: Instant, consecutiveIgnored: Int): Instant? {
    if (consecutiveIgnored >= reminder.skipAfterIgnored) return null

    // Um dia atras porque janela de atividade que atravessa a meia noite gera
    // candidato de ontem que ainda cai no futuro.
    val firstDate = from.atZone(zone).toLocalDate().minusDays(1)
    for (offset in 0..SEARCH_DAYS) {
      val date = firstDate.plusDays(offset.toLong())
      for (candidate in slotsOf(reminder.schedule, date)) {
        if (!candidate.isAfter(from)) continue
        if (reminder.silentWindows.silences(candidate, zone)) continue
        return candidate
      }
    }
    return null
  }

  private fun slotsOf(schedule: ReminderSchedule, date: LocalDate): List<Instant> = when {
    schedule.atTimes.isNotEmpty() -> schedule.atTimes.sorted().map { at(date, it) }
    schedule.everyMinutes != null && schedule.everyMinutes > 0 -> intervalSlots(schedule, date)
    else -> emptyList()
  }

  private fun intervalSlots(schedule: ReminderSchedule, date: LocalDate): List<Instant> {
    val every = schedule.everyMinutes ?: return emptyList()
    val span = windowMinutes(schedule.from, schedule.to)
    val start = at(date, schedule.from)
    return (0..(span / every)).map { step -> start.plus(Duration.ofMinutes(step * every.toLong())) }
  }

  /** Duracao da janela de atividade, somando um dia quando ela atravessa a meia noite. */
  private fun windowMinutes(from: LocalTime, to: LocalTime): Long {
    val raw = Duration.between(from, to).toMinutes()
    return if (raw < 0) raw + MINUTES_IN_DAY else raw
  }

  private fun at(date: LocalDate, time: LocalTime): Instant =
    date.atTime(time).atZone(zone).toInstant()

  private companion object {
    /**
     * Teto da busca. Sem ele, lembrete cuja janela de atividade inteira cai dentro
     * de janela de silencio faria a varredura rodar para sempre.
     */
    const val SEARCH_DAYS = 8
    const val MINUTES_IN_DAY = 24L * 60L
  }
}
