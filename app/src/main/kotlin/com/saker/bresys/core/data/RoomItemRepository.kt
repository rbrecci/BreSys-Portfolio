package com.saker.bresys.core.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.Clock
import java.util.UUID

/** Nome da entidade na fila, igual ao nome da tabela no Postgres. */
internal const val ITEMS_ENTITY = "items"

class RoomItemRepository(
  private val dao: ItemDao,
  private val queue: SyncQueue,
  private val clock: Clock,
  private val inTransaction: suspend (suspend () -> Unit) -> Unit,
) : ItemRepository {

  override fun observeByKind(kind: String): Flow<List<Item>> =
    dao.observeByKind(kind).map { rows -> rows.map { it.toDomain() } }

  override fun observeDated(): Flow<List<Item>> =
    dao.observeDated().map { rows -> rows.map { it.toDomain() } }

  override suspend fun save(item: Item): String {
    require(item.repeat != ItemRepeat.DAYS || (item.repeatEvery ?: 0) > 0) {
      "Repeticao em dias exige repeatEvery maior que zero"
    }
    val id = item.id.ifBlank { UUID.randomUUID().toString() }
    inTransaction {
      val existing = dao.byId(id)
      val now = clock.instant()
      val entity = item.copy(id = id).toEntity(createdAt = existing?.createdAt ?: now, updatedAt = now)
      dao.upsert(entity)
      val operation = if (existing != null) SyncOperation.UPDATE else SyncOperation.INSERT
      queue.enqueue(ITEMS_ENTITY, id, operation, entity.toSyncPayload())
    }
    return id
  }

  override suspend fun archive(id: String) = inTransaction {
    val existing = dao.byId(id)
    if (existing == null || existing.archivedAt != null) return@inTransaction
    val now = clock.instant()
    dao.archive(id, archivedAt = now, updatedAt = now)
    queue.enqueue(
      ITEMS_ENTITY, id, SyncOperation.UPDATE,
      existing.copy(archivedAt = now, updatedAt = now).toSyncPayload(),
    )
  }

  override suspend fun delete(id: String) = inTransaction {
    val existing = dao.byId(id) ?: return@inTransaction
    dao.delete(id)
    queue.enqueue(ITEMS_ENTITY, id, SyncOperation.DELETE, existing.toSyncPayload())
  }
}
