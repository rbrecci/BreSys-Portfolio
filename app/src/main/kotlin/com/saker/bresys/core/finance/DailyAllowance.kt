package com.saker.bresys.core.finance

import com.saker.bresys.core.data.FinanceAccount
import java.time.LocalDate
import java.time.YearMonth

data class DailyAllowance(
  val perDayCents: Long,
  val freeCents: Long,
  val daysLeft: Int,
) {
  val hasRoom: Boolean
    get() = freeCents > 0
}

// Nao subtrai a fatura do cartao: o saldo da corrente so cai quando a fatura e paga (docs/23, suposicao 5).
fun dailyAllowance(
  accounts: List<FinanceAccount>,
  subscriptionsPending: List<Subscription>,
  budgets: List<BudgetStatus>,
  today: LocalDate,
): DailyAllowance? {
  val balances = accounts.filter { it.type == "checking" }.mapNotNull { it.balanceCents }
  if (balances.isEmpty()) return null
  val pendingByCategory = subscriptionsPending.mapNotNull { subscription ->
    subscription.category?.let { it to subscription.monthlyCents }
  }.groupBy({ it.first }, { it.second }).mapValues { it.value.sum() }
  // a assinatura da categoria ja saiu do saldo acima, entao nao pode sair de novo como orcamento restante
  val budgetLeft = budgets.sumOf { budget ->
    maxOf(0L, budget.limitCents - budget.spentCents - (pendingByCategory[budget.category] ?: 0L))
  }
  val free = maxOf(0L, balances.sum() - subscriptionsPending.sumOf { it.monthlyCents } - budgetLeft)
  val daysLeft = maxOf(1, YearMonth.from(today).lengthOfMonth() - today.dayOfMonth + 1)
  return DailyAllowance(free / daysLeft, free, daysLeft)
}
