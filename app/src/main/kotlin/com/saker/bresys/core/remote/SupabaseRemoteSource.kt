package com.saker.bresys.core.remote

import com.saker.bresys.core.data.dataJson
import java.io.IOException
import java.net.URLEncoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement

class SupabaseRemoteSource(
  private val session: SupabaseSession,
  private val reader: SupabaseRemoteReader,
) : RemoteSource {
  override val isConfigured: Boolean
    get() = session.isConfigured

  override suspend fun readPage(
    table: RestoreTable,
    afterId: String?,
    ownerId: String,
  ): RestorePageResult {
    val columns = when (table) {
      RestoreTable.EVENTS -> "id,user_id,occurred_at,type,source,title,amount_cents,quantity,unit,tags,raw_text,confidence,status,external_id,dedupe_key,metadata,created_at,updated_at"
      RestoreTable.REMINDERS -> "id,user_id,name,kind,enabled,schedule,vibration_pattern,silent_windows,escalate,skip_after_ignored,step_quantity,step_unit,daily_target,channel_id,updated_at"
      RestoreTable.REMINDER_LOGS -> "id,user_id,reminder_id,scheduled_at,fired_at,acted_at,outcome,event_id,updated_at"
      RestoreTable.ITEMS -> "id,user_id,kind,title,data,due_on,repeat,repeat_every,notify_days_before,project_slug,archived_at,created_at,updated_at"
      RestoreTable.RULES -> "id,user_id,name,enabled,priority,match,action,created_at,updated_at"
    }
    val query = buildList {
      add("select" to columns)
      add("user_id" to "eq.${literal(ownerId)}")
      add("order" to "id.asc")
      add("limit" to "200")
      if (afterId != null) add("id" to "gt.${literal(afterId)}")
    }.joinToString("&") { (key, value) -> "$key=${URLEncoder.encode(value, "UTF-8").replace("+", "%20")}" }

    return when (val result = reader.select(table.wire, query)) {
      SelectResult.Unauthorized -> RestorePageResult.Unauthorized
      is SelectResult.Unavailable -> RestorePageResult.Unavailable(result.cause)
      is SelectResult.Rejected -> if (result.status == 429 || result.status >= 500) {
        RestorePageResult.Unavailable(IOException("Leitura temporariamente indisponível (HTTP ${result.status})"))
      } else {
        RestorePageResult.Rejected(result.status, "Leitura recusada pelo servidor (HTTP ${result.status})")
      }
      is SelectResult.Success -> if (session.userId() != ownerId) {
        RestorePageResult.Rejected(409, "Dono da sessão difere do dono da restauração")
      } else {
        decodePage(table, result.body, afterId, ownerId, columns)
      }
    }
  }

  private fun decodePage(
    table: RestoreTable,
    body: String,
    afterId: String?,
    ownerId: String,
    columns: String,
  ): RestorePageResult {
    val array = try {
      dataJson.parseToJsonElement(body) as? JsonArray
    } catch (_: IllegalArgumentException) {
      null
    } ?: return RestorePageResult.Rejected(422, "Resposta de restauração não é uma lista JSON válida")

    var previous = afterId
    val rows = mutableListOf<RestoreRow>()
    for (element in array) {
      val raw = element as? JsonObject
      val id = raw?.get("id") as? JsonPrimitive
      if (id == null || !id.isString || id.content.isEmpty() ||
        (previous != null && id.content <= previous)
      ) {
        return RestorePageResult.Rejected(422, "Identificador ausente ou página sem ordem e avanço estritos")
      }
      previous = id.content
      val row = try {
        requireNotNull(raw)
        val numbers = when (table) {
          RestoreTable.EVENTS -> setOf("amount_cents", "quantity", "confidence")
          RestoreTable.REMINDERS -> setOf("skip_after_ignored", "step_quantity", "daily_target")
          RestoreTable.REMINDER_LOGS -> emptySet()
          RestoreTable.ITEMS -> setOf("repeat_every", "notify_days_before")
          RestoreTable.RULES -> setOf("priority")
        }
        val booleans = when (table) {
          RestoreTable.REMINDERS -> setOf("enabled", "escalate")
          RestoreTable.RULES -> setOf("enabled")
          else -> emptySet()
        }
        val structured = when (table) {
          RestoreTable.EVENTS -> setOf("tags", "metadata")
          RestoreTable.REMINDERS -> setOf("schedule", "vibration_pattern", "silent_windows")
          RestoreTable.REMINDER_LOGS -> emptySet()
          RestoreTable.ITEMS -> setOf("data")
          RestoreTable.RULES -> setOf("match", "action")
        }
        // O decoder aceita coerções de primitivos que o contrato remoto não permite.
        for (column in columns.split(',')) {
          val value = raw[column] ?: continue
          if (value == JsonNull || column in structured) continue
          require(value is JsonPrimitive)
          require(if (column in numbers || column in booleans) !value.isString else value.isString)
        }
        if (table == RestoreTable.EVENTS) {
          val metadata = raw["metadata"] as? JsonObject
          require(metadata != null && metadata.values.all { it is JsonPrimitive && it.isString })
          val tags = raw["tags"] as? JsonArray
          require(tags != null && tags.all { it is JsonPrimitive && it.isString })
        }
        if (table == RestoreTable.ITEMS) {
          val data = raw["data"] as? JsonObject
          require(data != null && data.values.all { it is JsonPrimitive && it.isString })
        }
        if (table == RestoreTable.RULES) {
          for (column in listOf("match", "action")) {
            val map = raw[column] as? JsonObject
            require(map != null && map.values.all { it is JsonPrimitive && it.isString })
          }
        }
        if (table == RestoreTable.REMINDERS) {
          val vibration = raw["vibration_pattern"] as? JsonArray
          require(vibration != null && vibration.all { it is JsonPrimitive && !it.isString })
          val interval = (raw["schedule"] as? JsonObject)?.get("everyMinutes")
          require(interval == null || interval == JsonNull || (interval is JsonPrimitive && !interval.isString))
        }
        val decoded: RestoreRow = when (table) {
          RestoreTable.EVENTS -> dataJson.decodeFromJsonElement<RestoreEventPayload>(raw)
          RestoreTable.REMINDERS -> dataJson.decodeFromJsonElement<RestoreReminderPayload>(raw)
          RestoreTable.REMINDER_LOGS -> dataJson.decodeFromJsonElement<RestoreLogPayload>(raw)
          RestoreTable.ITEMS -> dataJson.decodeFromJsonElement<RestoreItemPayload>(raw)
          RestoreTable.RULES -> dataJson.decodeFromJsonElement<RestoreRulePayload>(raw)
        }
        decoded.contractIssue(ownerId)?.let { RestoreRow.Invalid(id.content, it) } ?: decoded
      } catch (_: IllegalArgumentException) {
        RestoreRow.Invalid(id.content, "Campos da linha incompatíveis com o contrato de restauração")
      } catch (_: java.time.DateTimeException) {
        RestoreRow.Invalid(id.content, "Horário inválido na linha de restauração")
      }
      rows += row
    }
    return RestorePageResult.Page(rows, rows.lastOrNull()?.id)
  }

  private fun literal(value: String): String = "\"${value.replace("\\", "\\\\").replace("\"", "\\\"")}\""
}
