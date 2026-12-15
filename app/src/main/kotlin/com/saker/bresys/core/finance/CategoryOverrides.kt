package com.saker.bresys.core.finance

import com.saker.bresys.core.data.FinanceRepositoryState
import com.saker.bresys.core.data.FinanceTransaction
import com.saker.bresys.core.data.TransactionCategoryOverrideWithSync
import com.saker.bresys.core.data.TransactionCategoryOverrideState
import com.saker.bresys.core.data.readState

data class CategoryOverrideProjection(
  val state: FinanceRepositoryState,
  val choicesByTransaction: Map<String, TransactionCategoryOverrideWithSync>,
  val outsideMonth: List<TransactionCategoryOverrideWithSync>,
)

fun projectCategoryOverrides(
  state: FinanceRepositoryState,
  choices: List<TransactionCategoryOverrideWithSync>,
): CategoryOverrideProjection {
  val cached = state as? FinanceRepositoryState.Cached
  val visibleIds = cached?.dashboard?.transactions.orEmpty().map { it.id }.toSet()
  val visibleChoices = choices.filter { it.choice.transactionId in visibleIds }
    .associateBy { it.choice.transactionId }
  val choicesById = choices.associateBy { it.choice.transactionId }
  fun FinanceTransaction.withChoice(): FinanceTransaction {
    val choice = choicesById[id]?.choice ?: return this
    return copy(categoryId = choice.categoryId, categorySource = "manual", essential = choice.essential)
  }
  val projected = cached?.copy(dashboard = cached.dashboard.copy(
    transactions = cached.dashboard.transactions.map { it.withChoice() },
    previousMonth = cached.dashboard.previousMonth.map { it.withChoice() },
  )) ?: state
  return CategoryOverrideProjection(
    projected, visibleChoices,
    choices.filter { it.choice.transactionId !in visibleIds && it.readState() != TransactionCategoryOverrideState.SYNCED },
  )
}
