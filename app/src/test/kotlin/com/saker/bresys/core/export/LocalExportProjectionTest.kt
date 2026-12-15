package com.saker.bresys.core.export

import com.saker.bresys.core.data.EventEntity
import com.saker.bresys.core.data.ItemEntity
import com.saker.bresys.core.data.ReminderEntity
import com.saker.bresys.core.data.ReminderLogEntity
import com.saker.bresys.core.data.ReminderSchedule
import com.saker.bresys.core.data.RuleEntity
import com.saker.bresys.core.data.RuleExportRow
import com.saker.bresys.core.data.SilentWindow
import com.saker.bresys.core.data.toSyncPayload
import com.saker.bresys.core.events.EventType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime

class LocalExportProjectionTest {
  private val instant = Instant.parse("2026-01-01T12:34:56.789Z")

  private fun event() = EventEntity(
    "old-event", instant, "future_type", "future_source", null, null, null, null,
    emptyList(), null, null, "future_status", null, null, emptyMap(), instant, instant,
  )

  private fun reminder() = ReminderEntity(
    "water", "Água 💧", "water", false,
    ReminderSchedule(null, LocalTime.of(8, 0), LocalTime.of(22, 0), listOf(LocalTime.of(9, 30))),
    listOf(0L, 100L, 50L), listOf(SilentWindow(LocalTime.of(23, 0), LocalTime.of(7, 0))),
    true, 3, 250.0, "ml", null, "water-channel",
  )

  private fun item() = ItemEntity(
    "item-1", "tipo_futuro", "Passaporte", linkedMapOf("z" to "001", "a" to "x"), LocalDate.of(2030, 5, 1),
    "none", null, 30, null, null, instant, instant,
  )

  private fun rule(queueEntryId: Long? = null) = RuleEntity(
    "rule-1", "Estabelecimento Padaria", true, 100,
    linkedMapOf("direction" to "expense", "merchant_equals" to "padaria"), mapOf("set_category" to "alimentacao"),
    instant, instant, queueEntryId,
  )

  private fun queue(payload: String, entity: String = "events", operation: String = "INSERT", state: String = "PENDING") =
    SyncExportRow(9007199254740993L, entity, "old-event", operation, payload, state, 4, instant)

  private val eventPayload = """{
    "id":"old-event","occurred_at":"2026-01-01T09:34:56.789-03:00",
    "type":"sleep","source":"voice","status":"pending",
    "created_at":"2026-01-01T12:34:56.789Z","updated_at":"2026-01-01T12:34:56.789Z"
  }"""

  private val historicalReminderPayload = """{
    "id":"water","name":"Agua","kind":"water","enabled":true,
    "schedule":{"everyMinutes":5,"from":"08:00","to":"22:00","atTimes":[]},
    "vibration_pattern":[0,180,120,180],"silent_windows":[],"escalate":true,"skip_after_ignored":3
  }"""

  @Test
  fun `todas entidades enfileiradas pelos produtores tem variante de exportacao`() {
    val root = listOf(File("src/main/kotlin/com/saker/bresys/core"), File("app/src/main/kotlin/com/saker/bresys/core"))
      .first { it.isDirectory }
    val sources = listOf("data", "remote").flatMap { directory ->
      File(root, directory).walkTopDown().filter { it.extension == "kt" }.map { it.readText() }.toList()
    }.joinToString("\n")
    val constants = Regex("""const\s+val\s+(\w+)\s*=\s*[\"]([a-z_]+)[\"]""")
      .findAll(sources).associate { it.groupValues[1] to it.groupValues[2] }
    val names = Regex("""\bentity\s*=\s*("[a-z_]+"|[A-Z][A-Z0-9_]+)\s*[,)]""")
      .findAll(sources).map { it.groupValues[1] } +
      Regex("""\.enqueue(?:Quietly)?\(\s*("[a-z_]+"|[A-Z][A-Z0-9_]+)\s*,""")
        .findAll(sources).map { it.groupValues[1] }
    val entities = names.map { if (it.startsWith('"')) it.trim('"') else constants.getValue(it) }.toSet()
    assertTrue(entities.containsAll(setOf("events", "reminders", "reminder_logs", "transactions", "items", "rules")))
    val variants = ExportContract.syncQueue.columns.single { it.name == "payload" }.variants
    assertEquals(entities, variants.keys)
    entities.forEach { entity ->
      assertEquals(JsonObject(emptyMap()), LocalExportProjection.sync(queue("{}", entity, "UPDATE")).row["payload"])
    }
  }

