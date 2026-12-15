package com.saker.bresys.core.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.Clock
import java.util.UUID

internal const val REMINDERS_ENTITY = "reminders"

class RoomReminderRepository(
  private val dao: ReminderDao,
  private val queue: SyncQueue,
  private val clock: Clock,
  private val inTransaction: suspend (suspend () -> Unit) -> Unit,
) : ReminderRepository {

  override fun observeAll(): Flow<List<Reminder>> =
    dao.observeAll().map { rows -> rows.map { it.toDomain() } }

  override fun observeEnabled(): Flow<List<Reminder>> =
    dao.observeEnabled().map { rows -> rows.map { it.toDomain() } }

  override suspend fun byId(id: String): Reminder? = dao.byId(id)?.toDomain()

  /** Id em branco significa lembrete novo, e o id nasce aqui para o retorno ter o que devolver. */
  override suspend fun upsert(reminder: Reminder): String {
    val id = reminder.id.ifBlank { UUID.randomUUID().toString() }
    inTransaction {
      val existed = dao.byId(id) != null
      val entity = reminder.copy(id = id).toEntity().copy(updatedAt = clock.instant())
      dao.upsert(entity)
      val operation = if (existed) SyncOperation.UPDATE else SyncOperation.INSERT
      queue.enqueue(REMINDERS_ENTITY, entity.id, operation, entity.toSyncPayload())
    }
    return id
  }

  override suspend fun setEnabled(id: String, enabled: Boolean) = inTransaction {
    dao.setEnabled(id, enabled, clock.instant())
    dao.byId(id)?.let {
      queue.enqueue(REMINDERS_ENTITY, id, SyncOperation.UPDATE, it.toSyncPayload())
    }
  }

  override suspend fun delete(id: String) = inTransaction {
    val entity = dao.byId(id) ?: return@inTransaction
    dao.delete(id)
    queue.enqueue(REMINDERS_ENTITY, id, SyncOperation.DELETE, entity.toSyncPayload())
  }
}
