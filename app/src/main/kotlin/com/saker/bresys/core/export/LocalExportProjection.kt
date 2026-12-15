package com.saker.bresys.core.export

import com.saker.bresys.core.data.EventEntity
import com.saker.bresys.core.data.ItemEntity
import com.saker.bresys.core.data.ReminderEntity
import com.saker.bresys.core.data.ReminderLogEntity
import com.saker.bresys.core.data.RuleExportRow
import com.saker.bresys.core.data.TransactionCategoryOverrideExportRow
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

data class SyncExportRow(
  val id: Long,
  val entity: String,
  val entityId: String,
  val operation: String,
  val payload: String,
  val state: String,
  val attempts: Int,
  val queuedAt: Instant,
)

data class ProjectedSyncRow(val row: JsonObject, val unknownFields: Long = 0)

object LocalExportProjection {
  fun event(entity: EventEntity): JsonObject = buildJsonObject {
    put("id", entity.id)
    put("occurred_at", entity.occurredAt.toString())
    put("type", entity.type)
    put("source", entity.source)
    put("title", entity.title)
    put("amount_cents", entity.amountCents)
    put("quantity", finite(entity.quantity))
    put("unit", entity.unit)
    put("tags", JsonArray(entity.tags.map(::JsonPrimitive)))
    put("raw_text", entity.rawText)
    put("confidence", finite(entity.confidence))
    put("status", entity.status)
    put("external_id", entity.externalId)
    put("dedupe_key", entity.dedupeKey)
    put("metadata", JsonObject(entity.metadata.toSortedMap().mapValues { JsonPrimitive(it.value) }))
    put("created_at", entity.createdAt.toString())
    put("updated_at", entity.updatedAt.toString())
  }

  fun reminder(entity: ReminderEntity): JsonObject = buildJsonObject {
    put("id", entity.id)
    put("name", entity.name)
    put("kind", entity.kind)
    put("enabled", entity.enabled)
    put("schedule", buildJsonObject {
      put("every_minutes", entity.schedule.everyMinutes)
      put("from", entity.schedule.from.toString())
      put("to", entity.schedule.to.toString())
      put("at_times", JsonArray(entity.schedule.atTimes.map { JsonPrimitive(it.toString()) }))
    })
    put("vibration_pattern", JsonArray(entity.vibrationPattern.map(::JsonPrimitive)))
    put("silent_windows", JsonArray(entity.silentWindows.map { window -> buildJsonObject {
      put("from", window.from.toString())
      put("to", window.to.toString())
    } }))
    put("escalate", entity.escalate)
    put("skip_after_ignored", entity.skipAfterIgnored)
    put("step_quantity", finite(entity.stepQuantity))
    put("step_unit", entity.stepUnit)
    put("daily_target", finite(entity.dailyTarget))
    put("channel_id", entity.channelId)
  }

  fun reminderLog(entity: ReminderLogEntity): JsonObject = buildJsonObject {
    put("id", entity.id)
    put("reminder_id", entity.reminderId)
    put("scheduled_at", entity.scheduledAt.toString())
    put("fired_at", entity.firedAt?.toString())
    put("acted_at", entity.actedAt?.toString())
    put("outcome", entity.outcome)
    put("event_id", entity.eventId)
  }

  fun item(entity: ItemEntity): JsonObject = buildJsonObject {
    put("id", entity.id)
    put("kind", entity.kind)
    put("title", entity.title)
    put("data", JsonObject(entity.data.toSortedMap().mapValues { JsonPrimitive(it.value) }))
    put("due_on", entity.dueOn?.toString())
    put("repeat", entity.repeat)
    put("repeat_every", entity.repeatEvery)
    put("notify_days_before", entity.notifyDaysBefore)
    put("project_slug", entity.projectSlug)
    put("archived_at", entity.archivedAt?.toString())
    put("created_at", entity.createdAt.toString())
    put("updated_at", entity.updatedAt.toString())
  }

  fun rule(entry: RuleExportRow): JsonObject = buildJsonObject {
    val entity = entry.rule
    put("id", entity.id)
    put("name", entity.name)
    put("enabled", entity.enabled)
    put("priority", entity.priority)
    put("match", buildJsonObject {
      put("merchant_equals", entity.match["merchant_equals"])
      put("direction", entity.match["direction"])
    })
    put("action", buildJsonObject { put("set_category", entity.action["set_category"]) })
    put("created_at", entity.createdAt.toString())
    put("updated_at", entity.updatedAt.toString())
    put("sync_state", entry.syncState)
  }

  fun transactionCategoryOverride(entry: TransactionCategoryOverrideExportRow): JsonObject = buildJsonObject {
    put("transaction_id", entry.choice.transactionId)
    put("category_id", entry.choice.categoryId)
    put("category_slug", entry.choice.categorySlug)
    put("category_name", entry.choice.categoryName)
    put("essential", entry.choice.essential)
    put("queue_entry_id", entry.choice.queueEntryId)
    put("updated_at", entry.choice.updatedAt.toString())
    put("sync_state", entry.syncState)
  }

  fun sync(entry: SyncExportRow): ProjectedSyncRow {
    require(entry.operation in setOf("INSERT", "UPDATE", "DELETE")) { "Operação da fila não suportada." }
    val columns = ExportContract.syncQueue.columns.single { it.name == "payload" }.variants[entry.entity]
      ?: throw IllegalArgumentException("Entidade da fila não suportada.")
    val projection = ExportProjection()
    val payload = projection.objectRow(exportObject(entry.payload), columns)
    return ProjectedSyncRow(buildJsonObject {
      put("id", entry.id)
      put("entity", entry.entity)
      put("entity_id", entry.entityId)
      put("operation", entry.operation)
      put("payload", payload)
      put("state", entry.state)
      put("attempts", entry.attempts)
      put("queued_at", entry.queuedAt.toString())
    }, projection.unknownFields)
  }