  @Test
  fun `item preserva kind desconhecido data ordenada e datas nulas`() {
    val row = LocalExportProjection.item(item())
    assertEquals(ExportContract.items.columns.map { it.name }, row.keys.toList())
    assertEquals(JsonPrimitive("tipo_futuro"), row["kind"])
    assertEquals(listOf("a", "z"), row.getValue("data").jsonObject.keys.toList())
    assertEquals(JsonPrimitive("2030-05-01"), row["due_on"])
    assertEquals(JsonPrimitive(30), row["notify_days_before"])
    listOf("repeat_every", "project_slug", "archived_at").forEach { assertEquals(it, JsonNull, row.getValue(it)) }
    val archived = LocalExportProjection.item(item().copy(dueOn = null, archivedAt = instant))
    assertEquals(JsonNull, archived["due_on"])
    assertEquals(JsonPrimitive(instant.toString()), archived["archived_at"])
  }

  @Test
  fun `fila de item exporta o payload real sem campo desconhecido`() {
    val payload = item().toSyncPayload()
    val projected = LocalExportProjection.sync(queue(payload, "items", "UPDATE"))
    assertEquals(0L, projected.unknownFields)
    assertEquals(
      Json.parseToJsonElement(payload).jsonObject.keys.toList(),
      projected.row.getValue("payload").jsonObject.keys.toList(),
    )
  }

  @Test
  fun `regra exporta match e action com chaves fixas e sync_state da fila sem last_error`() {
    val row = LocalExportProjection.rule(RuleExportRow(rule(7), "PENDING"))
    assertEquals(ExportContract.rules.columns.map { it.name }, row.keys.toList())
    assertEquals(listOf("merchant_equals", "direction"), row.getValue("match").jsonObject.keys.toList())
    assertEquals(JsonPrimitive("padaria"), row.getValue("match").jsonObject["merchant_equals"])
    assertEquals(JsonPrimitive("expense"), row.getValue("match").jsonObject["direction"])
    assertEquals(JsonPrimitive("alimentacao"), row.getValue("action").jsonObject["set_category"])
    assertEquals(JsonPrimitive(100), row["priority"])
    assertEquals(JsonPrimitive(true), row["enabled"])
    assertEquals(JsonPrimitive("PENDING"), row["sync_state"])
    assertFalse(row.containsKey("queue_entry_id"))
    assertFalse(row.containsKey("last_error"))
  }

  @Test
  fun `regra restaurada sem entrada na fila ou com entrada ausente exporta sync_state nulo`() {
    assertEquals(JsonNull, LocalExportProjection.rule(RuleExportRow(rule(null), null)).getValue("sync_state"))
    assertEquals(JsonNull, LocalExportProjection.rule(RuleExportRow(rule(99), null)).getValue("sync_state"))
  }

  @Test
  fun `fila de regra exporta o payload real sem campo desconhecido`() {
    val payload = """{"id":"rule-1","name":"Estabelecimento Padaria","enabled":true,"priority":100,
      "match":{"merchant_equals":"padaria","direction":"expense"},"action":{"set_category":"alimentacao"},
      "created_at":"2026-01-01T12:34:56.789Z"}"""
    val projected = LocalExportProjection.sync(queue(payload, "rules", "UPDATE"))
    assertEquals(0L, projected.unknownFields)
    assertEquals(
      Json.parseToJsonElement(payload).jsonObject,
      projected.row.getValue("payload").jsonObject,
    )
  }

