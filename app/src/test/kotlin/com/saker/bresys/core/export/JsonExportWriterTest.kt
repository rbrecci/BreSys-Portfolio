package com.saker.bresys.core.export

import com.saker.bresys.core.data.BreSysDatabase
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

internal val exportTestInstant: Instant = Instant.parse("2026-10-15T12:34:56.789Z")
internal val exportTestDatasets = listOf(
  "events", "reminders", "reminder_logs", "items", "rules", "sync_queue", "remote_cache", "accounts", "transactions",
  "categories", "pluggy_items", "github_days", "github_repos", "github_commit_hours", "projects", "project_metrics", "connector_runs",
  "transaction_category_overrides",
)

internal fun exportTestMetadata(counts: Map<String, Long> = emptyMap()) = ExportMetadata(
  generatedAt = exportTestInstant,
  rowCounts = exportTestDatasets.associateWith { counts[it] ?: 0L },
  coverage = ExportCoverage(snapshotAt = exportTestInstant),
)

class JsonExportWriterTest {
  private val envelopeKeys = listOf(
    "format", "format_version", "generated_at", "room_schema_version", "scope", "server_complete",
    "schema", "coverage", "exclusions", "row_counts",
  )

  private fun render(rows: Map<String, List<JsonObject>> = emptyMap(), metadata: ExportMetadata = exportTestMetadata(rows.mapValues { it.value.size.toLong() })): String = buildString {
    append(JsonExportWriter.header(metadata))
    exportTestDatasets.forEachIndexed { index, name ->
      append(JsonExportWriter.datasetStart(name, index == 0))
      rows[name].orEmpty().forEachIndexed { rowIndex, row -> append(JsonExportWriter.row(row, rowIndex == 0)) }
      append(JsonExportWriter.datasetEnd())
    }
    append(JsonExportWriter.footer())
  }

