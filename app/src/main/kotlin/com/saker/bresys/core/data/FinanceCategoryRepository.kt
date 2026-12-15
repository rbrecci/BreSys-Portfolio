package com.saker.bresys.core.data

import java.time.Clock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

interface FinanceCategoryRepository {
  fun observe(): Flow<List<TransactionCategoryOverrideWithSync>>
  suspend fun save(transactionId: String, categoryId: String)
  suspend fun retry(transactionId: String)
}

class RoomFinanceCategoryRepository(
  private val choices: TransactionCategoryOverrideDao,
  private val queue: SyncQueueDao,
  private val clock: Clock,
  private val readSnapshot: suspend () -> FinanceRepositoryState,
  private val inTransaction: suspend (suspend () -> Unit) -> Unit,
) : FinanceCategoryRepository {
  override fun observe(): Flow<List<TransactionCategoryOverrideWithSync>> = choices.observeAll()

  override suspend fun save(transactionId: String, categoryId: String) {
    inTransaction {
      val snapshot = readSnapshot() as? FinanceRepositoryState.Cached
        ?: error("Atualize as contas antes de escolher uma categoria.")
      val transaction = snapshot.dashboard.transactions.singleOrNull { it.id == transactionId }
        ?: error("Transação indisponível no extrato deste mês.")
      check(!transaction.pending) { "Disponível após a confirmação do banco." }
      val category = snapshot.dashboard.categories.singleOrNull { it.id == categoryId }
        ?: error("Categoria indisponível. Atualize as contas.")
      if (choices.byId(transactionId)?.categoryId == categoryId) return@inTransaction

      val now = clock.instant()
      val payload = buildJsonObject {
        put("category_id", category.id)
        put("category_source", "manual")
        put("essential", category.essential)
      }.toString()
      queue.deleteTransactionCategoryUpdates(transactionId)
      val queueId = queue.insert(SyncEntryEntity(
        entity = "transactions", entityId = transactionId, operation = SyncOperation.UPDATE.name,
        payload = payload, state = SyncState.PENDING.name, attempts = 0, lastError = null, queuedAt = now,
      ))
      choices.upsert(TransactionCategoryOverrideEntity(
        transactionId, category.id, category.slug, category.name, category.essential, queueId, now,
      ))
    }
  }

  override suspend fun retry(transactionId: String) {
    inTransaction {
      val current = choices.observeAll().first().singleOrNull { it.choice.transactionId == transactionId }
        ?: error("Escolha de categoria não encontrada neste aparelho.")
      check(current.readState() != TransactionCategoryOverrideState.INVALID_INTEGRITY) {
        "Não foi possível localizar o envio desta escolha. Consulte o Diagnóstico."
      }
      queue.retryTransactionCategoryUpdate(current.choice.queueEntryId)
    }
  }
}
