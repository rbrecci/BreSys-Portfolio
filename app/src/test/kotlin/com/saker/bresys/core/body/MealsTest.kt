package com.saker.bresys.core.body

import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MealsTest {
  private val now = Instant.parse("2026-10-21T02:30:00Z")
  private val today = LocalDate.of(2026, 10, 20)

  @Test
  fun `blank description is rejected after trimming`() {
    for (description in listOf("", " ", "\t\n ")) {
      val input = MealInput(description, today.toString())
      val result = validateMeal(input, now)
      assertFalse(result.isValid)
      assertEquals("Descreva a refeição.", result.fieldErrors["description"])
      assertThrows(IllegalArgumentException::class.java) { mealEvent(input, now, "new") }
    }
  }

  @Test
  fun `description retains accents line breaks and full text after trimming`() {
    val description = "Arroz, feijão e salada\nSuco de maçã " + "comida ".repeat(100)
    val input = MealInput(" \n$description\t ", " 2026-10-20 ")
    val result = validateMeal(input, now)
    assertTrue(result.isValid)
    assertEquals(description.trim(), result.description)
    assertEquals(today, result.day)
    val event = mealEvent(input, now, "new")
    assertEquals(description.trim(), event.title)
  }

  @Test
  fun `day must be valid ISO and no later than today in app zone`() {
    for (day in listOf("", "20/10/2026", "2026-02-30", "2026-10-21", "2026-1-2")) {
      val input = MealInput("Almoço", day)
      val result = validateMeal(input, now)
      assertFalse(day, result.isValid)
      assertEquals("Informe um dia válido até hoje.", result.fieldErrors["day"])
      assertThrows(IllegalArgumentException::class.java) { mealEvent(input, now, "new") }
    }
    val result = validateMeal(MealInput(" ", "inválido"), now)
    assertEquals(setOf("description", "day"), result.fieldErrors.keys)
  }

  @Test
  fun `today creates manual confirmed meal without quantity nutrition or dedupe`() {
    val event = mealEvent(MealInput("Café da manhã", today.toString()), now, "new")
    assertEquals("new", event.id)
    assertEquals(EventType.MEAL, event.type)
    assertEquals(EventSource.MANUAL, event.source)
    assertEquals(EventStatus.CONFIRMED, event.status)
    assertEquals("Café da manhã", event.title)
    assertEquals(now, event.occurredAt)
    assertEquals(now, event.createdAt)
    assertEquals(now, event.updatedAt)
    assertNull(event.quantity)
    assertNull(event.unit)
    assertNull(event.amountCents)
    assertNull(event.dedupeKey)
    assertTrue(event.metadata.isEmpty())
  }

  @Test
  fun `previous day uses noon in app zone`() {
    val event = mealEvent(MealInput("Jantar", "2026-10-19"), now, "new")
    assertEquals(Instant.parse("2026-10-19T15:00:00Z"), event.occurredAt)
    assertEquals(12, event.occurredAt.atZone(APP_ZONE).hour)
  }

  @Test
  fun `editing preserves all other fields and same day time but clears quantity and unit`() {
    val original = original().copy(status = EventStatus.PENDING, quantity = 3.0, unit = "porção")
    val event = mealEvent(MealInput("Sopa\nPão", "2026-10-18"), now, "ignored", original)
    assertEquals(original.copy(title = "Sopa\nPão", quantity = null, unit = null, updatedAt = now), event)
  }

  @Test
  fun `editing day uses noon in past and now today`() {
    val original = original()
    val past = mealEvent(MealInput("Jantar", "2026-10-19"), now, "ignored", original)
    assertEquals(original.copy(title = "Jantar", occurredAt = Instant.parse("2026-10-19T15:00:00Z"), updatedAt = now), past)
    val current = mealEvent(MealInput("Jantar", today.toString()), now, "ignored", original)
    assertEquals(now, current.occurredAt)
  }

  @Test
  fun `identical meals keep distinct identities and builder rejects another type`() {
    val input = MealInput("Almoço", today.toString())
    val first = mealEvent(input, now, "first")
    val second = mealEvent(input, now, "second")
    assertEquals(first.copy(id = "second"), second)
    assertNull(first.dedupeKey)
    assertNull(second.dedupeKey)
    assertThrows(IllegalArgumentException::class.java) {
      mealEvent(input, now, "ignored", original().copy(type = EventType.WEIGHT))
    }
  }

  private fun original(): Event = Event(
    id = "original", occurredAt = Instant.parse("2026-10-18T23:45:12Z"),
    type = EventType.MEAL, source = EventSource.VOICE, title = "Descrição original",
    tags = listOf("corpo"), rawText = "comi uma sopa", confidence = 0.8,
    amountCents = 100, externalId = "remote", dedupeKey = "legacy",
    metadata = mapOf("custom" to "keep"), createdAt = now.minusSeconds(86_400 * 3L),
    updatedAt = now.minusSeconds(3_600),
  )
}
