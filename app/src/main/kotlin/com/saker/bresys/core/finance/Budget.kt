package com.saker.bresys.core.finance

import com.saker.bresys.core.data.FinanceDashboard
import com.saker.bresys.core.data.Item
import java.time.YearMonth

const val BUDGET_KIND = "budget"

private const val WARN_PERCENT = 80
private const val LIMIT_PERCENT = 100

data class BudgetStatus(
  val item: Item,
  val category: String,
  val spentCents: Long,
  val limitCents: Long,
) {
  val percent: Int
    get() = (spentCents * 100 / limitCents).toInt()

  /** 0 abaixo de 80%, depois 80 e 100. */
  val level: Int
    get() = when {
      percent >= LIMIT_PERCENT -> LIMIT_PERCENT
      percent >= WARN_PERCENT -> WARN_PERCENT
      else -> 0
    }
}

/**
 * A chave leva o primeiro dia do mes porque a poda da agenda le uma data completa no penultimo
 * trecho (`AgendaPlanner.occurrenceOf`): com `itemId:2026-10:80` a chave sumiria a cada varredura.
 */
data class BudgetNotice(
  val item: Item,
  val month: YearMonth,
  val threshold: Int,
  val spentCents: Long,
  val limitCents: Long,
) {
  val key: String
    get() = "${item.id}:${month.atDay(1)}:$threshold"

  val percent: Int
    get() = (spentCents * 100 / limitCents).toInt()
}

// Mesmas exclusoes de calculateFinanceTotals: pendente, valor nao negativo e transferencia.
// Saida sem categoria resolvida nao pertence a orcamento nenhum, e o dinheiro em especie nao tem categoria.
fun budgetStatuses(budgets: List<Item>, dashboard: FinanceDashboard): List<BudgetStatus> {
  val slugs = dashboard.categories.associate { it.id to it.slug }
  val spentBySlug = HashMap<String, Long>()
  dashboard.transactions.forEach { transaction ->
    if (transaction.pending || transaction.amountCents >= 0) return@forEach
    val slug = transaction.categoryId?.let(slugs::get) ?: return@forEach
    if (slug == "transferencia") return@forEach
    spentBySlug[slug] = (spentBySlug[slug] ?: 0L) - transaction.amountCents
  }
  return budgets.mapNotNull { item ->
    if (item.kind != BUDGET_KIND) return@mapNotNull null
    val category = item.data["category"]?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
    val limit = item.data["limit"]?.toLongOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
    BudgetStatus(item, category, spentBySlug[category] ?: 0L, limit)
  }
}

/** Um aviso por orcamento, do maior limiar atingido: quem ja passou de 100 nunca recebe o de 80 junto. */
fun budgetNotices(statuses: List<BudgetStatus>, month: YearMonth): List<BudgetNotice> =
  statuses.mapNotNull { status ->
    if (status.level == 0) null
    else BudgetNotice(status.item, month, status.level, status.spentCents, status.limitCents)
  }