  @Test
  fun `UPDATE de transactions exporta somente categoria origem e essencialidade presentes`() {
    val raw = Json.parseToJsonElement("""{"category_id":"category","category_source":"manual","essential":true}""").jsonObject
    val projected = LocalExportProjection.sync(queue(
      JsonObject(raw + ("access_token" to JsonPrimitive("SYNTHETIC_SECRET"))).toString(), "transactions", "UPDATE",
    ))
    assertEquals(raw, projected.row["payload"])
    assertEquals(JsonPrimitive("UPDATE"), projected.row["operation"])
    assertEquals(1L, projected.unknownFields)
    assertFalse(projected.row.toString().contains("SYNTHETIC_SECRET"))
    raw.keys.forEach { absent ->
      val partial = JsonObject(raw - absent)
      val result = LocalExportProjection.sync(queue(partial.toString(), "transactions", "UPDATE"))
      assertEquals(partial, result.row["payload"])
      assertFalse(result.row.getValue("payload").jsonObject.containsKey(absent))
    }
    listOf("""{"category_id":null}""", """{"category_source":42}""", """{"essential":"true"}""").forEach { invalid ->
      assertThrows(IllegalArgumentException::class.java) {
        LocalExportProjection.sync(queue(invalid, "transactions", "UPDATE"))
      }
    }
  }

  @Test
  fun `fila de lembrete historico preserva campos presentes sem inventar passo meta ou canal`() {
    for (operation in listOf("INSERT", "UPDATE")) {
      val projected = LocalExportProjection.sync(queue(historicalReminderPayload, "reminders", operation))
      val payload = projected.row.getValue("payload").jsonObject
      val expected = Json.parseToJsonElement(historicalReminderPayload).jsonObject.toMutableMap()
      expected["schedule"] = Json.parseToJsonElement("""{"every_minutes":5,"from":"08:00","to":"22:00","at_times":[]}""")
      assertEquals(JsonObject(expected), payload)
      listOf("step_quantity", "step_unit", "daily_target", "channel_id").forEach {
        assertFalse(it, payload.containsKey(it))
      }
      assertEquals(0L, projected.unknownFields)
    }
  }

  @Test
  fun `fila de evento omite obrigatorio ausente e nao acrescenta defaults`() {
    val raw = Json.parseToJsonElement(eventPayload).jsonObject
    val payload = JsonObject(raw - "status")
    val projected = LocalExportProjection.sync(queue(payload.toString())).row.getValue("payload").jsonObject
    assertEquals(payload.keys, projected.keys)
    assertFalse(projected.containsKey("status"))
    assertFalse(projected.containsKey("title"))
    assertFalse(projected.containsKey("tags"))
    assertEquals(JsonObject(emptyMap()), LocalExportProjection.sync(queue("{}")).row["payload"])
  }

  @Test
  fun `fila omite chaves ausentes tambem dentro da agenda sem relaxar tipos presentes`() {
    val raw = Json.parseToJsonElement(historicalReminderPayload).jsonObject
    val payload = JsonObject(raw + ("schedule" to Json.parseToJsonElement("""{"from":"08:00"}""")))
    val projected = LocalExportProjection.sync(queue(payload.toString(), "reminders")).row.getValue("payload").jsonObject
    assertEquals(payload["schedule"], projected["schedule"])
    listOf("null", "\"250\"").forEach { invalid ->
      val invalidPayload = historicalReminderPayload.replace("\"skip_after_ignored\":3", "\"step_quantity\":$invalid")
      assertThrows(IllegalArgumentException::class.java) { LocalExportProjection.sync(queue(invalidPayload, "reminders")) }
    }
  }

  @Test
  fun `tabela real de lembretes continua completa e exige passo unidade e canal`() {
    val row = LocalExportProjection.reminder(reminder())
    assertEquals(13, row.size)
    assertEquals(ExportContract.reminders.columns.map { it.name }, row.keys.toList())
    assertEquals(row.keys, ExportProjection().objectRow(row, ExportContract.reminders.columns).keys)
    listOf("step_quantity", "step_unit", "channel_id").forEach { name ->
      assertEquals(true, ExportContract.reminders.columns.single { it.name == name }.required)
      assertThrows(IllegalArgumentException::class.java) {
        ExportProjection().objectRow(JsonObject(row - name), ExportContract.reminders.columns)
      }
    }
  }

  @Test
  fun `contrato da fila permite ausencia sem alterar obrigatoriedade das tabelas reais`() {
    val variants = ExportContract.syncQueue.columns.single { it.name == "payload" }.variants
    variants.values.flatten().forEach { assertFalse(it.name, it.required) }
    val schedule = variants.getValue("reminders").single { it.name == "schedule" }
    schedule.properties.forEach { assertFalse(it.name, it.required) }
    assertEquals(true, ExportContract.schedule.properties.single { it.name == "from" }.required)
  }

