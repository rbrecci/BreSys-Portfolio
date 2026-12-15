package com.saker.bresys.core.finance

import com.saker.bresys.core.data.FinanceDashboard

data class EssentialShare(
  val essentialCents: Long,
  val superfluousCents: Long,
  val unclassifiedCents: Long,
) {
  // null quando nada foi classificado: o percentual sairia de uma divisao por zero
  val essentialPercent: Int?
    get() {
      val classified = essentialCents + superfluousCents
      if (classified == 0L) return null
      return ((essentialCents * 100 + classified / 2) / classified).toInt()
    }
}

// Mesmas exclusoes de calculateFinanceTotals: pendente, valor nao negativo e transferencia.
// Nulo so quando o mes nao tem saida bancaria nenhuma.
fun essentialShare(dashboard: FinanceDashboard): EssentialShare? {
  val categories = dashboard.categories.associateBy { it.id }
  var essential = 0L
  var superfluous = 0L
  var unclassified = 0L
  var any = false
  dashboard.transactions.forEach { transaction ->
    if (transaction.pending || transaction.amountCents >= 0) return@forEach
    val category = transaction.categoryId?.let(categories::get)
    if (category?.slug == "transferencia") return@forEach
    any = true
    val expenseCents = -transaction.amountCents
    when (transaction.essential ?: category?.essential) {
      true -> essential += expenseCents
      false -> superfluous += expenseCents
      null -> unclassified += expenseCents
    }
  }
  return if (any) EssentialShare(essential, superfluous, unclassified) else null
}
