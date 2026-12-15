package com.saker.bresys.core.finance

import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.data.FinanceCategory
import com.saker.bresys.core.data.FinanceDashboard
import com.saker.bresys.core.data.FinanceTransaction
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionsTest {
  @Test
  fun `agrupa as marcadas dos dois meses por conta e estabelecimento e usa a linha mais recente`() {
    val result = detected(
      current = listOf(tx("a", "2026-10-05", -3_990, merchant = "Netflix", recurring = true)),
      previous = listOf(tx("b", "2026-09-05", -3_790, merchant = "NETFLIX", recurring = true)),
    )

    val netflix = result.subscriptions.single()
    assertEquals("Netflix", netflix.name)
    assertEquals(3_990L, netflix.monthlyCents)
    assertEquals(LocalDate.parse("2026-10-05"), netflix.lastChargeOn)
    assertEquals(5, netflix.expectedDay)
    assertEquals(3_990L, result.totalMonthlyCents)
  }

  @Test
  fun `ordena por valor decrescente e soma o total mensal`() {
    val result = detected(
      current = listOf(
        tx("a", "2026-10-05", -1_990, merchant = "Spotify", recurring = true),
        tx("b", "2026-10-07", -5_500, merchant = "Academia", recurring = true),
        tx("c", "2026-10-09", -3_990, merchant = "Netflix", recurring = true),
      ),
    )

    assertEquals(listOf("Academia", "Netflix", "Spotify"), result.subscriptions.map { it.name })
    assertEquals(11_480L, result.totalMonthlyCents)
  }

  @Test
  fun `linha nao marcada entrada e pendente ficam fora`() {
    val result = detected(
      current = listOf(
        tx("a", "2026-10-05", -1_000, merchant = "Solta"),
        tx("b", "2026-10-05", 2_000, merchant = "Estorno", recurring = true),
        tx("c", "2026-10-05", -3_000, merchant = "Aguardando", recurring = true, pending = true),
      ),
    )

    assertTrue(result.subscriptions.isEmpty())
    assertEquals(0L, result.totalMonthlyCents)
  }

  @Test
  fun `merchant nulo cai para a descricao como no servidor`() {
    val result = detected(
      current = listOf(tx("a", "2026-10-05", -2_000, description = "CLUBE  SAÚDE", recurring = true)),
      previous = listOf(tx("b", "2026-09-05", -2_000, description = "clube saude", recurring = true)),
    )

    val club = result.subscriptions.single()
    assertEquals("CLUBE  SAÚDE", club.name)
    assertEquals("clube saude", club.key)
  }

  @Test
  fun `linha sem merchant e sem descricao nao vira assinatura`() {
    val result = detected(current = listOf(tx("a", "2026-10-05", -2_000, recurring = true)))

    assertTrue(result.subscriptions.isEmpty())
  }

  @Test
  fun `mesma loja em duas contas vira duas assinaturas`() {
    val result = detected(
      current = listOf(
        tx("a", "2026-10-05", -3_990, merchant = "Netflix", accountId = "one", recurring = true),
        tx("b", "2026-10-06", -3_990, merchant = "Netflix", accountId = "two", recurring = true),
      ),
    )

    assertEquals(listOf("one", "two"), result.subscriptions.map { it.accountId }.sortedBy { it })
    assertEquals(7_980L, result.totalMonthlyCents)
  }

  @Test
  fun `snapshot antigo sem mes anterior lista so as marcadas do mes corrente e avisa`() {
    val result = detected(
      current = listOf(tx("a", "2026-10-05", -3_990, merchant = "Netflix", recurring = true)),
      previousKnown = false,
    )

    assertEquals(1, result.subscriptions.size)
    assertFalse(result.previousMonthKnown)
    assertTrue(detected().previousMonthKnown)
  }

  @Test
  fun `assinatura so do mes anterior continua listada com a data da ultima cobranca`() {
    val result = detected(previous = listOf(tx("a", "2026-09-28", -4_000, merchant = "Nuvem", recurring = true)))

    val cloud = result.subscriptions.single()
    assertEquals(LocalDate.parse("2026-09-28"), cloud.lastChargeOn)
    assertEquals(28, cloud.expectedDay)
  }

  @Test
  fun `cobranca no fim do dia local usa o dia do fuso do app`() {
    val late = tx("a", "2026-10-05", -3_990, merchant = "Netflix", recurring = true)
      .copy(occurredAt = LocalDate.parse("2026-10-05").atTime(23, 30).atZone(APP_ZONE).toInstant())

    assertEquals(5, detected(current = listOf(late)).subscriptions.single().expectedDay)
  }

  @Test
  fun `pendente de verdade ainda nao saiu neste mes e o dia esperado vem pela frente`() {
    val subs = detected(previous = listOf(tx("a", "2026-09-20", -4_000, merchant = "Nuvem", recurring = true))).subscriptions

    val pending = pendingAt(subs, current = emptyList(), today = LocalDate.parse("2026-10-12"))

    assertEquals(listOf("Nuvem"), pending.map { it.name })
  }

  @Test
  fun `cobranca ja feita neste mes dentro de 10 por cento nao conta mesmo sem marca`() {
    val subs = detected(previous = listOf(tx("a", "2026-09-05", -10_000, merchant = "Nuvem", recurring = true))).subscriptions

    for (cents in listOf(-10_000L, -11_000L, -9_000L)) {
      val current = listOf(tx("b", "2026-10-05", cents, merchant = "Nuvem"))
      assertTrue(cents.toString(), pendingAt(subs, current, LocalDate.parse("2026-10-06")).isEmpty())
    }
  }

  @Test
  fun `valor fora de 10 por cento neste mes nao cobre a assinatura`() {
    val subs = detected(previous = listOf(tx("a", "2026-10-02", -10_000, merchant = "Nuvem", recurring = true))).subscriptions

    for (cents in listOf(-11_001L, -8_999L)) {
      val current = listOf(tx("b", "2026-10-02", cents, merchant = "Nuvem"))
      assertEquals(cents.toString(), 1, pendingAt(subs, current, LocalDate.parse("2026-10-03")).size)
    }
  }

  @Test
  fun `a cobranca do mes cobre so a conta dela e so se estiver confirmada e for saida`() {
    val subs = detected(
      previous = listOf(tx("a", "2026-09-05", -10_000, merchant = "Nuvem", accountId = "one", recurring = true)),
    ).subscriptions
    val today = LocalDate.parse("2026-10-06")

    val otherAccount = listOf(tx("b", "2026-10-05", -10_000, merchant = "Nuvem", accountId = "two"))
    val stillPending = listOf(tx("c", "2026-10-05", -10_000, merchant = "Nuvem", accountId = "one", pending = true))
    val refund = listOf(tx("d", "2026-10-05", 10_000, merchant = "Nuvem", accountId = "one"))
    val otherMerchant = listOf(tx("e", "2026-10-05", -10_000, merchant = "Outra", accountId = "one"))

    for (current in listOf(otherAccount, stillPending, refund, otherMerchant)) {
      assertEquals(1, pendingAt(subs, current, today).size)
    }
  }

  @Test
  fun `a cobranca do mes casa pela chave normalizada`() {
    val subs = detected(previous = listOf(tx("a", "2026-09-05", -10_000, merchant = "Pão Doce", recurring = true))).subscriptions
    val current = listOf(tx("b", "2026-10-05", -10_000, merchant = "PAO  DOCE"))

    assertTrue(pendingAt(subs, current, LocalDate.parse("2026-10-06")).isEmpty())
  }

  @Test
  fun `dia esperado hoje ou ate tres dias atras ainda e pendente e quatro dias atras assume cancelada`() {
    val subs = detected(previous = listOf(tx("a", "2026-09-10", -4_000, merchant = "Nuvem", recurring = true))).subscriptions

    for ((today, expected) in listOf("2026-10-09" to true, "2026-10-10" to true, "2026-10-13" to true, "2026-10-14" to false, "2026-10-30" to false)) {
      assertEquals(today, expected, pendingAt(subs, emptyList(), LocalDate.parse(today)).isNotEmpty())
    }
  }

  @Test
  fun `dia esperado 31 em mes de 30 dias e limitado ao ultimo dia`() {
    val subs = detected(previous = listOf(tx("a", "2026-10-31", -4_000, merchant = "Nuvem", recurring = true))).subscriptions

    assertEquals(1, pendingAt(subs, emptyList(), LocalDate.parse("2026-11-30")).size)
    assertEquals(1, pendingAt(subs, emptyList(), LocalDate.parse("2026-11-27")).size)
    assertEquals(1, pendingAt(subs, emptyList(), LocalDate.parse("2026-12-05")).size)
  }

  @Test
  fun `dia esperado 31 em fevereiro cai no dia 28 e a folga conta a partir dele`() {
    val subs = detected(previous = listOf(tx("a", "2027-01-31", -4_000, merchant = "Nuvem", recurring = true))).subscriptions

    assertEquals(1, pendingAt(subs, emptyList(), LocalDate.parse("2027-02-28")).size)
  }

  @Test
  fun `a categoria da assinatura e o slug da linha mais recente e fica nula sem categoria`() {
    val categories = listOf(FinanceCategory("c-leisure", "leisure", "Lazer", false))
    val categorized = detectedSubscriptions(
      FinanceDashboard(
        emptyList(),
        listOf(tx("a", "2026-10-05", -3_990, merchant = "Netflix", recurring = true).copy(categoryId = "c-leisure")),
        categories, emptyList(), null,
        listOf(tx("b", "2026-09-05", -3_990, merchant = "Netflix", recurring = true)),
      ),
      APP_ZONE,
    )
    val uncategorized = detected(current = listOf(tx("c", "2026-10-05", -990, merchant = "Spotify", recurring = true)))

    assertEquals("leisure", categorized.subscriptions.single().category)
    assertNull(uncategorized.subscriptions.single().category)
  }

  @Test
  fun `sem assinaturas nao ha pendentes`() {
    assertTrue(pendingAt(emptyList(), emptyList(), LocalDate.parse("2026-10-12")).isEmpty())
  }

  private fun detected(
    current: List<FinanceTransaction> = emptyList(),
    previous: List<FinanceTransaction> = emptyList(),
    previousKnown: Boolean = true,
  ) = detectedSubscriptions(
    FinanceDashboard(emptyList(), current, emptyList(), emptyList(), null, previous, previousKnown),
    APP_ZONE,
  )

  private fun pendingAt(subscriptions: List<Subscription>, current: List<FinanceTransaction>, today: LocalDate) =
    pendingThisMonth(subscriptions, current, today)

  private fun tx(
    id: String,
    date: String,
    cents: Long,
    merchant: String? = null,
    description: String? = null,
    accountId: String = "card",
    pending: Boolean = false,
    recurring: Boolean = false,
  ) = FinanceTransaction(
    id, accountId, LocalDate.parse(date).atTime(12, 0).atZone(APP_ZONE).toInstant(), cents, description, merchant,
    null, null, pending, recurring = recurring,
  )
}
