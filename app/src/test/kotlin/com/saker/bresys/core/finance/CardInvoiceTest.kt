package com.saker.bresys.core.finance

import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.data.FinanceAccount
import com.saker.bresys.core.data.FinanceCategory
import com.saker.bresys.core.data.FinanceTransaction
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CardInvoiceTest {
  private val categories = listOf(
    FinanceCategory("food", "alimentacao", "Alimentação", true),
    FinanceCategory("transfer", "transferencia", "Transferência", false),
  )

  @Test
  fun `compra no dia do fechamento fica na fatura que fecha e a seguinte abre a nova`() {
    val result = invoices(
      account(closeDay = 10), today = "2026-10-15",
      current = listOf(tx("a", "2026-10-10", -9_900), tx("b", "2026-10-11", -2_500), tx("c", "2026-10-14", -1_000)),
    ).single() as OpenInvoice.Projection

    assertEquals(3_500L, result.totalCents)
    assertEquals(26, result.daysToClose)
    assertEquals(false, result.closeEstimated)
    assertEquals(0, result.pendingCount)
  }

  @Test
  fun `fechamento no mes passado soma o mes anterior depois do fechamento mais o mes corrente`() {
    val result = invoices(
      account(closeDay = 28), today = "2026-10-13",
      current = listOf(tx("a", "2026-10-02", -1_000)),
      previous = listOf(tx("b", "2026-09-28", -7_000), tx("c", "2026-09-29", -3_000), tx("d", "2026-09-10", -8_000)),
    ).single() as OpenInvoice.Projection

    assertEquals(4_000L, result.totalCents)
    assertEquals(15, result.daysToClose)
  }

  @Test
  fun `mes anterior desconhecido com fechamento no mes passado pede atualizacao`() {
    val result = invoices(account(closeDay = 28, name = "Nu"), today = "2026-10-13", previousKnown = false).single()

    assertEquals(OpenInvoice.NeedsRefresh("Nu"), result)
  }

  @Test
  fun `mes anterior desconhecido com fechamento neste mes ainda projeta`() {
    val result = invoices(
      account(closeDay = 5), today = "2026-10-13", previousKnown = false,
      current = listOf(tx("a", "2026-10-07", -1_500)),
    ).single() as OpenInvoice.Projection

    assertEquals(1_500L, result.totalCents)
  }

  @Test
  fun `mes anterior conhecido e vazio soma so o mes corrente`() {
    val result = invoices(
      account(closeDay = 28), today = "2026-10-13",
      current = listOf(tx("a", "2026-10-02", -1_000)),
    ).single() as OpenInvoice.Projection

    assertEquals(1_000L, result.totalCents)
  }

  @Test
  fun `sem close_day estima vencimento menos sete dias e marca estimado`() {
    val result = invoices(
      account(dueDay = 20), today = "2026-10-15",
      current = listOf(tx("a", "2026-10-12", -1_000), tx("b", "2026-10-14", -2_000), tx("c", "2026-10-13", -5_000)),
    ).single() as OpenInvoice.Projection

    assertEquals(true, result.closeEstimated)
    assertEquals(2_000L, result.totalCents)
    assertEquals(29, result.daysToClose)
  }

  @Test
  fun `vencimento no dia 5 estima fechamento no dia 28`() {
    val result = invoices(
      account(dueDay = 5), today = "2026-10-15",
      current = listOf(tx("a", "2026-10-27", -1_000), tx("b", "2026-10-02", -2_000)),
      previous = listOf(tx("c", "2026-09-28", -4_000), tx("d", "2026-09-29", -8_000)),
    ).single() as OpenInvoice.Projection

    assertEquals(true, result.closeEstimated)
    assertEquals(11_000L, result.totalCents)
    assertEquals(13, result.daysToClose)
  }

  @Test
  fun `close_day vence o vencimento quando os dois existem`() {
    val result = invoices(account(closeDay = 10, dueDay = 20), today = "2026-10-15").single() as OpenInvoice.Projection

    assertEquals(false, result.closeEstimated)
    assertEquals(26, result.daysToClose)
  }

  @Test
  fun `sem close_day e sem vencimento nao gera projecao`() {
    val result = invoices(account(name = "Inter"), today = "2026-10-15").single()

    assertEquals(OpenInvoice.NoCloseDate("Inter"), result)
  }

  @Test
  fun `fechamento dia 31 em abril cai no dia 30`() {
    val result = invoices(
      account(closeDay = 31), today = "2026-05-02",
      current = listOf(tx("a", "2026-05-01", -1_000)),
      previous = listOf(tx("b", "2026-04-30", -9_000), tx("c", "2026-04-29", -7_000)),
    ).single() as OpenInvoice.Projection

    assertEquals(1_000L, result.totalCents)
    assertEquals(29, result.daysToClose)
  }

  @Test
  fun `fechamento 29 30 e 31 em fevereiro cai no ultimo dia do mes`() {
    for (day in listOf(29, 30, 31)) {
      val before = invoices(account(closeDay = day), today = "2027-02-15").single() as OpenInvoice.Projection
      assertEquals(day.toString(), 13, before.daysToClose)

      val onLastDay = invoices(
        account(closeDay = day), today = "2027-02-28",
        current = listOf(tx("a", "2027-02-28", -5_000)),
      ).single() as OpenInvoice.Projection
      assertEquals(day.toString(), 0L, onLastDay.totalCents)
      assertEquals(day.toString(), day, onLastDay.daysToClose)

      val after = invoices(
        account(closeDay = day), today = "2027-03-01",
        current = listOf(tx("b", "2027-03-01", -1_000)),
        previous = listOf(tx("c", "2027-02-28", -5_000)),
      ).single() as OpenInvoice.Projection
      assertEquals(day.toString(), 1_000L, after.totalCents)
    }
  }

  @Test
  fun `fechamento dia 31 em marco usa o fim de fevereiro como ultimo fechamento`() {
    val result = invoices(
      account(closeDay = 31), today = "2027-03-10",
      current = listOf(tx("a", "2027-03-05", -1_000)),
      previous = listOf(tx("b", "2027-02-28", -9_000)),
    ).single() as OpenInvoice.Projection

    assertEquals(1_000L, result.totalCents)
    assertEquals(21, result.daysToClose)
  }

  @Test
  fun `hoje e o dia do fechamento e a fatura aberta comeca vazia`() {
    val result = invoices(
      account(closeDay = 15), today = "2026-10-15",
      current = listOf(tx("a", "2026-10-15", -3_000), tx("b", "2026-10-01", -4_000)),
    ).single() as OpenInvoice.Projection

    assertEquals(0L, result.totalCents)
    assertEquals(31, result.daysToClose)
  }

  @Test
  fun `duas contas de cartao geram uma fatura por conta sem somar`() {
    val result = invoices(
      listOf(account(closeDay = 10, id = "one", name = "Um"), account(closeDay = 12, id = "two", name = "Dois")),
      today = "2026-10-15",
      current = listOf(tx("a", "2026-10-14", -1_000, accountId = "one"), tx("b", "2026-10-14", -4_000, accountId = "two")),
    )

    assertEquals(listOf(1_000L, 4_000L), result.map { (it as OpenInvoice.Projection).totalCents })
    assertEquals(listOf("Um", "Dois"), result.map { (it as OpenInvoice.Projection).accountName })
  }

  @Test
  fun `pendente entra e e contado`() {
    val result = invoices(
      account(closeDay = 10), today = "2026-10-15",
      current = listOf(tx("a", "2026-10-12", -1_000, pending = true), tx("b", "2026-10-13", -2_000)),
    ).single() as OpenInvoice.Projection

    assertEquals(3_000L, result.totalCents)
    assertEquals(1, result.pendingCount)
  }

  @Test
  fun `estorno valor zero e transferencia ficam fora`() {
    val result = invoices(
      account(closeDay = 10), today = "2026-10-15",
      current = listOf(
        tx("a", "2026-10-12", 5_000), tx("b", "2026-10-12", 0), tx("c", "2026-10-12", -9_000, categoryId = "transfer"),
        tx("d", "2026-10-12", -700, categoryId = "food"),
      ),
    ).single() as OpenInvoice.Projection

    assertEquals(700L, result.totalCents)
  }

  @Test
  fun `ignora transacao de outra conta e conta que nao e cartao`() {
    val result = invoices(
      listOf(account(closeDay = 10, id = "card"), account(closeDay = 10, id = "chk", type = "checking", name = "Corrente")),
      today = "2026-10-15",
      current = listOf(tx("a", "2026-10-12", -1_000, accountId = "card"), tx("b", "2026-10-12", -8_000, accountId = "chk")),
    )

    assertEquals(1, result.size)
    assertEquals(1_000L, (result.single() as OpenInvoice.Projection).totalCents)
  }

  @Test
  fun `data local decide o lado do fechamento e nao a data em UTC`() {
    val result = invoices(
      account(closeDay = 10), today = "2026-10-15",
      current = listOf(
        FinanceTransaction("late", "card", java.time.Instant.parse("2026-10-11T01:00:00Z"), -9_000, null, null, null, null, false),
        FinanceTransaction("next", "card", java.time.Instant.parse("2026-10-11T03:00:00Z"), -1_000, null, null, null, null, false),
      ),
    ).single() as OpenInvoice.Projection

    assertEquals(1_000L, result.totalCents)
  }

  @Test
  fun `sem contas de cartao a lista e vazia`() {
    assertTrue(invoices(emptyList(), today = "2026-10-15").isEmpty())
  }

  private fun account(
    closeDay: Int? = null, dueDay: Int? = null, id: String = "card", name: String = "Cartão", type: String = "credit_card",
  ) = FinanceAccount(id, name, type, null, null, dueDay, closeDay)

  private fun tx(
    id: String, date: String, cents: Long, accountId: String = "card", pending: Boolean = false, categoryId: String? = null,
  ) = FinanceTransaction(
    id, accountId, LocalDate.parse(date).atTime(12, 0).atZone(APP_ZONE).toInstant(), cents, null, null, categoryId, null, pending,
  )

  private fun invoices(
    account: FinanceAccount, today: String, current: List<FinanceTransaction> = emptyList(),
    previous: List<FinanceTransaction> = emptyList(), previousKnown: Boolean = true,
  ) = invoices(listOf(account), today, current, previous, previousKnown)

  private fun invoices(
    accounts: List<FinanceAccount>, today: String, current: List<FinanceTransaction> = emptyList(),
    previous: List<FinanceTransaction> = emptyList(), previousKnown: Boolean = true,
  ) = openInvoices(accounts, categories, current, previous, previousKnown, LocalDate.parse(today), APP_ZONE)
}
