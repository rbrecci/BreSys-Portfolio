package com.saker.bresys.core.finance

import com.saker.bresys.core.data.FinanceAccount
import com.saker.bresys.core.data.Item
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DailyAllowanceTest {
  private val today = LocalDate.of(2026, 10, 21)

  @Test
  fun `sem orcamentos e sem assinaturas o saldo e dividido pelos dias que faltam contando hoje`() {
    val result = dailyAllowance(listOf(account("a", 110_000)), emptyList(), emptyList(), today)!!

    assertEquals(11, result.daysLeft)
    assertEquals(110_000L, result.freeCents)
    assertEquals(10_000L, result.perDayCents)
  }

  @Test
  fun `ultimo dia do mes divide por um`() {
    val result = dailyAllowance(listOf(account("a", 30_000)), emptyList(), emptyList(), LocalDate.of(2026, 10, 31))!!

    assertEquals(1, result.daysLeft)
    assertEquals(30_000L, result.perDayCents)
  }

  @Test
  fun `assinatura pendente sai do saldo`() {
    val result = dailyAllowance(listOf(account("a", 110_000)), listOf(subscription(20_000)), emptyList(), today)!!

    assertEquals(90_000L, result.freeCents)
    assertEquals(8_181L, result.perDayCents)
  }

  @Test
  fun `orcamento desconta o que falta gastar`() {
    val result = dailyAllowance(listOf(account("a", 110_000)), emptyList(), listOf(budget("groceries", spent = 30_000, limit = 50_000)), today)!!

    assertEquals(90_000L, result.freeCents)
  }

  @Test
  fun `assinatura da categoria orcada nao e contada duas vezes`() {
    val result = dailyAllowance(
      listOf(account("a", 110_000)),
      listOf(subscription(20_000, category = "leisure")),
      listOf(budget("leisure", spent = 10_000, limit = 50_000)),
      today,
    )!!

    // saldo 110000 - assinatura 20000 - (falta 40000 do orcamento - 20000 da assinatura)
    assertEquals(70_000L, result.freeCents)
  }

  @Test
  fun `assinatura maior que o que falta no orcamento zera o orcamento sem ficar negativo`() {
    val result = dailyAllowance(
      listOf(account("a", 110_000)),
      listOf(subscription(20_000, category = "leisure")),
      listOf(budget("leisure", spent = 45_000, limit = 50_000)),
      today,
    )!!

    assertEquals(90_000L, result.freeCents)
  }

  @Test
  fun `assinatura sem categoria nao abate orcamento nenhum`() {
    val result = dailyAllowance(
      listOf(account("a", 110_000)),
      listOf(subscription(20_000, category = null)),
      listOf(budget("leisure", spent = 10_000, limit = 50_000)),
      today,
    )!!

    assertEquals(50_000L, result.freeCents)
  }

  @Test
  fun `orcamento estourado contribui zero`() {
    val result = dailyAllowance(listOf(account("a", 110_000)), emptyList(), listOf(budget("groceries", spent = 70_000, limit = 50_000)), today)!!

    assertEquals(110_000L, result.freeCents)
  }

  @Test
  fun `saldo menor que o comprometido nao fica negativo`() {
    val result = dailyAllowance(listOf(account("a", 10_000)), listOf(subscription(20_000)), emptyList(), today)!!

    assertEquals(0L, result.freeCents)
    assertEquals(0L, result.perDayCents)
    assertTrue(!result.hasRoom)
  }

  @Test
  fun `so conta corrente com saldo conhecido entra`() {
    val result = dailyAllowance(
      listOf(
        account("a", 50_000),
        account("b", null),
        account("c", 900_000, type = "savings"),
        account("d", 800_000, type = "credit_card"),
        account("e", 700_000, type = "other"),
        account("f", 20_000),
      ),
      emptyList(),
      emptyList(),
      today,
    )!!

    assertEquals(70_000L, result.freeCents)
  }

  @Test
  fun `sem conta corrente com saldo devolve nulo`() {
    assertNull(dailyAllowance(emptyList(), emptyList(), emptyList(), today))
    assertNull(dailyAllowance(listOf(account("a", null), account("b", 5_000, type = "savings")), emptyList(), emptyList(), today))
  }

  @Test
  fun `saldo negativo de conta corrente entra na soma e nao deixa folga`() {
    val result = dailyAllowance(listOf(account("a", -5_000), account("b", 2_000)), emptyList(), emptyList(), today)!!

    assertEquals(0L, result.freeCents)
    assertTrue(!result.hasRoom)
  }

  private fun account(id: String, balance: Long?, type: String = "checking") =
    FinanceAccount(id, id, type, balance, null, null)

  private fun subscription(monthly: Long, category: String? = null) = Subscription(
    accountId = "a",
    key = "k$monthly",
    name = "Assinatura",
    monthlyCents = monthly,
    lastChargeOn = LocalDate.of(2026, 9, 25),
    expectedDay = 25,
    category = category,
  )

  private fun budget(category: String, spent: Long, limit: Long) = BudgetStatus(
    item = Item("b-$category", BUDGET_KIND, category),
    category = category,
    spentCents = spent,
    limitCents = limit,
  )
}
