package com.saker.bresys.core.finance

import com.saker.bresys.core.data.FinanceDashboard
import com.saker.bresys.core.data.FinanceTransaction
import com.saker.bresys.core.data.Item
import java.text.Normalizer
import kotlin.math.abs

const val DEBT_KIND = "debt"
const val DEBT_OWE_ME = "owe_me"
const val DEBT_I_OWE = "i_owe"

data class DebtSuggestion(val debt: Item, val transaction: FinanceTransaction)

data class DebtTotals(val owedToMeCents: Long, val iOweCents: Long)

private val combiningMarks = Regex("\\p{M}")
private val nonWord = Regex("[^\\p{L}\\p{N}]+")

private data class OpenDebt(val item: Item, val cents: Long, val direction: String)

// Valor ou direcao ilegivel tira a divida da conta: o formulario ja impede, entao so chega por dado antigo.
private fun openDebt(item: Item): OpenDebt? {
  if (item.kind != DEBT_KIND) return null
  val cents = item.data["amount"]?.toLongOrNull()?.takeIf { it > 0 } ?: return null
  val direction = item.data["direction"]?.takeIf { it == DEBT_OWE_ME || it == DEBT_I_OWE } ?: return null
  return OpenDebt(item, cents, direction)
}

fun debtTotals(debts: List<Item>): DebtTotals {
  val open = debts.mapNotNull(::openDebt)
  return DebtTotals(
    owedToMeCents = open.filter { it.direction == DEBT_OWE_ME }.sumOf { it.cents },
    iOweCents = open.filter { it.direction == DEBT_I_OWE }.sumOf { it.cents },
  )
}

private fun words(text: String?): Set<String> =
  Normalizer.normalize(text.orEmpty(), Normalizer.Form.NFD)
    .replace(combiningMarks, "")
    .lowercase()
    .split(nonWord)
    .filter { it.isNotEmpty() }
    .toSet()

/**
 * Sugere a baixa, nunca a faz. Sem `createdAt` no item nao da para filtrar por data, entao o valor
 * tem de ser exato: um pagamento parcial se resolve editando o valor da divida. Nome sem nenhum termo
 * de 2 letras nao casa com nada, senao a lista vazia de termos casaria com qualquer extrato.
 * Com varias transacoes iguais vale a mais recente, uma sugestao por divida.
 */
fun debtSuggestions(debts: List<Item>, dashboard: FinanceDashboard): List<DebtSuggestion> {
  val confirmed = (dashboard.transactions + dashboard.previousMonth).filter { !it.pending }
  return debts.mapNotNull(::openDebt).mapNotNull { debt ->
    val terms = words(debt.item.title).filter { it.length >= 2 }
    if (terms.isEmpty()) return@mapNotNull null
    confirmed
      .filter { transaction ->
        val signMatches = if (debt.direction == DEBT_OWE_ME) transaction.amountCents > 0 else transaction.amountCents < 0
        signMatches && abs(transaction.amountCents) == debt.cents &&
          (words(transaction.description).containsAll(terms) || words(transaction.merchant).containsAll(terms))
      }
      .maxByOrNull { it.occurredAt }
      ?.let { DebtSuggestion(debt.item, it) }
  }
}
