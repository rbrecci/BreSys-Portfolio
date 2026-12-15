package com.saker.bresys.core.finance

import com.saker.bresys.core.data.FinanceCategory
import com.saker.bresys.core.data.FinanceDashboard
import com.saker.bresys.core.data.FinanceTransaction
import com.saker.bresys.core.data.Item
import com.saker.bresys.core.items.AgendaPlanner
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BudgetTest {
  private val at = Instant.parse("2026-10-10T15:00:00Z")
  private val october = YearMonth.of(2026, 10)
  private val categories = listOf(
    FinanceCategory("c-groc", "groceries", "Mercado", true),
    FinanceCategory("c-fun", "leisure", "Lazer", false),
    FinanceCategory("c-transfer", "transferencia", "Transferência", false),
  )

  @Test
  fun `gasto do mes soma as saidas confirmadas da categoria do orcamento`() {
    val status = budgetStatuses(
      listOf(budget("b", "groceries", "50000")),
      dashboard(tx("a", -20_000, "c-groc"), tx("b", -5_000, "c-groc"), tx("c", -9_000, "c-fun")),
    ).single()

    assertEquals(25_000L, status.spentCents)
    assertEquals(50_000L, status.limitCents)
    assertEquals(50, status.percent)
    assertEquals(0, status.level)
  }

  @Test
  fun `ignora pendente valor nao negativo transferencia e transacao sem categoria`() {
    val status = budgetStatuses(
      listOf(budget("b", "groceries", "10000")),
      dashboard(
        tx("a", -1_000, "c-groc"),
        tx("b", -9_000, "c-groc", pending = true),
        tx("c", 4_000, "c-groc"),
        tx("d", 0, "c-groc"),
        tx("e", -7_000, "c-transfer"),
        tx("f", -6_000, null),
        tx("g", -3_000, "categoria-que-nao-existe"),
      ),
    ).single()

    assertEquals(1_000L, status.spentCents)
  }

  @Test
  fun `orcamento de transferencia nao conta nada`() {
    val status = budgetStatuses(listOf(budget("b", "transferencia", "10000")), dashboard(tx("a", -7_000, "c-transfer")))
      .single()

    assertEquals(0L, status.spentCents)
  }

  @Test
  fun `percentual e divisao inteira e os niveis comecam em 80 e 100`() {
    fun levelOf(spent: Long): Pair<Int, Int> {
      val status = budgetStatuses(listOf(budget("b", "groceries", "10000")), dashboard(tx("a", -spent, "c-groc"))).single()
      return status.percent to status.level
    }

    assertEquals(0 to 0, levelOf(1))
    assertEquals(79 to 0, levelOf(7_999))
    assertEquals(80 to 80, levelOf(8_000))
    assertEquals(99 to 80, levelOf(9_999))
    assertEquals(100 to 100, levelOf(10_000))
    assertEquals(105 to 100, levelOf(10_500))
  }

  @Test
  fun `sem nenhuma saida o gasto e zero e o nivel nenhum`() {
    val status = budgetStatuses(listOf(budget("b", "groceries", "10000")), dashboard()).single()

    assertEquals(0L, status.spentCents)
    assertEquals(0, status.level)
  }

  @Test
  fun `item sem limite valido ou sem categoria e ignorado`() {
    val statuses = budgetStatuses(
      listOf(
        budget("ok", "groceries", "10000"),
        Item("sem-limite", "budget", "Sem limite", mapOf("category" to "groceries")),
        budget("texto", "groceries", "dez"),
        budget("zero", "groceries", "0"),
        budget("negativo", "groceries", "-500"),
        Item("sem-categoria", "budget", "Sem categoria", mapOf("limit" to "10000")),
        budget("categoria-vazia", " ", "10000"),
        Item("outro-tipo", "document", "Outro tipo", mapOf("category" to "groceries", "limit" to "10000")),
      ),
      dashboard(tx("a", -1_000, "c-groc")),
    )

    assertEquals(listOf("ok"), statuses.map { it.item.id })
  }

  @Test
  fun `aviso so sai do maior limiar atingido`() {
    val statuses = budgetStatuses(
      listOf(budget("quase", "groceries", "10000"), budget("estourado", "leisure", "10000"), budget("calmo", "other", "10000")),
      dashboard(tx("a", -8_500, "c-groc"), tx("b", -10_500, "c-fun")),
    )

    val notices = budgetNotices(statuses, october)

    assertEquals(listOf("quase" to 80, "estourado" to 100), notices.map { it.item.id to it.threshold })
    assertEquals(8_500L, notices.first().spentCents)
    assertEquals(10_000L, notices.first().limitCents)
  }

  @Test
  fun `primeiro contato ja em 105 por cento gera so o aviso de 100`() {
    val statuses = budgetStatuses(listOf(budget("b", "groceries", "10000")), dashboard(tx("a", -10_500, "c-groc")))

    assertEquals(listOf(100), budgetNotices(statuses, october).map { it.threshold })
  }

  @Test
  fun `85 por cento avisado e depois 101 gera chave diferente`() {
    val items = listOf(budget("b", "groceries", "10000"))
    val at85 = budgetNotices(budgetStatuses(items, dashboard(tx("a", -8_500, "c-groc"))), october).single()
    val at101 = budgetNotices(budgetStatuses(items, dashboard(tx("a", -10_100, "c-groc"))), october).single()
    val kept = setOf(at85.key)

    assertEquals("b:2026-10-01:80", at85.key)
    assertEquals("b:2026-10-01:100", at101.key)
    assertTrue(at101.key !in kept)
  }

  @Test
  fun `limite elevado depois do aviso de 100 nao repete o mesmo limiar no mes`() {
    val first = budgetNotices(
      budgetStatuses(listOf(budget("b", "groceries", "10000")), dashboard(tx("a", -10_500, "c-groc"))),
      october,
    ).single()
    val raised = budgetNotices(
      budgetStatuses(listOf(budget("b", "groceries", "50000")), dashboard(tx("a", -10_500, "c-groc"))),
      october,
    )
    val later = budgetNotices(
      budgetStatuses(listOf(budget("b", "groceries", "50000")), dashboard(tx("a", -50_500, "c-groc"))),
      october,
    ).single()

    assertTrue(raised.isEmpty())
    assertEquals(first.key, later.key)
  }

  @Test
  fun `dois orcamentos da mesma categoria avisam cada um com o mesmo gasto`() {
    val statuses = budgetStatuses(
      listOf(budget("a", "groceries", "10000"), budget("b", "groceries", "20000")),
      dashboard(tx("t", -9_000, "c-groc")),
    )

    val notices = budgetNotices(statuses, october)

    assertEquals(listOf("a:2026-10-01:80"), notices.map { it.key })
    val both = budgetNotices(
      budgetStatuses(
        listOf(budget("a", "groceries", "10000"), budget("b", "groceries", "9000")),
        dashboard(tx("t", -9_000, "c-groc")),
      ),
      october,
    )
    assertEquals(listOf("a:2026-10-01:80", "b:2026-10-01:100"), both.map { it.key })
    assertEquals(setOf(9_000L), both.map { it.spentCents }.toSet())
  }

  @Test
  fun `mes novo muda a chave e avisa de novo`() {
    val statuses = budgetStatuses(listOf(budget("b", "groceries", "10000")), dashboard(tx("a", -8_500, "c-groc")))

    val inOctober = budgetNotices(statuses, YearMonth.of(2026, 10)).single()
    val november = budgetNotices(statuses, YearMonth.of(2026, 11)).single()

    assertNotEquals(inOctober.key, november.key)
    assertEquals("b:2026-11-01:80", november.key)
  }

  @Test
  fun `a chave de orcamento sobrevive a poda durante o mes e some depois da retencao`() {
    val notice = budgetNotices(
      budgetStatuses(listOf(budget("b", "groceries", "10000")), dashboard(tx("a", -8_500, "c-groc"))),
      october,
    ).single()
    val keys = setOf(notice.key)

    assertEquals(keys, AgendaPlanner.retainedKeys(keys, LocalDate.of(2026, 10, 1)))
    assertEquals(keys, AgendaPlanner.retainedKeys(keys, LocalDate.of(2026, 10, 31)))
    assertEquals(keys, AgendaPlanner.retainedKeys(keys, LocalDate.of(2026, 11, 30)))
    assertEquals(emptySet<String>(), AgendaPlanner.retainedKeys(keys, LocalDate.of(2026, 12, 1)))
  }

  private fun budget(id: String, category: String, limit: String) =
    Item(id, "budget", "Orçamento $id", mapOf("category" to category, "limit" to limit))

  private fun tx(id: String, cents: Long, categoryId: String?, pending: Boolean = false) =
    FinanceTransaction(id, "acc", at, cents, null, null, categoryId, null, pending)

  private fun dashboard(vararg transactions: FinanceTransaction) =
    FinanceDashboard(emptyList(), transactions.toList(), categories, emptyList(), null)
}
