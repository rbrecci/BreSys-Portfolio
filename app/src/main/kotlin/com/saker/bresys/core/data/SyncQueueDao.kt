package com.saker.bresys.core.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface SyncQueueDao {
  @Insert
  suspend fun insert(entity: SyncEntryEntity): Long

  @Query("select * from sync_queue where state = 'PENDING' order by queued_at asc, id asc limit :limit")
  suspend fun pending(limit: Int): List<SyncEntryEntity>

  @Query("select * from sync_queue where entity = :entity and entity_id = :entityId order by id asc")
  suspend fun forIdentity(entity: String, entityId: String): List<SyncEntryEntity>

  @Query("update sync_queue set state = 'SUPERSEDED', last_error = :reason where id in (:ids) and state in ('PENDING', 'CONFLICT') and operation in ('INSERT', 'UPDATE')")
  suspend fun markSuperseded(ids: List<Long>, reason: String)

  @Query("update sync_queue set state = 'SYNCED', last_error = null where id in (:ids)")
  suspend fun markSynced(ids: List<Long>)

  /**
   * O estado continua `PENDING` de proposito: falha de envio e para tentar de
   * novo, e so conflito tira a entrada da fila de trabalho.
   */
  @Query("update sync_queue set attempts = attempts + 1, last_error = :error where id = :id")
  suspend fun markFailed(id: Long, error: String)

  /**
   * O oposto de `markFailed`: aqui o servidor respondeu, e respondeu que esta linha nao
   * entra do jeito que esta. Tirar do `PENDING` e o que impede uma entrada recusada por
   * formato de voltar em todo ciclo e derrubar o lote inteiro com ela.
   */
  @Query(
    "update sync_queue set state = 'CONFLICT', attempts = attempts + 1, last_error = :error where id = :id"
  )
  suspend fun markConflict(id: Long, error: String)

  /**
   * `attempts`, `queued_at` e `id` ficam como estao: as tentativas sao historico, e a
   * ordem da fila (inclusive a ordem entre tabelas) depende dos dois ultimos.
   */
  @Query("update sync_queue set state = 'PENDING', last_error = null where state = 'CONFLICT'")
  suspend fun requeueConflicts(): Int

  @Query("delete from sync_queue where entity = 'transactions' and entity_id = :transactionId and operation = 'UPDATE'")
  suspend fun deleteTransactionCategoryUpdates(transactionId: String)

  @Query("update sync_queue set state = 'PENDING', last_error = null where id = :id and entity = 'transactions' and operation = 'UPDATE' and state = 'CONFLICT'")
  suspend fun retryTransactionCategoryUpdate(id: Long): Int

  @Query("select count(*) from sync_queue where state = 'PENDING'")
  fun observePendingCount(): Flow<Int>

  @Query("select count(*) from sync_queue where state = 'CONFLICT'")
  fun observeConflictCount(): Flow<Int>
}
