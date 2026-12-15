package com.saker.bresys.core.finance

import com.saker.bresys.core.data.FinanceCategory
import com.saker.bresys.core.data.FinanceDashboard
import com.saker.bresys.core.data.FinanceTransaction
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EssentialShareTest {
  private val at = Instant.parse("2026-10-10T15:00:00Z")
  private val categories = listOf(
    FinanceCategory("food", "alimentacao", "Alimentação", true),
    FinanceCategory("fun", "lazer", "Lazer", false),
    FinanceCategory("transfer", "transferencia", "Transferência", false),
  )

  @Test
  fun `percentual essencial e a parte essencial sobre essencial mais superfluo`() {
    val share = essentialShare(dashboard(tx("a", -6_200, "food"), tx("b", -3_800, "fun")))!!

    assertEquals(6_200L, share.essentialCents)
    assertEquals(3_800L, share.superfluousCents)
    assertEquals(0L, share.unclassifiedCents)
    assertEquals(62, share.essentialPercent)
  }

  @Test
  fun `percentual arredonda para inteiro`() {
    assertEquals(67, essentialShare(dashboard(tx("a", -2_000, "food"), tx("b", -1_000, "fun")))!!.essentialPercent)
    assertEquals(33, essentialShare(dashboard(tx("a", -1_000, "food"), tx("b", -2_000, "fun")))!!.essentialPercent)
    assertEquals(13, essentialShare(dashboard(tx("a", -1_250, "food"), tx("b", -8_750, "fun")))!!.essentialPercent)
  }

  @Test
  fun `flag da transacao vence a da categoria`() {
    val share = essentialShare(dashboard(
      tx("a", -1_000, "food", essential = false),
      tx("b", -3_000, "fun", essential = true),
    ))!!

    assertEquals(3_000L, share.essentialCents)
    assertEquals(1_000L, share.superfluousCents)
  }

  @Test
  fun `saida sem categoria e sem flag fica sem classificacao e fora do percentual`() {
    val share = essentialShare(dashboard(tx("a", -5_000, "food"), tx("b", -12_000, null)))!!

    assertEquals(12_000L, share.unclassifiedCents)
    assertEquals(100, share.essentialPercent)
  }

  @Test
  fun `flag da transacao classifica mesmo sem categoria`() {
    val share = essentialShare(dashboard(tx("a", -5_000, null, essential = false), tx("b", -5_000, "food")))!!

    assertEquals(0L, share.unclassifiedCents)
    assertEquals(50, share.essentialPercent)
  }

  @Test
  fun `so saida sem classificacao devolve valor sem percentual`() {
    val share = essentialShare(dashboard(tx("a", -12_000, null)))!!

    assertEquals(12_000L, share.unclassifiedCents)
    assertNull(share.essentialPercent)
  }

  @Test
  fun `mes sem nenhuma saida devolve nulo`() {
    assertNull(essentialShare(dashboard()))
    assertNull(essentialShare(dashboard(tx("a", 9_000, "food"), tx("b", -500, "food", pending = true))))
  }

  @Test
  fun `ignora pendente valor nao negativo e transferencia`() {
    val share = essentialShare(dashboard(
      tx("a", -1_000, "food"),
      tx("b", -9_000, "fun", pending = true),
      tx("c", 4_000, "fun"),
      tx("d", 0, "fun"),
      tx("e", -7_000, "transfer"),
    ))!!

    assertEquals(1_000L, share.essentialCents)
    assertEquals(0L, share.superfluousCents)
    assertEquals(0L, share.unclassifiedCents)
  }

  @Test
  fun `transferencia por flag da transacao tambem fica fora`() {
    val share = essentialShare(dashboard(tx("a", -7_000, "transfer", essential = false), tx("b", -1_000, "fun")))!!

    assertEquals(1_000L, share.superfluousCents)
  }

  private fun tx(id: String, cents: Long, categoryId: String?, essential: Boolean? = null, pending: Boolean = false) =
    FinanceTransaction(id, "acc", at, cents, null, null, categoryId, null, pending, essential = essential)

  private fun dashboard(vararg transactions: FinanceTransaction) =
    FinanceDashboard(emptyList(), transactions.toList(), categories, emptyList(), null)
}
