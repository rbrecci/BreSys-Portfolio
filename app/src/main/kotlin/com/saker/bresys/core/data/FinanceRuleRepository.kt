package com.saker.bresys.core.data

import com.saker.bresys.core.finance.normalizeMerchantKey
import java.time.Clock
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// Uma entrada em CONFLICT (409) e a regra restaurada do servidor podem coexistir para o mesmo par.
// A restaurada (sem entrada na fila) e a que o servidor reconhece; empate vai para a mais recente.
private val canonicalOrder = compareByDescending<RuleWithSync> { it.rule.queueEntryId == null }
  .thenByDescending { it.rule.updatedAt }
  .thenBy { it.rule.id }

fun canonicalRule(candidates: List<RuleWithSync>): RuleWithSync? = candidates.minWithOrNull(canonicalOrder)

fun findRuleForPair(rules: List<RuleWithSync>, merchantKey: String, direction: String): RuleWithSync? =
  canonicalRule(rules.filter { it.rule.match["merchant_equals"] == merchantKey && it.rule.match["direction"] == direction })

interface FinanceRuleRepository {
  fun observe(): Flow<List<RuleWithSync>>
  suspend fun save(transactionId: String, categoryId: String)
}

class RoomFinanceRuleRepository(
  private val rules: RuleDao,
  private val queue: SyncQueueDao,
  private val clock: Clock,
  private val readSnapshot: suspend () -> FinanceRepositoryState,
  private val inTransaction: suspend (suspend () -> Unit) -> Unit,
) : FinanceRuleRepository {
  override fun observe(): Flow<List<RuleWithSync>> = rules.observeAll()

  override suspend fun save(transactionId: String, categoryId: String) {
    inTransaction {
      val snapshot = readSnapshot() as? FinanceRepositoryState.Cached
        ?: error("Atualize as contas antes de criar uma regra.")
      val transaction = snapshot.dashboard.transactions.singleOrNull { it.id == transactionId }
        ?: error("Transação indisponível no extrato deste mês.")
      check(!transaction.pending) { "Disponível após a confirmação do banco." }
      val category = snapshot.dashboard.categories.singleOrNull { it.id == categoryId }
        ?: error("Categoria indisponível. Atualize as contas.")
      val merchantKey = normalizeMerchantKey(transaction.merchant)
        ?: error("Esta transação não tem estabelecimento para criar uma regra.")
      // valor zero: o cache nao guarda o tipo DEBIT/CREDIT, entao a direcao nao existe
      val direction = when {
        transaction.amountCents < 0 -> "expense"
        transaction.amountCents > 0 -> "income"
        else -> error("Transação de valor zero não tem direção para criar uma regra.")
      }

      val existing = findRuleForPair(rules.observeAll().first(), merchantKey, direction)?.rule
      if (existing != null && existing.enabled && existing.action["set_category"] == category.slug) {
        return@inTransaction
      }

      val now = clock.instant()
      val id = existing?.id ?: UUID.randomUUID().toString()
      val createdAt = existing?.createdAt ?: now
      val name = "Estabelecimento ${transaction.merchant!!.trim()}"
      val payload = buildJsonObject {
        put("id", id)
        put("name", name)
        put("enabled", true)
        put("priority", RULE_PRIORITY)
        put("match", buildJsonObject {
          put("merchant_equals", merchantKey)
          put("direction", direction)
        })
        put("action", buildJsonObject { put("set_category", category.slug) })
        put("created_at", createdAt.toString())
      }.toString()
      val queueId = queue.insert(SyncEntryEntity(
        entity = "rules", entityId = id,
        operation = (if (existing == null) SyncOperation.INSERT else SyncOperation.UPDATE).name,
        payload = payload, state = SyncState.PENDING.name, attempts = 0, lastError = null, queuedAt = now,
      ))
      rules.upsert(RuleEntity(
        id = id, name = name, enabled = true, priority = RULE_PRIORITY,
        match = mapOf("merchant_equals" to merchantKey, "direction" to direction),
        action = mapOf("set_category" to category.slug),
        createdAt = createdAt, updatedAt = now, queueEntryId = queueId,
      ))
    }
  }

  private companion object {
    const val RULE_PRIORITY = 100
  }
}