  private fun finite(value: Double?): JsonElement {
    require(value == null || value.isFinite()) { "Número não finito na exportação." }
    return value?.let(::JsonPrimitive) ?: JsonNull
  }
}

internal fun exportObject(text: String): JsonObject =
  Json.parseToJsonElement(text) as? JsonObject
    ?: throw IllegalArgumentException("Objeto JSON inválido na exportação.")

internal class ExportProjection(private val statsFields: Set<String> = emptySet()) {
  var unknownFields = 0L
    private set
  var freeDiagnostics = 0L
    private set

  private val aliases = mapOf(
    "every_minutes" to "everyMinutes", "at_times" to "atTimes",
    "recent_commits" to "recentCommits", "files_total" to "filesTotal",
    "commits_without_author" to "commitsWithoutAuthor",
  )

  fun countExtras(raw: JsonObject, known: Set<String>, diagnostics: Set<String> = emptySet()) {
    raw.keys.forEach { key ->
      when {
        key in diagnostics -> freeDiagnostics++
        key !in known -> unknownFields++
      }
    }
  }

  fun objectRow(raw: JsonObject, columns: List<ExportColumn>, path: String = ""): JsonObject {
    val names = columns.map { aliases[it.name] ?: it.name }.toSet()
    val diagnostics = if (path == "pluggy_items" || path == "connector_runs") setOf("error") else emptySet()
    countExtras(raw, names, diagnostics)
    return buildJsonObject {
      columns.forEach { column ->
        val sourceName = aliases[column.name] ?: column.name
        if (sourceName !in raw && !column.required) return@forEach
        val value = raw[sourceName] ?: default(column, path)
        put(column.name, project(value, column, "$path/${column.name}"))
      }
    }
  }

  private fun default(column: ExportColumn, path: String): JsonElement = when {
    column.nullable -> JsonNull
    column.name in setOf("tags", "at_times", "counters", "pending", "recent_commits", "progress", "files", "items") ||
      (column.name == "next" && column.type == "array") -> JsonArray(emptyList())
    column.name in setOf("metadata", "stats") -> JsonObject(emptyMap())
    column.name == "body" -> JsonPrimitive("")
    column.name in setOf("files_total", "additions", "deletions") && path.endsWith("/recent_commits[]") -> JsonPrimitive(0)
    column.name == "state" && path.endsWith("/items[]") -> JsonPrimitive("open")
    else -> throw IllegalArgumentException("Campo obrigatório ausente na exportação.")
  }

  private fun project(value: JsonElement, column: ExportColumn, path: String): JsonElement {
    if (value == JsonNull) {
      require(column.nullable) { "Nulo em campo obrigatório da exportação." }
      return JsonNull
    }
    return when (column.type) {
      "array" -> {
        require(value is JsonArray) { "Array inválido na exportação." }
        JsonArray(value.map { project(it, requireNotNull(column.items), "$path[]") })
      }
      "object" -> {
        require(value is JsonObject) { "Objeto inválido na exportação." }
        when {
          column.name == "stats" -> stats(value, column.properties)
          column.additionalProperties != null -> JsonObject(value.toSortedMap().mapValues {
            project(it.value, column.additionalProperties, path)
          })
          else -> objectRow(value, column.properties, path)
        }
      }
      else -> primitive(value, column, path)
    }
  }

  private fun primitive(value: JsonElement, column: ExportColumn, path: String): JsonPrimitive {
    require(value is JsonPrimitive) { "Valor simples inválido na exportação." }
    when (column.type) {
      "string", "instant", "date" -> require(value.isString) { "Texto inválido na exportação." }
      "int64" -> require(!value.isString && value.longOrNull != null) { "Inteiro inválido na exportação." }
      "number" -> require(!value.isString && value.doubleOrNull?.isFinite() == true) { "Número inválido na exportação." }
      "boolean" -> require(!value.isString && value.booleanOrNull != null) { "Booleano inválido na exportação." }
      else -> throw IllegalArgumentException("Tipo não suportado na exportação.")
    }
    if (column.name == "hour_utc") require(value.long in 0L..23L) { "Hora UTC inválida na exportação." }
    return try {
      when {
        column.type == "instant" -> JsonPrimitive(OffsetDateTime.parse(value.content).toInstant().toString())
        column.type == "date" -> JsonPrimitive(LocalDate.parse(value.content).toString())
        (path.contains("/schedule/") || path.contains("/silent_windows[]/")) && column.type == "string" ->
          JsonPrimitive(LocalTime.parse(value.content).toString())
        else -> value
      }
    } catch (cause: DateTimeException) {
      throw IllegalArgumentException("Data ou horário inválido na exportação.", cause)
    }
  }

  private fun stats(raw: JsonObject, columns: List<ExportColumn>): JsonObject {
    val allowed = columns.filter { (aliases[it.name] ?: it.name) in statsFields }
    countExtras(raw, allowed.map { aliases[it.name] ?: it.name }.toSet(), setOf("failures", "repoErrors"))
    return buildJsonObject {
      allowed.forEach { column ->
        raw[aliases[column.name] ?: column.name]?.let { value ->
          if (value is JsonPrimitive && !value.isString && value.longOrNull != null) put(column.name, value)
          else unknownFields++
        }
      }
    }
  }
}
