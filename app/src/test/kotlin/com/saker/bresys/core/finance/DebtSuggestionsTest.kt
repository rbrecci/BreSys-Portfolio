package com.saker.bresys.core.finance

import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.data.FinanceDashboard
import com.saker.bresys.core.data.FinanceTransaction
import com.saker.bresys.core.data.Item
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DebtSuggestionsTest {
  @Test
  fun `pix com o nome completo da pessoa sugere a baixa da divida que ela me deve`() {
    val suggestions = suggest(
      debts = listOf(debt("d1", "Ana Paula", 5_000)),
      current = listOf(tx("t1", "2026-10-10", 5_000, description = "Pix recebido ANA PAULA SOUZA")),
    )

    assertEquals(listOf("d1" to "t1"), suggestions.map { it.debt.id to it.transaction.id })
  }

  @Test
  fun `nome de uma palavra casa com palavra inteira e nao com pedaco de outra`() {
    val debts = listOf(debt("d1", "Ana", 5_000))

    assertEquals(1, suggest(debts, listOf(tx("t1", "2026-10-10", 5_000, description = "ANA PAULA SOUZA"))).size)
    assertTrue(suggest(debts, listOf(tx("t2", "2026-10-10", 5_000, description = "BANANA LTDA"))).isEmpty())
  }

  @Test
  fun `acento e caixa nao atrapalham nos dois lados`() {
    assertEquals(
      1,
      suggest(
        listOf(debt("d1", "João", 1_000)),
        listOf(tx("t1", "2026-10-10", 1_000, description = "PIX JOAO SILVA")),
      ).size,
    )
    assertEquals(
      1,
      suggest(
        listOf(debt("d1", "JOAO", 1_000)),
        listOf(tx("t1", "2026-10-10", 1_000, description = "Pix de João Silva")),
      ).size,
    )
  }

  @Test
  fun `todos os termos do nome precisam aparecer`() {
    val debts = listOf(debt("d1", "Ana Paula", 5_000))

    assertTrue(suggest(debts, listOf(tx("t1", "2026-10-10", 5_000, description = "ANA MARIA SOUZA"))).isEmpty())
    assertEquals(1, suggest(debts, listOf(tx("t2", "2026-10-10", 5_000, description = "PAULA DE ANA"))).size)
  }

  @Test
  fun `termo de uma letra e ignorado e nome sem termo valido nao casa com nada`() {
    val transactions = listOf(tx("t1", "2026-10-10", 5_000, description = "ANA PAULA SOUZA"))

    assertEquals(1, suggest(listOf(debt("d1", "Ana M", 5_000)), transactions).size)
    assertTrue(suggest(listOf(debt("d2", "A", 5_000)), transactions).isEmpty())
    assertTrue(suggest(listOf(debt("d3", "  ", 5_000)), transactions).isEmpty())
  }

  @Test
  fun `o nome pode estar no estabelecimento`() {
    val suggestions = suggest(
      listOf(debt("d1", "Carlos Souza", 2_000)),
      listOf(tx("t1", "2026-10-10", 2_000, merchant = "Carlos Souza", description = "Transferencia recebida")),
    )

    assertEquals(1, suggestions.size)
  }

  @Test
  fun `a direcao precisa bater com o sinal do valor`() {
    val income = tx("in", "2026-10-10", 5_000, description = "ANA")
    val outcome = tx("out", "2026-10-10", -5_000, description = "ANA")

    assertEquals(listOf("in"), suggest(listOf(debt("d1", "Ana", 5_000, "owe_me")), listOf(income, outcome)).map { it.transaction.id })
    assertEquals(listOf("out"), suggest(listOf(debt("d2", "Ana", 5_000, "i_owe")), listOf(income, outcome)).map { it.transaction.id })
  }

  @Test
  fun `o valor precisa ser exatamente o da divida`() {
    val debts = listOf(debt("d1", "Ana", 5_000))

    assertTrue(suggest(debts, listOf(tx("a", "2026-10-10", 4_999, description = "ANA"))).isEmpty())
    assertTrue(suggest(debts, listOf(tx("b", "2026-10-10", 5_001, description = "ANA"))).isEmpty())
    assertEquals(1, suggest(debts, listOf(tx("c", "2026-10-10", 5_000, description = "ANA"))).size)
  }

  @Test
  fun `transacao pendente nao sugere`() {
    val suggestions = suggest(
      listOf(debt("d1", "Ana", 5_000)),
      listOf(tx("t1", "2026-10-10", 5_000, description = "ANA", pending = true)),
    )

    assertTrue(suggestions.isEmpty())
  }

  @Test
  fun `o mes anterior tambem e procurado`() {
    val suggestions = suggest(
      listOf(debt("d1", "Ana", 5_000)),
      current = emptyList(),
      previous = listOf(tx("old", "2026-09-28", 5_000, description = "ANA")),
    )

    assertEquals(listOf("old"), suggestions.map { it.transaction.id })
  }

  @Test
  fun `com mais de uma transacao igual vale a mais recente`() {
    val suggestions = suggest(
      listOf(debt("d1", "Ana", 5_000)),
      current = listOf(tx("new", "2026-10-10", 5_000, description = "ANA")),
      previous = listOf(tx("old", "2026-09-28", 5_000, description = "ANA")),
    )

    assertEquals(listOf("new"), suggestions.map { it.transaction.id })
  }

  @Test
  fun `duas dividas da mesma pessoa e valor dao uma sugestao cada com a mesma transacao`() {
    val suggestions = suggest(
      listOf(debt("d1", "Ana", 5_000), debt("d2", "Ana", 5_000)),
      listOf(tx("t1", "2026-10-10", 5_000, description = "ANA")),
    )

    assertEquals(listOf("d1" to "t1", "d2" to "t1"), suggestions.map { it.debt.id to it.transaction.id })
  }

  @Test
  fun `divida sem valor valido, sem direcao valida ou de outro tipo e ignorada`() {
    val transactions = listOf(tx("t1", "2026-10-10", 5_000, description = "ANA"))
    val broken = listOf(
      Item("sem-valor", "debt", "Ana", mapOf("direction" to "owe_me")),
      Item("texto", "debt", "Ana", mapOf("amount" to "abc", "direction" to "owe_me")),
      Item("zero", "debt", "Ana", mapOf("amount" to "0", "direction" to "owe_me")),
      Item("negativo", "debt", "Ana", mapOf("amount" to "-5000", "direction" to "owe_me")),
      Item("sem-direcao", "debt", "Ana", mapOf("amount" to "5000")),
      Item("direcao-estranha", "debt", "Ana", mapOf("amount" to "5000", "direction" to "both")),
      Item("outro", "budget", "Ana", mapOf("amount" to "5000", "direction" to "owe_me")),
    )

    assertTrue(suggest(broken, transactions).isEmpty())
  }

  @Test
  fun `totais separam o que me devem do que eu devo e pulam divida quebrada`() {
    val totals = debtTotals(
      listOf(
        debt("a", "Ana", 5_000, "owe_me"),
        debt("b", "Bia", 1_250, "owe_me"),
        debt("c", "Caio", 3_000, "i_owe"),
        Item("quebrada", "debt", "Dani", mapOf("amount" to "abc", "direction" to "i_owe")),
        Item("outro", "budget", "Eva", mapOf("amount" to "9000", "direction" to "owe_me")),
      ),
    )

    assertEquals(6_250L, totals.owedToMeCents)
    assertEquals(3_000L, totals.iOweCents)
    assertEquals(DebtTotals(0, 0), debtTotals(emptyList()))
  }

  private fun suggest(
    debts: List<Item>,
    current: List<FinanceTransaction> = emptyList(),
    previous: List<FinanceTransaction> = emptyList(),
  ) = debtSuggestions(debts, FinanceDashboard(emptyList(), current, emptyList(), emptyList(), null, previous))

  private fun debt(id: String, person: String, cents: Long, direction: String = "owe_me") =
    Item(id, "debt", person, mapOf("amount" to cents.toString(), "direction" to direction))

  private fun tx(
    id: String,
    date: String,
    cents: Long,
    merchant: String? = null,
    description: String? = null,
    pending: Boolean = false,
  ) = FinanceTransaction(
    id, "acc", LocalDate.parse(date).atTime(12, 0).atZone(APP_ZONE).toInstant(), cents, description, merchant,
    null, null, pending,
  )
}
