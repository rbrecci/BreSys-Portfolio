package com.saker.bresys.core.habits

import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sqrt

const val SMOOTHING = 0.1
const val STRENGTH_DAYS = 90
const val CORRELATION_DAYS = 60
const val MIN_COMMON_DAYS = 14
const val MIN_EACH = 3
const val MIN_ABS_PHI = 0.3

/** Chaves de `Event.metadata` do check de habito e de passo, lidas aqui e gravadas pelo `HabitActions`. */
const val ITEM_ID_KEY = "item_id"
const val STEP_KEY = "step"
const val STEPS_TOTAL_KEY = "steps_total"

data class HabitStrength(
  /** De 0 a 1. */
  val value: Double,
  val percent: Int,
  val doneToday: Boolean,
  val lastDone: LocalDate,
)

data class WeekConsistency(
  /** Segunda-feira da semana. */
  val weekStart: LocalDate,
  val count: Int,
  val hit: Boolean,
  /** A semana atual nunca esta completa, entao nao entra no "X de 12". */
  val complete: Boolean,
)

data class HabitPair(val firstId: String, val secondId: String, val phi: Double)

// O check de lembrete grava reminder_id e nao item_id, por isso nao entra aqui.
private fun checksOf(events: List<Event>, itemId: String): List<Event> =
  events.filter {
    it.type == EventType.HABIT_CHECK &&
      it.status == EventStatus.CONFIRMED &&
      it.metadata[ITEM_ID_KEY] == itemId
  }

fun doneDaysOf(events: List<Event>, itemId: String, zone: ZoneId): Set<LocalDate> =
  checksOf(events, itemId).map { it.occurredAt.atZone(zone).toLocalDate() }.toSet()

// O total vem do evento, e nao da rotina de hoje, para editar a rotina nao reescrever o passado.
fun routineDoneDaysOf(events: List<Event>, itemId: String, zone: ZoneId): Set<LocalDate> =
  checksOf(events, itemId)
    .groupBy { it.occurredAt.atZone(zone).toLocalDate() }
    .filterValues { dayChecks ->
      val steps = dayChecks.mapNotNull { it.metadata[STEP_KEY] }.toSet()
      val total = dayChecks.mapNotNull { it.metadata[STEPS_TOTAL_KEY]?.toIntOrNull() }.maxOrNull()
      total != null && total > 0 && steps.size >= total
    }
    .keys

/** Indices dos passos da rotina marcados no dia, para a tela mostrar quais caixas estao feitas. */
fun doneStepsOn(events: List<Event>, itemId: String, day: LocalDate, zone: ZoneId): Set<Int> =
  checksOf(events, itemId)
    .filter { it.occurredAt.atZone(zone).toLocalDate() == day }
    .mapNotNull { it.metadata[STEP_KEY]?.toIntOrNull() }
    .toSet()

fun weeklyTarget(perWeek: Int?): Int = (perWeek ?: 7).coerceIn(1, 7)

fun habitStrength(doneDays: Set<LocalDate>, perWeek: Int?, today: LocalDate): HabitStrength? {
  val days = doneDays.filterTo(HashSet()) { !it.isAfter(today) }
  val first = days.minOrNull() ?: return null
  val doneToday = today in days
  // Hoje ainda aberto nao pune o habito.
  val last = if (doneToday) today else today.minusDays(1)
  val target = weeklyTarget(perWeek).toLong()

  var smoothed = 0.0
  var d = maxOf(first, today.minusDays(STRENGTH_DAYS - 1L))
  while (!d.isAfter(last)) {
    val window = minOf(7L, ChronoUnit.DAYS.between(first, d) + 1)
    val count = (0L..6L).count { d.minusDays(it) in days }
    val rate = minOf(1.0, count.toDouble() / minOf(target, window))
    smoothed += SMOOTHING * (rate - smoothed)
    d = d.plusDays(1)
  }
  return HabitStrength(
    value = smoothed,
    percent = floor(smoothed * 100 + 0.5).toInt(),
    doneToday = doneToday,
    lastDone = days.max(),
  )
}

fun weeklyConsistency(
  doneDays: Set<LocalDate>,
  today: LocalDate,
  weeks: Int = 12,
  perWeek: Int?,
): List<WeekConsistency> {
  val target = weeklyTarget(perWeek)
  val currentStart = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
  return (weeks - 1 downTo 0).map { back ->
    val start = currentStart.minusWeeks(back.toLong())
    val count = (0L..6L).count { offset ->
      val d = start.plusDays(offset)
      !d.isAfter(today) && d in doneDays
    }
    WeekConsistency(
      weekStart = start,
      count = count,
      hit = count >= target,
      complete = start.plusDays(6).isBefore(today),
    )
  }
}

fun phi(
  a: Set<LocalDate>,
  b: Set<LocalDate>,
  from: LocalDate,
  to: LocalDate,
  minDays: Int = MIN_COMMON_DAYS,
  minEach: Int = MIN_EACH,
): Double? {
  if (ChronoUnit.DAYS.between(from, to) + 1 < minDays) return null

  var n11 = 0L
  var n10 = 0L
  var n01 = 0L
  var n00 = 0L
  var d = from
  while (!d.isAfter(to)) {
    val inA = d in a
    val inB = d in b
    when {
      inA && inB -> n11++
      inA -> n10++
      inB -> n01++
      else -> n00++
    }
    d = d.plusDays(1)
  }

  val aDone = n11 + n10
  val aNot = n01 + n00
  val bDone = n11 + n01
  val bNot = n10 + n00
  if (minOf(aDone, aNot, bDone, bNot) < minEach) return null
  val denominator = sqrt(aDone.toDouble() * aNot * bDone * bNot)
  if (denominator == 0.0) return null
  return (n11.toDouble() * n00 - n10.toDouble() * n01) / denominator
}

fun habitPairs(series: Map<String, Set<LocalDate>>, today: LocalDate): List<HabitPair> {
  val firstDay = series.mapNotNull { (id, days) ->
    days.filter { !it.isAfter(today) }.minOrNull()?.let { id to it }
  }.toMap()
  val ids = firstDay.keys.sorted()
  val windowStart = today.minusDays(CORRELATION_DAYS - 1L)
  val pairs = mutableListOf<HabitPair>()
  for (i in ids.indices) {
    for (j in i + 1 until ids.size) {
      val a = ids[i]
      val b = ids[j]
      val value = phi(
        series.getValue(a),
        series.getValue(b),
        from = maxOf(firstDay.getValue(a), firstDay.getValue(b), windowStart),
        to = today.minusDays(1),
      ) ?: continue
      if (abs(value) >= MIN_ABS_PHI) pairs += HabitPair(a, b, value)
    }
  }
  return pairs.sortedWith(
    compareByDescending<HabitPair> { abs(it.phi) }.thenBy { it.firstId }.thenBy { it.secondId },
  )
}