  @Test
  fun `contrato declara dezoito datasets com colunas tipos e nulabilidade exatos`() {
    val specifications = listOf(
      "id:string occurred_at:instant type:string source:string title:string? amount_cents:int64? quantity:number? unit:string? tags:array raw_text:string? confidence:number? status:string external_id:string? dedupe_key:string? metadata:object created_at:instant updated_at:instant",
      "id:string name:string kind:string enabled:boolean schedule:object vibration_pattern:array silent_windows:array escalate:boolean skip_after_ignored:int64 step_quantity:number step_unit:string daily_target:number? channel_id:string",
      "id:string reminder_id:string scheduled_at:instant fired_at:instant? acted_at:instant? outcome:string? event_id:string?",
      "id:string kind:string title:string data:object due_on:date? repeat:string repeat_every:int64? notify_days_before:int64? project_slug:string? archived_at:instant? created_at:instant updated_at:instant",
      "id:string name:string enabled:boolean priority:int64 match:object action:object created_at:instant updated_at:instant sync_state:string?",
      "id:int64 entity:string entity_id:string operation:string payload:object state:string attempts:int64 queued_at:instant",
      "key:string fetched_at:instant kind:string status:string",
      "cache_key:string cache_fetched_at:instant id:string name:string type:string balance_cents:int64? credit_limit_cents:int64? due_day:int64?",
      "cache_key:string cache_fetched_at:instant id:string account_id:string? occurred_at:instant amount_cents:int64 description:string? merchant:string? category_id:string? pluggy_category:string? pending:boolean recurring:boolean?",
      "cache_key:string cache_fetched_at:instant id:string slug:string name:string essential:boolean",
      "cache_key:string cache_fetched_at:instant id:string institution:string? status:string? last_synced_at:instant?",
      "cache_key:string cache_fetched_at:instant day:date count:int64",
      "cache_key:string cache_fetched_at:instant name_with_owner:string is_private:boolean language:string? pushed_at:instant? last_commit_at:instant?",
      "cache_key:string cache_fetched_at:instant day:date hour_utc:int64 count:int64",
      "cache_key:string cache_fetched_at:instant id:string name:string slug:string kind:string repo:string? pinned:boolean",
      "cache_key:string cache_fetched_at:instant project_id:string day:date metrics:object",
      "cache_key:string cache_fetched_at:instant id:string connector:string started_at:instant finished_at:instant? status:string stats:object",
      "transaction_id:string category_id:string category_slug:string category_name:string essential:boolean queue_entry_id:int64 updated_at:instant sync_state:string?",
    )
    assertEquals(exportTestDatasets, ExportContract.datasets.map { it.name })
    ExportContract.datasets.zip(specifications).forEach { (dataset, spec) ->
      assertEquals(dataset.name, spec.split(' '), dataset.columns.map { "${it.name}:${it.type}${if (it.nullable) "?" else ""}" })
    }
    assertEquals(1, ExportContract.FORMAT_VERSION)
    assertEquals(BreSysDatabase.SCHEMA_VERSION, ExportContract.ROOM_SCHEMA_VERSION)
    val events = ExportContract.events.columns.associateBy { it.name }
    assertEquals("string", events.getValue("tags").items?.type)
    assertEquals("string", events.getValue("metadata").additionalProperties?.type)
    assertEquals("string", ExportContract.items.columns.single { it.name == "data" }.additionalProperties?.type)
    assertEquals(listOf("every_minutes", "from", "to", "at_times"), ExportContract.schedule.properties.map { it.name })
    assertTrue(ExportContract.schedule.properties.first().nullable)
    assertEquals("int64", ExportContract.reminders.columns.single { it.name == "vibration_pattern" }.items?.type)
    assertEquals(listOf("from", "to"), ExportContract.reminders.columns.single { it.name == "silent_windows" }.items?.properties?.map { it.name })
    assertEquals(setOf("events", "reminders", "reminder_logs", "transactions", "items", "rules"), ExportContract.syncQueue.columns.single { it.name == "payload" }.variants.keys)
    val metrics = ExportContract.metrics.properties.associateBy { it.name }
    assertEquals(listOf("counters", "pending", "next", "status", "recent_commits"), metrics.keys.toList())
    assertEquals(listOf("label", "count"), metrics.getValue("counters").items?.properties?.map { it.name })
    assertEquals("int64", metrics.getValue("counters").items?.properties?.last()?.type)
    val pending = metrics.getValue("pending").items!!.properties
    assertEquals(listOf("label", "items"), pending.map { it.name })
    assertEquals(listOf("text", "state"), pending.last().items!!.properties.map { it.name })
    assertTrue(metrics.getValue("next").nullable)
    assertEquals(listOf("label", "value"), metrics.getValue("next").properties.map { it.name })
    assertTrue(metrics.getValue("status").nullable)
    assertEquals(listOf("state", "updated", "phase", "summary", "progress", "next"), metrics.getValue("status").properties.map { it.name })
    assertEquals("string", metrics.getValue("status").properties.single { it.name == "updated" }.type)
    val commits = metrics.getValue("recent_commits").items!!.properties
    assertEquals(listOf("sha", "message", "body", "date", "files", "files_total", "additions", "deletions"), commits.map { it.name })
    assertEquals("instant", commits.single { it.name == "date" }.type)
    assertEquals(listOf("path", "additions", "deletions"), commits.single { it.name == "files" }.items!!.properties.map { it.name })
    val stats = ExportContract.connectorRuns.columns.single { it.name == "stats" }.properties
    assertEquals(listOf("days", "repos", "commits", "hours", "projects", "commits_without_author", "items", "accounts", "transactions", "events", "categorized", "deleted"), stats.map { it.name })
    assertTrue(stats.all { it.type == "int64" && !it.nullable && !it.required })
    fun check(column: ExportColumn) {
      assertTrue(column.type in setOf("string", "int64", "number", "boolean", "instant", "date", "object", "array"))
      if (column.type == "array") assertNotNull(column.items)
      if (column.type == "object") assertTrue(column.properties.isNotEmpty() || column.additionalProperties != null || column.variants.isNotEmpty())
      column.properties.forEach(::check)
      column.items?.let(::check)
      column.additionalProperties?.let(::check)
      column.variants.values.flatten().forEach(::check)
    }
    ExportContract.datasets.flatMap { it.columns }.forEach(::check)
  }