  @Test
  fun `evento preserva strings desconhecidas nulos e instante antigo em UTC`() {
    val row = LocalExportProjection.event(event())
    assertEquals(ExportContract.events.columns.map { it.name }, row.keys.toList())
    assertEquals("future_type", row.getValue("type").jsonPrimitive.content)
    assertEquals("future_source", row.getValue("source").jsonPrimitive.content)
    assertEquals("future_status", row.getValue("status").jsonPrimitive.content)
    listOf("title", "amount_cents", "quantity", "unit", "raw_text", "confidence", "external_id", "dedupe_key").forEach {
      assertEquals(it, JsonNull, row.getValue(it))
    }
    listOf("occurred_at", "created_at", "updated_at").forEach {
      assertEquals(instant.toString(), row.getValue(it).jsonPrimitive.content)
    }
    assertEquals(JsonArray(emptyList()), row["tags"])
    assertEquals(JsonObject(emptyMap()), row["metadata"])
    assertFalse(row.containsKey("user_id"))
    assertFalse(row.containsKey("project_id"))
  }

  @Test
  fun `peso e medidas preservam decimais metadata e pendencia na exportacao local e da fila`() {
    val weight = event().copy(
      type = EventType.fromWire("weight").wire, source = "manual", status = "confirmed",
      title = "Peso e medidas", quantity = 82.5, unit = "kg",
    )
    val measurements = weight.copy(
      source = "voice", status = "pending",
      metadata = mapOf("waist_cm" to "82.5", "hip_cm" to "95.25", "chest_cm" to "100.75", "future_measure" to "001.50"),
    )
    val waistOnly = weight.copy(quantity = null, unit = null, metadata = mapOf("waist_cm" to "82.5"))

    for (fixture in listOf(weight, measurements, waistOnly)) {
      val row = LocalExportProjection.event(fixture)
      val projected = LocalExportProjection.sync(queue(fixture.toSyncPayload()))
      val payload = projected.row.getValue("payload").jsonObject
      assertEquals(0L, projected.unknownFields)
      assertEquals(JsonPrimitive(fixture.id), projected.row["entity_id"])
      assertEquals(JsonPrimitive("PENDING"), projected.row["state"])
      assertEquals(row, payload)
      for (exported in listOf(row, payload)) {
        assertEquals(JsonPrimitive("weight"), exported["type"])
        assertEquals(JsonPrimitive("Peso e medidas"), exported["title"])
        assertEquals(JsonPrimitive(fixture.source), exported["source"])
        assertEquals(JsonPrimitive(fixture.status), exported["status"])
        assertEquals(fixture.quantity?.let(::JsonPrimitive) ?: JsonNull, exported["quantity"])
        assertEquals(fixture.unit?.let(::JsonPrimitive) ?: JsonNull, exported["unit"])
        assertEquals(JsonObject(fixture.metadata.mapValues { JsonPrimitive(it.value) }), exported["metadata"])
        assertEquals(JsonNull, exported["dedupe_key"])
      }
    }
  }

  @Test
  fun `refeicoes iguais mantem ids distintos descricao livre e pendencia na exportacao local e da fila`() {
    val title = "Arroz, feijão e \"salada\""
    val meal = event().copy(
      type = EventType.fromWire("meal").wire, source = "voice", status = "pending", title = title,
    )
    val meals = listOf(meal.copy(id = "meal-1"), meal.copy(id = "meal-2"))
    val rows = meals.map(LocalExportProjection::event)
    val payloads = meals.map { fixture ->
      val projected = LocalExportProjection.sync(queue(fixture.toSyncPayload()).copy(entityId = fixture.id))
      assertEquals(0L, projected.unknownFields)
      assertEquals(JsonPrimitive(fixture.id), projected.row["entity_id"])
      assertEquals(JsonPrimitive("PENDING"), projected.row["state"])
      projected.row.getValue("payload").jsonObject
    }

    assertEquals(rows, payloads)
    assertEquals(listOf(JsonPrimitive("meal-1"), JsonPrimitive("meal-2")), rows.map { it["id"] })
    for (row in rows + payloads) {
      assertEquals(JsonPrimitive("meal"), row["type"])
      assertEquals(JsonPrimitive(title), row["title"])
      assertEquals(JsonPrimitive("voice"), row["source"])
      assertEquals(JsonPrimitive("pending"), row["status"])
      listOf("quantity", "unit", "amount_cents", "dedupe_key").forEach { assertEquals(it, JsonNull, row[it]) }
      assertEquals(JsonObject(emptyMap()), row["metadata"])
    }
  }

