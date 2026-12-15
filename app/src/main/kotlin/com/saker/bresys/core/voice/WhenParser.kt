package com.saker.bresys.core.voice

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.TemporalAdjusters

/**
 * Quando a fala disse que o fato aconteceu.
 *
 * `weak` nao e detalhe de apresentacao: hora falada sem periodo e um chute, e o
 * card precisa abrir naquele campo em vez de gravar 14h em silencio. `isFuture`
 * existe porque data futura serve para tarefa e nao faz sentido em gasto, e quem
 * decide isso e a intencao, nao este parser.
 */
data class WhenMatch(
  val instant: Instant,
  val start: Int,
  val end: Int,
  val isFuture: Boolean,
  val weak: Boolean,
  /**
   * Os trechos de data e de hora, separados. Em "ontem bebi 250 ml as nove" o que
   * fica entre eles e fala de outra coisa, e o intervalo `start..end` engolia o 250.
   */
  val parts: List<IntRange>,
)

/**
 * Resolve expressao relativa de tempo contra `ctx.now` no `ctx.zone`, nunca contra
 * o relogio da maquina: sem isso, teste de "sexta passada" passa hoje e falha na
 * semana que vem.
 */
object WhenParser {

  private const val MORNING_HOUR = 8
  private const val AFTERNOON_HOUR = 14
  private const val NIGHT_HOUR = 20

  private val weekdays: Map<String, DayOfWeek> =
    mapOf(
      "segunda" to DayOfWeek.MONDAY,
      "terca" to DayOfWeek.TUESDAY,
      "quarta" to DayOfWeek.WEDNESDAY,
      "quinta" to DayOfWeek.THURSDAY,
      "sexta" to DayOfWeek.FRIDAY,
      "sabado" to DayOfWeek.SATURDAY,
      "domingo" to DayOfWeek.SUNDAY,
    )

  private val spokenHours: Map<String, Int> =
    mapOf(
      "uma" to 1,
      "duas" to 2,
      "tres" to 3,
      "quatro" to 4,
      "cinco" to 5,
      "seis" to 6,
      "sete" to 7,
      "oito" to 8,
      "nove" to 9,
      "dez" to 10,
      "onze" to 11,
      "doze" to 12,
    )

  private val relativeDays =
    Regex(bounded("depois de amanha|anteontem|amanha|ontem|hoje|semana passada"))

  private val weekdayPattern =
    Regex(
      bounded(
        "(?:(proxim[ao])\\s+)?(segunda|terca|quarta|quinta|sexta|sabado|domingo)(?:-feira)?" +
          "(\\s+(?:passad[ao]|ultim[ao]))?(\\s+que\\s+vem)?"
      )
    )

  private val hourPattern =
    Regex(
      bounded(
        "(?:as|a)\\s+(uma|duas|tres|quatro|cinco|seis|sete|oito|nove|dez|onze|doze|[0-9]{1,2})" +
          "(?:\\s+(?:da|de)\\s+(manha|tarde|noite))?"
      )
    )

  /** Vem antes do periodo do dia, senao "meia noite" casava "noite" e virava 20h. */
  private val exactHourPattern = Regex(bounded("(?:(?:a|ao|as|de|do|na|no)\\s+)?(meio[- ]dia|meia[- ]noite)"))

  private val dayPartPattern = Regex(bounded("(?:(?:de|da|pela|a|as|na)\\s+)?(manha|tarde|noite)"))

  private fun bounded(body: String) = "(?<![\\p{L}\\p{N}])(?:$body)(?![\\p{L}\\p{N}])"