  @Test
  fun `banco vazio gera envelope valido ordenado arrays vazios e schema completo embutido`() {
    val text = render()
    assertFalse(text.startsWith("\uFEFF"))
    val root = Json.parseToJsonElement(text).jsonObject
    assertEquals(envelopeKeys + "data", root.keys.toList())
    assertEquals(JsonPrimitive("bresys-local-export"), root["format"])
    assertEquals(JsonPrimitive(1), root["format_version"])
    assertEquals(JsonPrimitive(ExportContract.ROOM_SCHEMA_VERSION), root["room_schema_version"])
    assertEquals(JsonPrimitive(exportTestInstant.toString()), root["generated_at"])
    assertEquals(JsonPrimitive("local"), root["scope"])
    assertEquals(JsonPrimitive(false), root["server_complete"])
    assertEquals(exportTestDatasets, root.getValue("data").jsonObject.keys.toList())
    root.getValue("data").jsonObject.values.forEach { assertEquals(JsonArray(emptyList()), it) }
    assertEquals(exportTestDatasets, root.getValue("row_counts").jsonObject.keys.toList())
    assertTrue(root.getValue("row_counts").jsonObject.values.all { it.jsonPrimitive.long == 0L })
    val schema = root.getValue("schema").jsonArray
    assertEquals(exportTestDatasets, schema.map { it.jsonObject.getValue("name").jsonPrimitive.content })
    schema.zip(ExportContract.datasets).forEach { (entry, dataset) ->
      val columns = entry.jsonObject.getValue("columns").jsonArray
      assertEquals(dataset.columns.map { it.name }, columns.map { it.jsonObject.getValue("name").jsonPrimitive.content })
      fun checkDescription(description: JsonElement, field: ExportColumn) {
        assertEquals(JsonPrimitive(field.name), description.jsonObject["name"])
        assertEquals(JsonPrimitive(field.type), description.jsonObject["type"])
        assertEquals(JsonPrimitive(field.nullable), description.jsonObject["nullable"])
        if (!field.required) assertEquals(JsonPrimitive(false), description.jsonObject["required"])
        if (field.properties.isNotEmpty()) {
          val properties = description.jsonObject.getValue("properties").jsonArray
          assertEquals(field.properties.map { it.name }, properties.map { it.jsonObject.getValue("name").jsonPrimitive.content })
          properties.zip(field.properties).forEach { (child, expected) -> checkDescription(child, expected) }
        }
        field.items?.let { checkDescription(description.jsonObject.getValue("items"), it) }
        field.additionalProperties?.let { checkDescription(description.jsonObject.getValue("additional_properties"), it) }
        if (field.variants.isNotEmpty()) {
          val variants = description.jsonObject.getValue("variants").jsonObject
          assertEquals(field.variants.keys, variants.keys)
          field.variants.forEach { (name, expected) ->
            val actual = variants.getValue(name).jsonArray
            assertEquals(expected.size, actual.size)
            actual.zip(expected).forEach { (child, column) -> checkDescription(child, column) }
          }
        }
      }
      columns.zip(dataset.columns).forEach { (description, field) -> checkDescription(description, field) }
    }
    val tags = schema.first().jsonObject.getValue("columns").jsonArray.single { it.jsonObject["name"] == JsonPrimitive("tags") }
    assertEquals(JsonPrimitive("string"), tags.jsonObject.getValue("items").jsonObject["type"])
  }

  @Test
  fun `um e dois registros preservam escape emoji nulos vazios e inteiro grande sem alterar JSON por protecao CSV`() {
    val row = Json.parseToJsonElement("""{"id":"001","title":"  =ação, \"💧\"\r\n\\N","amount_cents":9007199254740993,"quantity":1.25,"unit":null,"tags":[],"metadata":{},"raw_text":""}""").jsonObject
    for (count in 1..2) {
      val root = Json.parseToJsonElement(render(mapOf("events" to List(count) { row }))).jsonObject
      assertEquals(List(count) { row }, root.getValue("data").jsonObject.getValue("events").jsonArray)
      assertEquals(count.toLong(), root.getValue("row_counts").jsonObject.getValue("events").jsonPrimitive.long)
      assertEquals(count.toLong(), root.getValue("row_counts").jsonObject.values.sumOf { it.jsonPrimitive.long })
    }
  }

