package com.saker.bresys.core.events

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertNull
import org.junit.Test

class QuickScaleTest {
  private val now = Instant.parse("2026-10-21T17:10:00Z")

  @Test
  fun `humor vira evento manual confirmado de 1 a 5`() {
    val event = quickScaleEvent(EventType.MOOD, 4, now, "e1")

    assertEquals("e1", event.id)
    assertEquals(EventType.MOOD, event.type)
    assertEquals(EventSource.MANUAL, event.source)
    assertEquals(EventStatus.CONFIRMED, event.status)
    assertEquals(4.0, event.quantity!!, 0.0)
    assertEquals("scale5", event.unit)
    assertEquals("Humor 4 de 5", event.title)
    assertEquals(now, event.occurredAt)
    assertNull(event.dedupeKey)
  }

  @Test
  fun `energia usa a mesma escala e o titulo proprio`() {
    val event = quickScaleEvent(EventType.ENERGY, 2, now, "e2")

    assertEquals(EventType.ENERGY, event.type)
    assertEquals(2.0, event.quantity!!, 0.0)
    assertEquals("Energia 2 de 5", event.title)
  }

  @Test
  fun `valor fora de 1 a 5 lanca`() {
    listOf(0, 6, -1).forEach { value ->
      assertThrows(IllegalArgumentException::class.java) { quickScaleEvent(EventType.MOOD, value, now, "x") }
    }
  }

  @Test
  fun `so humor e energia entram`() {
    EventType.entries.filter { it != EventType.MOOD && it != EventType.ENERGY }.forEach { type ->
      assertThrows(IllegalArgumentException::class.java) { quickScaleEvent(type, 3, now, "x") }
    }
  }

  @Test
  fun `energia faz a viagem de ida e volta pelo fio`() {
    assertEquals("energy", EventType.ENERGY.wire)
    assertEquals(EventType.ENERGY, EventType.fromWire("energy"))
  }
}
