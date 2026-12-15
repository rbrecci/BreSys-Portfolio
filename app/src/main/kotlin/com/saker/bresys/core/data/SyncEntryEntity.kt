package com.saker.bresys.core.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.time.Instant

/**
 * Fila de escrita local. Nao tem par no Postgres: ela existe justamente porque o
 * Postgres pode estar inalcancavel na hora em que o registro acontece.
 */
@Entity(
  tableName = "sync_queue",
  indices = [
    Index(value = ["state", "queued_at"]),
    Index(value = ["entity", "entity_id"]),
  ],
)
data class SyncEntryEntity(
  @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "id") val id: Long = 0,
  @ColumnInfo(name = "entity") val entity: String,
  @ColumnInfo(name = "entity_id") val entityId: String,
  @ColumnInfo(name = "operation") val operation: String,
  @ColumnInfo(name = "payload") val payload: String,
  @ColumnInfo(name = "state") val state: String,
  @ColumnInfo(name = "attempts") val attempts: Int,
  @ColumnInfo(name = "last_error") val lastError: String?,
  @ColumnInfo(name = "queued_at") val queuedAt: Instant,
)

fun SyncEntryEntity.toDomain(): SyncEntry = SyncEntry(
  id = id,
  entity = entity,
  entityId = entityId,
  operation = SyncOperation.valueOf(operation),
  payload = payload,
  state = SyncState.valueOf(state),
  attempts = attempts,
  lastError = lastError,
  queuedAt = queuedAt,
)

fun SyncEntry.toEntity(): SyncEntryEntity = SyncEntryEntity(
  id = id,
  entity = entity,
  entityId = entityId,
  operation = operation.name,
  payload = payload,
  state = state.name,
  attempts = attempts,
  lastError = lastError,
  queuedAt = queuedAt,
)