  @Test
  fun `item com kind desconhecido e data como objeto sai igual`() {
    val row = Json.parseToJsonElement("""{"id":"item-1","kind":"tipo_futuro","title":"Passaporte","data":{"numero":"001","emissor":"PF"},"due_on":"2030-05-01","repeat":"none","repeat_every":null,"notify_days_before":30,"project_slug":null,"archived_at":null,"created_at":"2026-10-15T12:34:56.789Z","updated_at":"2026-10-15T12:34:56.789Z"}""").jsonObject
    assertEquals(ExportContract.items.columns.map { it.name }, row.keys.toList())
    val root = Json.parseToJsonElement(render(mapOf("items" to listOf(row)))).jsonObject
    assertEquals(listOf(row), root.getValue("data").jsonObject.getValue("items").jsonArray)
    assertEquals(1L, root.getValue("row_counts").jsonObject.getValue("items").jsonPrimitive.long)
  }

  @Test
  fun `regra com sync_state nulo sai igual e match e action ficam como objetos`() {
    val row = Json.parseToJsonElement("""{"id":"rule-1","name":"Estabelecimento Padaria","enabled":true,"priority":100,"match":{"merchant_equals":"padaria","direction":"expense"},"action":{"set_category":"alimentacao"},"created_at":"2026-10-15T12:34:56.789Z","updated_at":"2026-10-15T12:34:56.789Z","sync_state":null}""").jsonObject
    assertEquals(ExportContract.rules.columns.map { it.name }, row.keys.toList())
    val root = Json.parseToJsonElement(render(mapOf("rules" to listOf(row)))).jsonObject
    assertEquals(listOf(row), root.getValue("data").jsonObject.getValue("rules").jsonArray)
    assertEquals(1L, root.getValue("row_counts").jsonObject.getValue("rules").jsonPrimitive.long)
    assertEquals(listOf("merchant_equals", "direction"), ExportContract.rules.columns.single { it.name == "match" }.properties.map { it.name })
    assertEquals(listOf("set_category"), ExportContract.rules.columns.single { it.name == "action" }.properties.map { it.name })
  }

  @Test
  fun `fragmentos de linha tem pontuacao exata e deterministica`() {
    val row = Json.parseToJsonElement("""{"id":"001","title":"ação 💧","unit":null}""").jsonObject
    assertEquals("\"events\":[", JsonExportWriter.datasetStart("events", true))
    assertEquals(",\"reminders\":[", JsonExportWriter.datasetStart("reminders", false))
    assertEquals("{\"id\":\"001\",\"title\":\"ação 💧\",\"unit\":null}", JsonExportWriter.row(row, true))
    assertEquals(",{\"id\":\"001\",\"title\":\"ação 💧\",\"unit\":null}", JsonExportWriter.row(row, false))
    assertEquals("]", JsonExportWriter.datasetEnd())
    assertEquals("}}", JsonExportWriter.footer())
    val rows = mapOf("events" to listOf(row))
    assertArrayEquals(render(rows).toByteArray(Charsets.UTF_8), render(rows).toByteArray(Charsets.UTF_8))
  }

