package com.saker.bresys.core.finance

import com.saker.bresys.core.data.FinanceDashboard
import com.saker.bresys.core.data.FinanceTransaction
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import kotlin.math.abs

data class Subscription(
  val accountId: String?,
  val key: String,
  val name: String,
  val monthlyCents: Long,
  val lastChargeOn: LocalDate,
  val expectedDay: Int,
  // slug da categoria da linha mais recente, para o B5 nao contar duas vezes o que o orcamento ja reserva
  val category: String? = null,
)

data class DetectedSubscriptions(
  val subscriptions: List<Subscription>,
  val totalMonthlyCents: Long,
  // false em snapshot anterior a versao 2: so as marcadas do mes corrente aparecem
  val previousMonthKnown: Boolean,
)

// Mesma tolerancia e mesma folga de atraso do servidor (recurring.ts, docs/05-financas.md)
private const val LATE_GRACE_DAYS = 3L

private fun withinTolerance(amountCents: Long, monthlyCents: Long): Boolean =
  abs(amountCents - monthlyCents) * 10 <= monthlyCents

fun detectedSubscriptions(dashboard: FinanceDashboard, zone: ZoneId): DetectedSubscriptions {
  val marked = (dashboard.transactions + dashboard.previousMonth)
    .filter { it.recurring && it.amountCents < 0 && !it.pending }
    .mapNotNull { transaction ->
      normalizeMerchantKey(transaction.merchant, transaction.description)?.let { Triple(transaction.accountId, it, transaction) }
    }
  val slugs = dashboard.categories.associate { it.id to it.slug }
  val subscriptions = marked.groupBy { it.first to it.second }.map { (group, rows) ->
    val latest = rows.maxBy { it.third.occurredAt }.third
    val lastChargeOn = latest.occurredAt.atZone(zone).toLocalDate()
    Subscription(
      accountId = group.first,
      key = group.second,
      name = latest.merchant?.trim()?.ifEmpty { null } ?: latest.description.orEmpty().trim(),
      monthlyCents = -latest.amountCents,
      lastChargeOn = lastChargeOn,
      expectedDay = lastChargeOn.dayOfMonth,
      category = latest.categoryId?.let(slugs::get),
    )
  }.sortedWith(compareByDescending<Subscription> { it.monthlyCents }.thenBy { it.name })
  return DetectedSubscriptions(subscriptions, subscriptions.sumOf { it.monthlyCents }, dashboard.previousMonthKnown)
}

fun pendingThisMonth(
  subscriptions: List<Subscription>,
  current: List<FinanceTransaction>,
  today: LocalDate,
): List<Subscription> {
  val month = YearMonth.from(today)
  val charged = current.filter { it.amountCents < 0 && !it.pending }
    .mapNotNull { transaction ->
      normalizeMerchantKey(transaction.merchant, transaction.description)?.let { Triple(transaction.accountId, it, -transaction.amountCents) }
    }
  return subscriptions.filter { subscription ->
    val expected = month.atDay(minOf(subscription.expectedDay, month.lengthOfMonth()))
    expected >= today.minusDays(LATE_GRACE_DAYS) && charged.none {
      it.first == subscription.accountId && it.second == subscription.key && withinTolerance(it.third, subscription.monthlyCents)
    }
  }
}