  fun parse(text: NormalizedText, ctx: ParseContext): WhenMatch? {
    if (text.isBlank) return null

    val today = ctx.now.atZone(ctx.zone).toLocalDate()
    val currentTime = ctx.now.atZone(ctx.zone).toLocalTime().withSecond(0).withNano(0)

    val day = findDay(text.value, today)
    val time = findTime(text.value)

    if (day == null && time == null) return null

    val date = day?.date ?: today
    val resolved = time?.time ?: currentTime
    val instant = date.atTime(resolved).atZone(ctx.zone).toInstant()

    val ranges = listOfNotNull(day?.range, time?.range).sortedBy { it.first }
    val start = ranges.first().first
    val end = ranges.maxOf { it.last + 1 }

    return WhenMatch(
      instant = instant,
      start = start,
      end = end,
      isFuture = instant.isAfter(ctx.now),
      weak = time?.weak ?: false,
      parts = ranges,
    )
  }

  private class DayHit(val date: LocalDate, val range: IntRange)

  private class TimeHit(val time: LocalTime, val range: IntRange, val weak: Boolean)

  private fun findDay(value: String, today: LocalDate): DayHit? {
    relativeDays.find(value)?.let { hit ->
      val date =
        when (hit.value) {
          "hoje" -> today
          "ontem" -> today.minusDays(1)
          "anteontem" -> today.minusDays(2)
          "amanha" -> today.plusDays(1)
          "depois de amanha" -> today.plusDays(2)
          // A semana corrida fecha na segunda, que e onde a memoria de "semana
          // passada" ancora quando a pessoa nao sabe o dia exato.
          "semana passada" -> today.minusWeeks(1).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
          else -> return@let
        }
      return DayHit(date, hit.range)
    }

    val weekdayHit = weekdayPattern.find(value) ?: return null
    val dow = weekdays[weekdayHit.groupValues[2]] ?: return null
    val explicitlyPast = weekdayHit.groupValues[3].isNotBlank()
    val explicitlyNext = weekdayHit.groupValues[1].isNotBlank() || weekdayHit.groupValues[4].isNotBlank()

    // Sem "passada", o dia da semana e a ocorrencia mais recente e pode ser hoje.
    // Com "passada", recua sempre, entao numa sexta "sexta passada" sao sete dias
    // atras e nunca hoje. "Que vem" e "proxima" sao o espelho: avancam, nunca hoje.
    val date =
      when {
        explicitlyNext -> today.with(TemporalAdjusters.next(dow))
        explicitlyPast -> today.with(TemporalAdjusters.previous(dow))
        else -> today.with(TemporalAdjusters.previousOrSame(dow))
      }

    return DayHit(date, weekdayHit.range)
  }

  private fun findTime(value: String): TimeHit? {
    exactHourPattern.find(value)?.let { hit ->
      val time = if (hit.groupValues[1].startsWith("meio")) LocalTime.NOON else LocalTime.MIDNIGHT
      return TimeHit(time, hit.range, weak = false)
    }

    hourPattern.find(value)?.let { hit ->
      val raw = hit.groupValues[1]
      val spoken = spokenHours[raw] ?: raw.toIntOrNull() ?: return@let
      if (spoken !in 0..23) return@let

      val period = hit.groupValues[2].ifBlank { null }
      val hour =
        when (period) {
          "manha" -> if (spoken == 12) 0 else spoken
          "tarde", "noite" -> if (spoken < 12) spoken + 12 else spoken
          // Fala de registro e quase sempre diurna, entao uma a seis viram tarde.
          // Sete a onze ficam na manha. Sem periodo declarado o campo e fraco em
          // qualquer caso, e o card abre nele para corrigir.
          else -> if (spoken in 1..6) spoken + 12 else spoken
        }
      return TimeHit(LocalTime.of(hour, 0), hit.range, weak = period == null)
    }

    val partHit = dayPartPattern.find(value) ?: return null
    val hour =
      when (partHit.groupValues[1]) {
        "manha" -> MORNING_HOUR
        "tarde" -> AFTERNOON_HOUR
        "noite" -> NIGHT_HOUR
        else -> return null
      }
    return TimeHit(LocalTime.of(hour, 0), partHit.range, weak = false)
  }
}