  @Test
  fun `centavos acima de dois elevado a 53 continuam inteiros assinados`() {
    listOf(9007199254740993L, -9007199254740993L, Long.MAX_VALUE, Long.MIN_VALUE).forEach { amount ->
      val value = LocalExportProjection.event(event().copy(amountCents = amount)).getValue("amount_cents").jsonPrimitive
      assertFalse(value.isString)
      assertEquals(amount.toString(), value.content)
    }
  }

  @Test
  fun `tags mantem ordem metadata ordena chaves e preserva aspas numeros textuais e emoji`() {
    val row = LocalExportProjection.event(event().copy(
      title = "", rawText = "ação, \"água\"\n💧", quantity = 1.25, confidence = 0.82,
      unit = "ml", externalId = "0001", dedupeKey = "key",
      tags = listOf("z", "á", "z"), metadata = linkedMapOf("z" to "001", "a" to "\"💧\""),
    ))
    assertEquals(listOf("z", "á", "z"), row.getValue("tags").jsonArray.map { it.jsonPrimitive.content })
    assertEquals(listOf("a", "z"), row.getValue("metadata").jsonObject.keys.toList())
    assertEquals("001", row.getValue("metadata").jsonObject.getValue("z").jsonPrimitive.content)
    assertEquals("\"💧\"", row.getValue("metadata").jsonObject.getValue("a").jsonPrimitive.content)
    assertEquals("", row.getValue("title").jsonPrimitive.content)
    assertEquals("ação, \"água\"\n💧", row.getValue("raw_text").jsonPrimitive.content)
    assertEquals(JsonPrimitive(1.25), row["quantity"])
    assertEquals(JsonPrimitive(0.82), row["confidence"])
    assertEquals(JsonPrimitive("ml"), row["unit"])
    assertEquals(JsonPrimitive("0001"), row["external_id"])
    assertEquals(JsonPrimitive("key"), row["dedupe_key"])
  }

  @Test
  fun `sono e voz preservam cada estado sem filtro`() {
    listOf("pending", "confirmed", "dismissed").forEach { state ->
      val row = LocalExportProjection.event(event().copy(type = "sleep", source = "voice", status = state))
      assertEquals(JsonPrimitive("sleep"), row["type"])
      assertEquals(JsonPrimitive("voice"), row["source"])
      assertEquals(JsonPrimitive(state), row["status"])
    }
  }

  @Test
  fun `lembrete desativado preserva water agenda local janelas passo meta e canal`() {
    val row = LocalExportProjection.reminder(reminder())
    assertEquals(ExportContract.reminders.columns.map { it.name }, row.keys.toList())
    assertEquals(JsonPrimitive("water"), row["id"])
    assertEquals(JsonPrimitive("Água 💧"), row["name"])
    assertEquals(JsonPrimitive("water"), row["kind"])
    assertEquals(JsonPrimitive(false), row["enabled"])
    assertEquals(Json.parseToJsonElement("""{"every_minutes":null,"from":"08:00","to":"22:00","at_times":["09:30"]}"""), row["schedule"])
    assertEquals(Json.parseToJsonElement("[0,100,50]"), row["vibration_pattern"])
    assertEquals(Json.parseToJsonElement("""[{"from":"23:00","to":"07:00"}]"""), row["silent_windows"])
    assertEquals(JsonPrimitive(true), row["escalate"])
    assertEquals(JsonPrimitive(3), row["skip_after_ignored"])
    assertEquals(JsonPrimitive(250.0), row["step_quantity"])
    assertEquals(JsonPrimitive("ml"), row["step_unit"])
    assertEquals(JsonNull, row["daily_target"])
    assertEquals(JsonPrimitive("water-channel"), row["channel_id"])
    val periodic = reminder().copy(
      schedule = ReminderSchedule(90, LocalTime.of(8, 0), LocalTime.of(22, 0)), dailyTarget = 2000.0,
    )
    val other = LocalExportProjection.reminder(periodic)
    assertEquals(JsonPrimitive(90), other.getValue("schedule").jsonObject["every_minutes"])
    assertEquals(JsonArray(emptyList()), other.getValue("schedule").jsonObject["at_times"])
    assertEquals(JsonPrimitive(2000.0), other["daily_target"])
  }

