package com.saker.bresys.core.body

import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import java.time.Instant
import java.time.LocalDate

private val MEASUREMENT_KEYS = setOf("waist_cm", "hip_cm", "chest_cm")
private val DECIMAL = Regex("[0-9]+(?:\\.[0-9]+)?")
private val EVENT_ORDER = compareBy<Event> { it.occurredAt }.thenBy { it.updatedAt }.thenBy { it.id }

data class WeightInput(
  val weightKg: String = "",
  val waistCm: String = "",
  val hipCm: String = "",
  val chestCm: String = "",
)

data class WeightValidation(
  val weightKg: Double?,
  val measurements: Map<String, String>,
  val fieldErrors: Map<String, String>,
  val error: String?,
) {
  val isValid: Boolean get() = fieldErrors.isEmpty() && error == null
}

fun validateWeight(input: WeightInput): WeightValidation {
  val fields = mapOf(
    "weight_kg" to input.weightKg,
    "waist_cm" to input.waistCm,
    "hip_cm" to input.hipCm,
    "chest_cm" to input.chestCm,
  )
  val values = mutableMapOf<String, String>()
  val errors = mutableMapOf<String, String>()
  for ((key, raw) in fields) {
    val text = raw.trim().replace(',', '.')
    if (text.isEmpty()) continue
    if (positiveDecimal(text) == null) {
      errors[key] = "Informe um número decimal maior que zero."
    } else {
      values[key] = text.toBigDecimal().stripTrailingZeros().toPlainString()
    }
  }
  return WeightValidation(
    weightKg = values["weight_kg"]?.toDouble(),
    measurements = values.filterKeys { it in MEASUREMENT_KEYS },
    fieldErrors = errors,
    error = if (fields.values.all { it.isBlank() }) "Informe pelo menos um peso ou uma medida." else null,
  )
}

fun weightEvent(
  input: WeightInput,
  occurredAt: Instant,
  now: Instant,
  id: String,
  existing: Event? = null,
): Event {
  val validation = validateWeight(input)
  require(validation.isValid) { validation.error ?: validation.fieldErrors.values.joinToString(" ") }
  require(existing == null || existing.type == EventType.WEIGHT) { "O registro precisa ser de peso e medidas." }
  val original = existing ?: Event(
    id = id,
    occurredAt = occurredAt,
    type = EventType.WEIGHT,
    source = EventSource.MANUAL,
    status = EventStatus.CONFIRMED,
    title = "Peso e medidas",
    createdAt = now,
    updatedAt = now,
  )
  return original.copy(
    occurredAt = occurredAt,
    quantity = validation.weightKg,
    unit = if (validation.weightKg == null) null else "kg",
    metadata = original.metadata.filterKeys { it !in MEASUREMENT_KEYS } + validation.measurements,
    updatedAt = now,
  )
}

data class MeasurementReading(val valueCm: Double, val event: Event)

data class WeightAverage(val weightKg: Double?, val samples: Int)

data class DailyWeight(val date: LocalDate, val weightKg: Double, val average: WeightAverage)

data class WeightSummary(
  val latestWeight: Event?,
  val latestMeasurements: Map<String, MeasurementReading>,
  val series: List<DailyWeight>,
  val currentAverage: WeightAverage,
  val previousAverage: WeightAverage,
  val weeklyChangeKg: Double?,
)

fun projectWeight(events: List<Event>, now: Instant): WeightSummary {
  val confirmed = events.filter {
    it.type == EventType.WEIGHT && it.status == EventStatus.CONFIRMED && !it.occurredAt.isAfter(now)
  }.sortedWith(EVENT_ORDER)
  val weights = confirmed.filter { it.unit == "kg" && it.quantity?.let { kg -> kg.isFinite() && kg > 0 } == true }
  val measurements = buildMap {
    for (event in confirmed) {
      for (key in MEASUREMENT_KEYS) {
        val value = event.metadata[key]?.let { positiveDecimal(it) } ?: continue
        put(key, MeasurementReading(value, event))
      }
    }
  }
  val daily = weights.associate { it.occurredAt.atZone(APP_ZONE).toLocalDate() to it.quantity!! }.toSortedMap()
  val today = now.atZone(APP_ZONE).toLocalDate()
  val current = averageOn(daily, today)
  val previous = averageOn(daily, today.minusDays(7))
  return WeightSummary(
    latestWeight = weights.lastOrNull(),
    latestMeasurements = measurements,
    series = daily.map { (date, kg) -> DailyWeight(date, kg, averageOn(daily, date)) },
    currentAverage = current,
    previousAverage = previous,
    weeklyChangeKg = if (current.weightKg != null && previous.weightKg != null) current.weightKg - previous.weightKg else null,
  )
}

private fun positiveDecimal(text: String): Double? =
  if (!DECIMAL.matches(text)) null else text.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }

private fun averageOn(daily: Map<LocalDate, Double>, date: LocalDate): WeightAverage {
  val samples = (0L..6L).mapNotNull { daily[date.minusDays(it)] }
  if (samples.isEmpty()) return WeightAverage(null, 0)
  var average = 0.0
  samples.forEachIndexed { index, kg -> average += (kg - average) / (index + 1) }
  return WeightAverage(average, samples.size)
}
