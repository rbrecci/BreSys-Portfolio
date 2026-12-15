package com.saker.bresys.core.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.Clock

class RoomSyncQueue(
  private val dao: SyncQueueDao,
  private val clock: Clock,
) : SyncQueue {

  override suspend fun enqueue(
    entity: String,
    entityId: String,
    operation: SyncOperation,
    payload: String,
  ) {
    dao.insert(
      SyncEntryEntity(
        entity = entity,
        entityId = entityId,
        operation = operation.name,
        payload = payload,
        state = SyncState.PENDING.name,
        attempts = 0,
        lastError = null,
        queuedAt = clock.instant(),
      ),
    )
  }

  override suspend fun pending(limit: Int): List<SyncEntry> =
    dao.pending(limit).map { it.toDomain() }

  override suspend fun markSynced(ids: List<Long>) {
    if (ids.isNotEmpty()) dao.markSynced(ids)
  }

  override suspend fun markFailed(id: Long, error: String) = dao.markFailed(id, error)

  override suspend fun markConflict(id: Long, error: String) = dao.markConflict(id, error)

  override suspend fun requeueConflicts(): Int = dao.requeueConflicts()

  override fun observePendingCount(): Flow<Int> = dao.observePendingCount()

  override fun observeConflictCount(): Flow<Int> = dao.observeConflictCount()
}