  @Test
  fun `logs preservam nulos instantes e referencia a evento ausente`() {
    val log = ReminderLogEntity("log", "water", instant, null, null, null, "missing-event")
    val row = LocalExportProjection.reminderLog(log)
    assertEquals(ExportContract.reminderLogs.columns.map { it.name }, row.keys.toList())
    assertEquals(JsonPrimitive("log"), row["id"])
    assertEquals(JsonPrimitive("water"), row["reminder_id"])
    assertEquals(JsonPrimitive(instant.toString()), row["scheduled_at"])
    listOf("fired_at", "acted_at", "outcome").forEach { assertEquals(JsonNull, row.getValue(it)) }
    assertEquals(JsonPrimitive("missing-event"), row["event_id"])
    val acted = LocalExportProjection.reminderLog(log.copy(firedAt = instant, actedAt = instant, outcome = "future", eventId = null))
    assertEquals(JsonPrimitive(instant.toString()), acted["fired_at"])
    assertEquals(JsonPrimitive(instant.toString()), acted["acted_at"])
    assertEquals(JsonPrimitive("future"), acted["outcome"])
    assertEquals(JsonNull, acted["event_id"])
  }

  @Test
  fun `fila preserva todas operacoes estados versoes antigas e payload projetado sem credencial`() {
    val sentinel = "SYNTHETIC_CREDENTIAL_DO_NOT_EXPORT"
    val payload = eventPayload.dropLast(1) + ",\"access_token\":\"$sentinel\",\"user_id\":\"$sentinel\"}"
    for (state in listOf("PENDING", "SYNCED", "CONFLICT")) {
      for (operation in listOf("INSERT", "UPDATE", "DELETE")) {
        val projected = LocalExportProjection.sync(queue(payload, operation = operation, state = state))
        val row = projected.row
        assertEquals(ExportContract.syncQueue.columns.map { it.name }, row.keys.toList())
        assertEquals("9007199254740993", row.getValue("id").jsonPrimitive.content)
        assertEquals(JsonPrimitive("events"), row["entity"])
        assertEquals(JsonPrimitive("old-event"), row["entity_id"])
        assertEquals(JsonPrimitive(operation), row["operation"])
        assertEquals(JsonPrimitive(state), row["state"])
        assertEquals(JsonPrimitive(4), row["attempts"])
        assertEquals(JsonPrimitive(instant.toString()), row["queued_at"])
        val nested = row.getValue("payload").jsonObject
        assertEquals(Json.parseToJsonElement(eventPayload).jsonObject.keys.toList(), nested.keys.toList())
        assertEquals(JsonPrimitive(instant.toString()), nested["occurred_at"])
        assertEquals(JsonPrimitive("pending"), nested["status"])
        assertEquals(2L, projected.unknownFields)
        assertFalse(row.toString().contains(sentinel))
        assertFalse(row.containsKey("last_error"))
      }
    }
    val first = LocalExportProjection.sync(queue(eventPayload).copy(id = 1)).row
    val second = LocalExportProjection.sync(queue(eventPayload).copy(id = 2)).row
    assertEquals(JsonPrimitive(1), first["id"])
    assertEquals(JsonPrimitive(2), second["id"])
  }

