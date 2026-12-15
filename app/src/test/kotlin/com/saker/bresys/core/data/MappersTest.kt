package com.saker.bresys.core.data

import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.LocalTime

class MappersTest {

  private val fullEvent = Event(
    id = "evt-1",
    occurredAt = Instant.parse("2026-10-05T11:00:00Z"),
    type = EventType.EXPENSE,
    source = EventSource.VOICE,
    title = "Almoco",
    amountCents = 3250,
    quantity = 1.0,
    unit = "meal",
    tags = listOf("comida", "fora"),
    rawText = "gastei trinta e dois e cinquenta no almoco",
    confidence = 0.82,
    status = EventStatus.PENDING,
    externalId = "pluggy-99",
    dedupeKey = "hash-99",
    metadata = mapOf("merchant" to "Bar do Zé"),
    createdAt = Instant.parse("2026-10-05T11:00:01Z"),
    updatedAt = Instant.parse("2026-10-05T11:05:00Z"),
  )

  @Test
  fun `evento cheio sobrevive a ida e volta`() {
    assertEquals(fullEvent, fullEvent.toEntity().toDomain())
  }

  @Test
  fun `evento minimo sobrevive a ida e volta`() {
    val minimal = Event(
      id = "evt-2",
      occurredAt = Instant.parse("2026-10-05T09:00:00Z"),
      type = EventType.WATER,
      source = EventSource.TILE,
    )

    assertEquals(minimal, minimal.toEntity().toDomain())
  }

  @Test
  fun `tipo origem e status viram o texto que o postgres guarda`() {
    val entity = fullEvent.toEntity()

    assertEquals("expense", entity.type)
    assertEquals("voice", entity.source)
    assertEquals("pending", entity.status)
  }

  @Test
  fun `peso sem medida preserva kg na ida e volta local`() {
    val event = Event(
      id = "weight-1",
      occurredAt = Instant.parse("2026-10-20T11:00:00Z"),
      type = EventType.fromWire("weight"),
      source = EventSource.MANUAL,
      title = "Peso e medidas",
      quantity = 82.5,
      unit = "kg",
    )

    val entity = event.toEntity()

    assertEquals("weight", entity.type)
    assertEquals("manual", entity.source)
    assertEquals("confirmed", entity.status)
    assertEquals(82.5, entity.quantity)
    assertEquals("kg", entity.unit)
    assertEquals(emptyMap<String, String>(), entity.metadata)
    assertNull(entity.dedupeKey)
    assertEquals(event, entity.toDomain())
  }

  @Test
  fun `peso e medidas de voz continuam pendentes na ida e volta local`() {
    val event = Event(
      id = "weight-voice",
      occurredAt = Instant.parse("2026-10-20T11:00:00Z"),
      type = EventType.fromWire("weight"),
      source = EventSource.VOICE,
      title = "Peso e medidas",
      quantity = 82.5,
      unit = "kg",
      status = EventStatus.PENDING,
      metadata = mapOf("waist_cm" to "82.5", "hip_cm" to "98.5", "chest_cm" to "101.5"),
    )

    val entity = event.toEntity()

    assertEquals("voice", entity.source)
    assertEquals("pending", entity.status)
    assertEquals(event.metadata, entity.metadata)
    assertEquals(event, entity.toDomain())
  }

  @Test
  fun `so cintura preserva peso e unidade nulos na ida e volta local`() {
    val event = Event(
      id = "waist-1",
      occurredAt = Instant.parse("2026-10-20T11:00:00Z"),
      type = EventType.fromWire("weight"),
      source = EventSource.MANUAL,
      title = "Peso e medidas",
      metadata = mapOf("waist_cm" to "82.5"),
    )

    val entity = event.toEntity()

    assertNull(entity.quantity)
    assertNull(entity.unit)
    assertEquals(mapOf("waist_cm" to "82.5"), entity.metadata)
    assertEquals(event, entity.toDomain())
  }

  @Test
  fun `refeicoes iguais mantem ids distintos e voz pendente na ida e volta local`() {
    val first = Event(
      id = "meal-1",
      occurredAt = Instant.parse("2026-10-20T11:00:00Z"),
      type = EventType.fromWire("meal"),
      source = EventSource.VOICE,
      title = "Arroz, feijão e \"café\"",
      status = EventStatus.PENDING,
    )
    val events = listOf(first, first.copy(id = "meal-2"))
    val entities = events.map { it.toEntity() }

    assertEquals(listOf("meal-1", "meal-2"), entities.map { it.id })
    entities.forEach { entity ->
      assertEquals("meal", entity.type)
      assertEquals("Arroz, feijão e \"café\"", entity.title)
      assertEquals("voice", entity.source)
      assertEquals("pending", entity.status)
      assertNull(entity.quantity)
      assertNull(entity.unit)
      assertNull(entity.amountCents)
      assertNull(entity.dedupeKey)
      assertEquals(emptyMap<String, String>(), entity.metadata)
    }
    assertEquals(events, entities.map { it.toDomain() })
  }

  @Test
  fun `lembrete cheio sobrevive a ida e volta`() {
    val reminder = Reminder(
      id = "rem-1",
      name = "Beber agua",
      kind = ReminderKind.WATER,
      enabled = false,
      schedule = ReminderSchedule(
        everyMinutes = 90,
        from = LocalTime.of(8, 0),
        to = LocalTime.of(22, 0),
        atTimes = listOf(LocalTime.of(12, 0)),
      ),
      vibrationPattern = listOf(0, 200, 100, 200),
      silentWindows = listOf(SilentWindow(LocalTime.of(23, 0), LocalTime.of(7, 0))),
      escalate = true,
      skipAfterIgnored = 5,
      stepQuantity = 250.0,
      stepUnit = "ml",
      dailyTarget = 2500.0,
      channelId = "water_v2",
    )

    assertEquals(reminder, reminder.toEntity().toDomain())
  }

  @Test
  fun `log de lembrete sobrevive a ida e volta em cada desfecho`() {
    val base = ReminderLog(
      id = "log-1",
      reminderId = "rem-1",
      scheduledAt = Instant.parse("2026-10-05T10:00:00Z"),
    )
    val acted = base.copy(
      firedAt = Instant.parse("2026-10-05T10:00:03Z"),
      actedAt = Instant.parse("2026-10-05T10:02:00Z"),
      outcome = ReminderOutcome.ACTED,
      eventId = "evt-1",
    )
    val missed = base.copy(outcome = ReminderOutcome.MISSED)

    assertEquals(base, base.toEntity().toDomain())
    assertEquals(acted, acted.toEntity().toDomain())
    assertEquals(missed, missed.toEntity().toDomain())
  }

  @Test
  fun `entrada da fila sobrevive a ida e volta`() {
    val entry = SyncEntry(
      id = 7,
      entity = "events",
      entityId = "evt-1",
      operation = SyncOperation.UPDATE,
      payload = "{}",
      state = SyncState.CONFLICT,
      attempts = 3,
      lastError = "sem remoto",
      queuedAt = Instant.parse("2026-10-05T10:00:00Z"),
    )

    assertEquals(entry, entry.toEntity().toDomain())
  }
}
