package com.saker.bresys.core.body

import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeParseException

data class MealInput(val description: String, val day: String)

data class MealValidation(
  val description: String,
  val day: LocalDate?,
  val fieldErrors: Map<String, String>,
) {
  val isValid: Boolean get() = fieldErrors.isEmpty()
}

fun validateMeal(input: MealInput, now: Instant): MealValidation {
  val description = input.description.trim()
  val day = try {
    LocalDate.parse(input.day.trim()).takeUnless { it.isAfter(now.atZone(APP_ZONE).toLocalDate()) }
  } catch (_: DateTimeParseException) {
    null
  }
  val errors = buildMap {
    if (description.isEmpty()) put("description", "Descreva a refeição.")
    if (day == null) put("day", "Informe um dia válido até hoje.")
  }
  return MealValidation(description, day, errors)
}

fun mealEvent(input: MealInput, now: Instant, id: String, existing: Event? = null): Event {
  val validation = validateMeal(input, now)
  require(validation.isValid) { validation.fieldErrors.values.joinToString(" ") }
  require(existing == null || existing.type == EventType.MEAL) { "O registro precisa ser de refeição." }
  val day = requireNotNull(validation.day)
  val occurredAt = when {
    existing != null && existing.occurredAt.atZone(APP_ZONE).toLocalDate() == day -> existing.occurredAt
    day == now.atZone(APP_ZONE).toLocalDate() -> now
    else -> day.atTime(LocalTime.NOON).atZone(APP_ZONE).toInstant()
  }
  val original = existing ?: Event(
    id = id,
    occurredAt = occurredAt,
    type = EventType.MEAL,
    source = EventSource.MANUAL,
    status = EventStatus.CONFIRMED,
    createdAt = now,
    updatedAt = now,
  )
  return original.copy(
    title = validation.description,
    occurredAt = occurredAt,
    quantity = null,
    unit = null,
    updatedAt = now,
  )
}
