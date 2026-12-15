package com.saker.bresys.core.data

import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalTime

class SyncPayloadTest {

  private fun parse(payload: String): JsonObject =
    Json.parseToJsonElement(payload).jsonObject

  @Test
  fun `payload de evento usa as colunas do postgres`() {
    val event = Event(
      id = "evt-1",
      occurredAt = Instant.parse("2026-10-05T11:00:00Z"),
      type = EventType.EXPENSE,
      source = EventSource.VOICE,
      title = "Almoco",
      amountCents = 3250,
      quantity = 1.0,
      unit = "meal",
      tags = listOf("comida", "fora"),
      rawText = "gastei trinta e dois e cinquenta",
      confidence = 0.82,
      status = EventStatus.PENDING,
      externalId = "pluggy-99",
      dedupeKey = "hash-99",
      metadata = mapOf("merchant" to "iFood"),
    )

    val json = parse(event.toEntity().toSyncPayload())

    assertEquals("evt-1", json["id"]?.jsonPrimitive?.content)
    assertEquals("2026-10-05T11:00:00Z", json["occurred_at"]?.jsonPrimitive?.content)
    assertEquals("expense", json["type"]?.jsonPrimitive?.content)
    assertEquals("voice", json["source"]?.jsonPrimitive?.content)
    assertEquals(3250L, json["amount_cents"]?.jsonPrimitive?.content?.toLong())
    assertEquals("gastei trinta e dois e cinquenta", json["raw_text"]?.jsonPrimitive?.content)
    assertEquals("pending", json["status"]?.jsonPrimitive?.content)
    assertEquals("pluggy-99", json["external_id"]?.jsonPrimitive?.content)
    assertEquals("hash-99", json["dedupe_key"]?.jsonPrimitive?.content)
    assertEquals(2, json["tags"]?.jsonArray?.size)
    assertEquals("iFood", json["metadata"]?.jsonObject?.get("merchant")?.jsonPrimitive?.content)
  }

  @Test
  fun `payload de evento manda campo nulo em vez de omitir`() {
    val event = Event(
      id = "evt-2",
      occurredAt = Instant.parse("2026-10-05T09:00:00Z"),
      type = EventType.WATER,
      source = EventSource.TILE,
    )

    val json = parse(event.toEntity().toSyncPayload())

    assertTrue(json.containsKey("title"))
    assertTrue(json.containsKey("amount_cents"))
    assertTrue(json.containsKey("dedupe_key"))
  }

  @Test
  fun `payload de peso sem medida preserva kg e confirmacao manual`() {
    val event = Event(
      id = "weight-1",
      occurredAt = Instant.parse("2026-10-20T11:00:00Z"),
      type = EventType.fromWire("weight"),
      source = EventSource.MANUAL,
      title = "Peso e medidas",
      quantity = 82.5,
      unit = "kg",
    )

    val json = parse(event.toEntity().toSyncPayload())

    assertEquals("weight", json["type"]?.jsonPrimitive?.content)
    assertEquals("manual", json["source"]?.jsonPrimitive?.content)
    assertEquals("confirmed", json["status"]?.jsonPrimitive?.content)
    assertEquals("82.5", json["quantity"]?.jsonPrimitive?.content)
    assertEquals("kg", json["unit"]?.jsonPrimitive?.content)
    assertEquals(JsonObject(emptyMap()), json["metadata"])
    assertEquals(JsonNull, json["dedupe_key"])
  }

  @Test
  fun `payload de peso e medidas preserva decimais como textos e voz pendente`() {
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

    val json = parse(event.toEntity().toSyncPayload())
    val metadata = json.getValue("metadata").jsonObject

    assertEquals("voice", json["source"]?.jsonPrimitive?.content)
    assertEquals("pending", json["status"]?.jsonPrimitive?.content)
    assertEquals(event.metadata.keys, metadata.keys)
    event.metadata.forEach { (key, value) ->
      assertEquals(value, metadata.getValue(key).jsonPrimitive.content)
      assertTrue(metadata.getValue(key).jsonPrimitive.isString)
    }
  }

  @Test
  fun `payload de so cintura envia peso e unidade nulos`() {
    val event = Event(
      id = "waist-1",
      occurredAt = Instant.parse("2026-10-20T11:00:00Z"),
      type = EventType.fromWire("weight"),
      source = EventSource.MANUAL,
      title = "Peso e medidas",
      metadata = mapOf("waist_cm" to "82.5"),
    )

    val json = parse(event.toEntity().toSyncPayload())
    val metadata = json.getValue("metadata").jsonObject

    assertEquals(JsonNull, json["quantity"])
    assertEquals(JsonNull, json["unit"])
    assertEquals(setOf("waist_cm"), metadata.keys)
    assertEquals("82.5", metadata.getValue("waist_cm").jsonPrimitive.content)
    assertTrue(metadata.getValue("waist_cm").jsonPrimitive.isString)
  }