  @Test
  fun `manifesto mantem envelope sem data com exclusoes fixas e instrucoes CSV`() {
    val metadata = exportTestMetadata(mapOf("events" to 2L, "accounts" to 1L)).copy(
      coverage = ExportCoverage(exportTestInstant, listOf(CacheCoverage(
        "finance-dashboard-2026-09", exportTestInstant, "finance", "exported",
        mapOf("transactions" to ObservedRange("2026-09-01T00:00:00Z", "2026-09-30T00:00:00Z")),
      ))),
      exclusions = mapOf(ExportExclusion.UNKNOWN_FIELDS to 3L),
    )
    val text = JsonExportWriter.manifest(metadata)
    val manifest = Json.parseToJsonElement(text).jsonObject
    assertEquals(envelopeKeys + "csv", manifest.keys.toList())
    assertFalse(manifest.containsKey("data"))
    val json = Json.parseToJsonElement(render(metadata = metadata)).jsonObject
    envelopeKeys.forEach { assertEquals(it, json[it], manifest[it]) }
    assertEquals(3L, manifest.getValue("row_counts").jsonObject.values.sumOf { it.jsonPrimitive.long })
    val coverage = manifest.getValue("coverage").jsonObject
    assertEquals(JsonPrimitive("room"), coverage["source"])
    assertEquals(JsonPrimitive(exportTestInstant.toString()), coverage["snapshot_at"])
    assertEquals(JsonPrimitive("not_requested"), coverage["remote_history"])
    assertEquals(JsonPrimitive(false), coverage["cache_absent"])
    val cache = coverage.getValue("caches").jsonArray.single().jsonObject
    assertEquals(JsonPrimitive("finance-dashboard-2026-09"), cache["key"])
    assertEquals(JsonPrimitive(exportTestInstant.toString()), cache["fetched_at"])
    assertEquals(JsonPrimitive("finance"), cache["kind"])
    assertEquals(JsonPrimitive("exported"), cache["status"])
    assertEquals(Json.parseToJsonElement("""{"transactions":{"min":"2026-09-01T00:00:00Z","max":"2026-09-30T00:00:00Z"}}"""), cache["observed_ranges"])
    assertEquals(JsonPrimitive(ExportContract.COVERAGE_DESCRIPTION), coverage["description"])
    val exclusions = manifest.getValue("exclusions").jsonArray.map { it.jsonObject }
    assertEquals(ExportExclusion.entries.map { it.code }, exclusions.map { it.getValue("reason").jsonPrimitive.content })
    assertEquals(ExportExclusion.entries.map { it.description }, exclusions.map { it.getValue("description").jsonPrimitive.content })
    assertEquals(listOf(0L, 3L, 0L, 0L), exclusions.map { it.getValue("count").jsonPrimitive.long })
    val csv = manifest.getValue("csv").jsonObject
    assertEquals(JsonPrimitive(","), csv["delimiter"])
    assertEquals(JsonPrimitive("UTF-8"), csv["encoding"])
    assertEquals(JsonPrimitive(true), csv["bom"])
    assertEquals(JsonPrimitive("\r\n"), csv["record_separator"])
    assertEquals(JsonPrimitive("\\N"), csv["null"])
    assertEquals(JsonPrimitive(ExportContract.CSV_TEXT_RULE), csv["text_rule"])
    assertEquals(JsonPrimitive(ExportContract.CSV_IMPORT_INSTRUCTIONS), csv["instructions"])
    assertFalse(text.startsWith("\uFEFF"))
    assertEquals(text, JsonExportWriter.manifest(metadata))
  }

  @Test
  fun `ausencia de cache e intervalo nulo sao explicitos sem afirmar servidor vazio`() {
    val empty = Json.parseToJsonElement(JsonExportWriter.manifest(exportTestMetadata())).jsonObject.getValue("coverage").jsonObject
    assertEquals(JsonPrimitive(true), empty["cache_absent"])
    assertEquals(JsonNull, empty["observed_range"])
    assertEquals(JsonArray(emptyList()), empty["caches"])
    assertEquals(JsonPrimitive("not_requested"), empty["remote_history"])
  }

  @Test
  fun `ordem de mapas de contagem exclusoes caches e intervalos nao muda bytes do manifesto`() {
    val a = CacheCoverage("a", exportTestInstant, "finance", "exported", linkedMapOf("z" to null, "a" to null))
    val z = CacheCoverage("z", exportTestInstant, "unknown", "unsupported")
    val first = exportTestMetadata().copy(coverage = ExportCoverage(exportTestInstant, listOf(z, a)),
      exclusions = linkedMapOf(ExportExclusion.UNKNOWN_FIELDS to 1L, ExportExclusion.UNSUPPORTED_CACHES to 1L))
    val second = first.copy(rowCounts = first.rowCounts.entries.reversed().associate { it.toPair() },
      coverage = ExportCoverage(exportTestInstant, listOf(a.copy(observedRanges = linkedMapOf("a" to null, "z" to null)), z)),
      exclusions = first.exclusions.entries.reversed().associate { it.toPair() })
    assertEquals(JsonExportWriter.manifest(first), JsonExportWriter.manifest(second))
    val coverage = Json.parseToJsonElement(JsonExportWriter.manifest(first)).jsonObject.getValue("coverage").jsonObject
    assertEquals(listOf("a", "z"), coverage.getValue("caches").jsonArray.map { it.jsonObject.getValue("key").jsonPrimitive.content })
  }
}
