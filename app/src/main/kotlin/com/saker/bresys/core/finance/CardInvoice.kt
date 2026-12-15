package com.saker.bresys.core.finance

import com.saker.bresys.core.data.FinanceAccount
import com.saker.bresys.core.data.FinanceCategory
import com.saker.bresys.core.data.FinanceTransaction
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit

sealed interface OpenInvoice {
  data class Projection(
    val accountName: String,
    val totalCents: Long,
    val pendingCount: Int,
    val daysToClose: Int,
    val closeEstimated: Boolean,
  ) : OpenInvoice

  data class NoCloseDate(val accountName: String) : OpenInvoice

  // o ultimo fechamento caiu no mes passado e o app ainda nao leu esse mes
  data class NeedsRefresh(val accountName: String) : OpenInvoice
}

// Fechamento estimado: Pluggy nem sempre manda balanceCloseDate, e o vencimento fica uns 7 dias depois.
private fun estimatedCloseDay(dueDay: Int): Int = (dueDay - 7).let { if (it < 1) it + 30 else it }

private fun dayIn(month: YearMonth, day: Int): LocalDate = month.atDay(minOf(day, month.lengthOfMonth()))

fun openInvoices(
  accounts: List<FinanceAccount>,
  categories: List<FinanceCategory>,
  current: List<FinanceTransaction>,
  previous: List<FinanceTransaction>,
  previousKnown: Boolean,
  today: LocalDate,
  zone: ZoneId,
): List<OpenInvoice> {
  val transferIds = categories.filter { it.slug == "transferencia" }.map { it.id }.toSet()
  val charges = current + previous
  return accounts.filter { it.type == "credit_card" }.map { account ->
    val closeDay = account.closeDay ?: account.dueDay?.let(::estimatedCloseDay)
      ?: return@map OpenInvoice.NoCloseDate(account.name)
    val month = YearMonth.from(today)
    val thisMonthClose = dayIn(month, closeDay)
    val lastClose = if (thisMonthClose <= today) thisMonthClose else dayIn(month.minusMonths(1), closeDay)
    val nextClose = if (thisMonthClose > today) thisMonthClose else dayIn(month.plusMonths(1), closeDay)
    if (!previousKnown && YearMonth.from(lastClose) != month) return@map OpenInvoice.NeedsRefresh(account.name)
    val open = charges.filter {
      it.accountId == account.id && it.amountCents < 0 && it.categoryId !in transferIds &&
        it.occurredAt.atZone(zone).toLocalDate() > lastClose
    }
    OpenInvoice.Projection(
      account.name,
      open.sumOf { -it.amountCents },
      open.count { it.pending },
      ChronoUnit.DAYS.between(today, nextClose).toInt(),
      account.closeDay == null,
    )
  }
}