  @Test
  fun `fila aceita payload de lembrete e log para remocao sem reinserir`() {
    val reminderPayload = """{"id":"water","name":"Água","kind":"water","enabled":false,
      "schedule":{"everyMinutes":90,"from":"08:00","to":"22:00","atTimes":[]},
      "vibration_pattern":[100],"silent_windows":[],"escalate":false,"skip_after_ignored":3,
      "step_quantity":250.0,"step_unit":"ml","daily_target":null,"channel_id":"water"}"""
    val reminderRow = LocalExportProjection.sync(queue(reminderPayload, "reminders", "DELETE")).row
    assertEquals(ExportContract.reminders.columns.map { it.name }, reminderRow.getValue("payload").jsonObject.keys.toList())
    assertEquals(13, reminderRow.getValue("payload").jsonObject.size)
    assertEquals(JsonPrimitive(250.0), reminderRow.getValue("payload").jsonObject["step_quantity"])
    assertEquals(JsonPrimitive("ml"), reminderRow.getValue("payload").jsonObject["step_unit"])
    assertEquals(JsonNull, reminderRow.getValue("payload").jsonObject["daily_target"])
    assertEquals(JsonPrimitive("water"), reminderRow.getValue("payload").jsonObject["channel_id"])
    assertEquals(JsonPrimitive(90), reminderRow.getValue("payload").jsonObject.getValue("schedule").jsonObject["every_minutes"])
    val logPayload = """{"id":"log","reminder_id":"water","scheduled_at":"2026-01-01T12:34:56.789Z","event_id":"missing"}"""
    val log = LocalExportProjection.sync(queue(logPayload, "reminder_logs", "DELETE")).row.getValue("payload").jsonObject
    assertEquals(listOf("id", "reminder_id", "scheduled_at", "event_id"), log.keys.toList())
    assertEquals(JsonPrimitive("missing"), log["event_id"])
    assertFalse(log.containsKey("fired_at"))
  }

  @Test
  fun `payload invalido nulo obrigatorio e tipo invalido interrompem`() {
    listOf("{", "[]", "null", eventPayload.replace("\"sleep\"", "null"), eventPayload.replace("\"sleep\"", "12"),
      eventPayload.replace("2026-01-01T09:34:56.789-03:00", "invalid-time")).forEach { payload ->
      assertThrows(IllegalArgumentException::class.java) { LocalExportProjection.sync(queue(payload)) }
    }
  }

  @Test
  fun `entidade e operacao desconhecidas interrompem`() {
    assertThrows(IllegalArgumentException::class.java) { LocalExportProjection.sync(queue(eventPayload, "sessions")) }
    assertThrows(IllegalArgumentException::class.java) { LocalExportProjection.sync(queue(eventPayload, operation = "UPSERT")) }
  }

  @Test
  fun `payload de evento mantem texto desconhecido centavos tags e metadata ordenada`() {
    val payload = eventPayload.dropLast(1) + """, "amount_cents":9007199254740993,
      "tags":["z","a","z"],"metadata":{"z":"001","a":"\"💧\""}}"""
    val row = LocalExportProjection.sync(queue(payload.replace("sleep", "future_type").replace("voice", "future_source").replace("pending", "future_status"))).row.getValue("payload").jsonObject
    assertEquals(JsonPrimitive("future_type"), row["type"])
    assertEquals(JsonPrimitive("future_source"), row["source"])
    assertEquals(JsonPrimitive("future_status"), row["status"])
    assertEquals("9007199254740993", row.getValue("amount_cents").jsonPrimitive.content)
    assertFalse(row.getValue("amount_cents").jsonPrimitive.isString)
    assertEquals(Json.parseToJsonElement("""["z","a","z"]"""), row["tags"])
    assertEquals(listOf("a", "z"), row.getValue("metadata").jsonObject.keys.toList())
    assertEquals(JsonPrimitive("001"), row.getValue("metadata").jsonObject["z"])
  }

  @Test
  fun `quantidade confianca passo e meta nao finitos interrompem`() {
    listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY).forEach { value ->
      assertThrows(IllegalArgumentException::class.java) { LocalExportProjection.event(event().copy(quantity = value)) }
      assertThrows(IllegalArgumentException::class.java) { LocalExportProjection.event(event().copy(confidence = value)) }
      assertThrows(IllegalArgumentException::class.java) { LocalExportProjection.reminder(reminder().copy(stepQuantity = value)) }
      assertThrows(IllegalArgumentException::class.java) { LocalExportProjection.reminder(reminder().copy(dailyTarget = value)) }
    }
  }
}
