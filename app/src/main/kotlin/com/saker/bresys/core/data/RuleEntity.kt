package com.saker.bresys.core.data

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.PrimaryKey
import java.time.Instant
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Espelho local de `rules`, com os mesmos nomes do Postgres. `match` e `action` sao
 * mapas de texto porque o subconjunto suportado so tem valores de texto, e assim nao
 * depende de `json_extract` no SQLite do Android. `queue_entry_id` e nulo quando a
 * linha veio da restauracao, sem entrada de envio.
 */
@Entity(tableName = "rules")
data class RuleEntity(
  @PrimaryKey @ColumnInfo(name = "id") val id: String,
  @ColumnInfo(name = "name") val name: String,
  @ColumnInfo(name = "enabled") val enabled: Boolean,
  @ColumnInfo(name = "priority") val priority: Int,
  @ColumnInfo(name = "match") val match: Map<String, String>,
  @ColumnInfo(name = "action") val action: Map<String, String>,
  @ColumnInfo(name = "created_at") val createdAt: Instant,
  @ColumnInfo(name = "updated_at") val updatedAt: Instant,
  @ColumnInfo(name = "queue_entry_id") val queueEntryId: Long?,
)

data class RuleWithSync(
  @Embedded val rule: RuleEntity,
  @ColumnInfo(name = "queue_state") val queueState: String?,
  @ColumnInfo(name = "queue_last_error") val lastError: String?,
)

internal fun RuleEntity.toSyncPayload(): String = buildJsonObject {
  put("id", id)
  put("name", name)
  put("enabled", enabled)
  put("priority", priority)
  put("match", buildJsonObject { match.forEach { (key, value) -> put(key, value) } })
  put("action", buildJsonObject { action.forEach { (key, value) -> put(key, value) } })
  put("created_at", createdAt.toString())
}.toString()