  @Test
  fun `payloads de refeicoes iguais preservam ids descricao e voz pendente`() {
    val first = Event(
      id = "meal-1",
      occurredAt = Instant.parse("2026-10-20T11:00:00Z"),
      type = EventType.fromWire("meal"),
      source = EventSource.VOICE,
      title = "Arroz, feijão e \"café\"",
      status = EventStatus.PENDING,
    )
    val payloads = listOf(first, first.copy(id = "meal-2"))
      .map { parse(it.toEntity().toSyncPayload()) }

    assertEquals(listOf("meal-1", "meal-2"), payloads.map { it["id"]?.jsonPrimitive?.content })
    payloads.forEach { json ->
      assertEquals("meal", json["type"]?.jsonPrimitive?.content)
      assertEquals("Arroz, feijão e \"café\"", json["title"]?.jsonPrimitive?.content)
      assertEquals("voice", json["source"]?.jsonPrimitive?.content)
      assertEquals("pending", json["status"]?.jsonPrimitive?.content)
      assertEquals(JsonNull, json["quantity"])
      assertEquals(JsonNull, json["unit"])
      assertEquals(JsonNull, json["amount_cents"])
      assertEquals(JsonNull, json["dedupe_key"])
      assertEquals(JsonObject(emptyMap()), json["metadata"])
    }
  }

  @Test
  fun `payload de lembrete serializa agenda e janela de silencio`() {
    val reminder = Reminder(
      id = "rem-1",
      name = "Beber agua",
      kind = ReminderKind.WATER,
      schedule = ReminderSchedule(
        everyMinutes = 90,
        from = LocalTime.of(8, 0),
        to = LocalTime.of(22, 0),
      ),
      silentWindows = listOf(SilentWindow(LocalTime.of(23, 0), LocalTime.of(7, 0))),
      stepQuantity = 500.0,
      stepUnit = "ml",
      dailyTarget = 2000.0,
    )

    val json = parse(reminder.toEntity().toSyncPayload())
    val schedule = json["schedule"]?.jsonObject
    val window = json["silent_windows"]?.jsonArray?.first()?.jsonObject

    assertEquals("water", json["kind"]?.jsonPrimitive?.content)
    assertEquals(90, schedule?.get("everyMinutes")?.jsonPrimitive?.content?.toInt())
    assertEquals("08:00", schedule?.get("from")?.jsonPrimitive?.content)
    assertEquals("22:00", schedule?.get("to")?.jsonPrimitive?.content)
    assertEquals("23:00", window?.get("from")?.jsonPrimitive?.content)
    assertEquals(4, json["vibration_pattern"]?.jsonArray?.size)
    assertEquals(3, json["skip_after_ignored"]?.jsonPrimitive?.content?.toInt())
  }

  @Test
  fun `payload de lembrete leva passo, meta e canal depois da migracao 0002`() {
    // Estes quatro campos existiam so no Room ate a 0002. Sem eles, o lembrete que sobe
    // perde o tamanho do copo e a meta, e a restauracao devolveria um lembrete que cobra
    // a quantidade errada.
    val reminder = Reminder(
      id = "rem-1",
      name = "Beber agua",
      kind = ReminderKind.WATER,
      schedule = ReminderSchedule(everyMinutes = 90),
      stepQuantity = 500.0,
      stepUnit = "ml",
      dailyTarget = 2000.0,
      channelId = "water_v1",
    )

    val json = parse(reminder.toEntity().toSyncPayload())

    assertEquals(500.0, json["step_quantity"]?.jsonPrimitive?.content?.toDouble())
    assertEquals("ml", json["step_unit"]?.jsonPrimitive?.content)
    assertEquals(2000.0, json["daily_target"]?.jsonPrimitive?.content?.toDouble())
    assertEquals("water_v1", json["channel_id"]?.jsonPrimitive?.content)
  }

  @Test
  fun `meta ausente viaja como nulo em vez de sumir do payload`() {
    // Campo omitido no PostgREST e campo nao enviado, e nao campo apagado. Quem ja tiver
    // meta no Postgres ficaria com a antiga para sempre se o payload omitisse a coluna.
    val reminder = Reminder(
      id = "rem-2",
      name = "Alongar",
      kind = ReminderKind.STRETCH,
      schedule = ReminderSchedule(everyMinutes = 120),
      dailyTarget = null,
    )

    val json = parse(reminder.toEntity().toSyncPayload())

    assertTrue(json.containsKey("daily_target"))
    assertTrue(json["daily_target"] is JsonNull)
  }

  @Test
  fun `payload de log de lembrete leva o desfecho e o evento que ele gerou`() {
    val log = ReminderLog(
      id = "log-1",
      reminderId = "rem-1",
      scheduledAt = Instant.parse("2026-10-05T10:00:00Z"),
      firedAt = Instant.parse("2026-10-05T10:00:03Z"),
      actedAt = Instant.parse("2026-10-05T10:02:00Z"),
      outcome = ReminderOutcome.ACTED,
      eventId = "evt-1",
    )

    val json = parse(log.toEntity().toSyncPayload())

    assertEquals("rem-1", json["reminder_id"]?.jsonPrimitive?.content)
    assertEquals("2026-10-05T10:00:00Z", json["scheduled_at"]?.jsonPrimitive?.content)
    assertEquals("2026-10-05T10:00:03Z", json["fired_at"]?.jsonPrimitive?.content)
    assertEquals("acted", json["outcome"]?.jsonPrimitive?.content)
    assertEquals("evt-1", json["event_id"]?.jsonPrimitive?.content)
  }
}
