package com.saker.bresys.core.finance

import com.saker.bresys.core.data.*
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class CategoryOverridesTest {
  private val now = Instant.parse("2026-10-15T12:00:00Z")
  private val remote = FinanceTransaction("t", "account", now, -1234, "Compra", "Loja", "remote", "Food", false)
  private val snapshot = FinanceRepositoryState.Cached(FinanceDashboard(
    listOf(FinanceAccount("account", "Conta", "checking", 123, null, null)), listOf(remote),
    listOf(FinanceCategory("remote", "food", "Comida", true)), emptyList(), null,
  ), now.minusSeconds(3600))

  @Test
  fun `pendente enviada e recusada vencem GET sem modificar campos bancarios ou fetchedAt`() {
    for (status in listOf("PENDING", "SYNCED", "CONFLICT")) {
      val choice = choice("t", status)
      val result = projectCategoryOverrides(snapshot, listOf(choice))
      val cached = result.state as FinanceRepositoryState.Cached
      val row = cached.dashboard.transactions.single()
      assertEquals(status, "chosen", row.categoryId)
      assertEquals("manual", row.categorySource)
      assertEquals(false, row.essential)
      assertEquals(remote.copy(categoryId = "chosen"), row.copy().let {
        // Os campos novos sao verificados acima; a identidade bancaria nao muda.
        FinanceTransaction(it.id, it.accountId, it.occurredAt, it.amountCents, it.description,
          it.merchant, it.categoryId, it.pluggyCategory, it.pending)
      })
      assertEquals(snapshot.fetchedAt, cached.fetchedAt)
      assertEquals(snapshot.dashboard.accounts, cached.dashboard.accounts)
      assertEquals(snapshot.dashboard.categories, cached.dashboard.categories)
      assertEquals(snapshot.dashboard.items, cached.dashboard.items)
      assertEquals(snapshot.dashboard.lastConnectorRun, cached.dashboard.lastConnectorRun)
      assertEquals(mapOf("t" to choice), result.choicesByTransaction)
      assertEquals("remote", snapshot.dashboard.transactions.single().categoryId)
      assertTrue(result.outsideMonth.isEmpty())
    }
  }

  @Test
  fun `override sem linha nao inventa transacao e fica no resumo fora do mes`() {
    val missing = choice("other", "PENDING")
    val result = projectCategoryOverrides(snapshot, listOf(missing))
    assertEquals(snapshot, result.state)
    assertEquals(listOf(missing), result.outsideMonth)
    assertTrue(result.choicesByTransaction.isEmpty())
  }

  @Test
  fun `virada do mes remove linha mas conserva pendencias e recusas em fluxo separado`() {
    val pending = choice("t", "PENDING")
    val conflict = choice("old", "CONFLICT")
    val synced = choice("sent", "SYNCED")
    val nextMonth = snapshot.copy(dashboard = snapshot.dashboard.copy(transactions = emptyList()),
      fetchedAt = Instant.parse("2026-11-01T03:00:00Z"))
    val result = projectCategoryOverrides(nextMonth, listOf(pending, conflict, synced))
    assertEquals(nextMonth, result.state)
    assertEquals(setOf(pending, conflict), result.outsideMonth.toSet())
    assertTrue(result.choicesByTransaction.isEmpty())
    val empty = projectCategoryOverrides(FinanceRepositoryState.Empty, listOf(pending, conflict, synced))
    assertEquals(FinanceRepositoryState.Empty, empty.state)
    assertEquals(setOf(pending, conflict), empty.outsideMonth.toSet())
  }

  @Test
  fun `conflito preserva motivo e ponteiro invalido nao vira enviado`() {
    val conflict = choice("t", "CONFLICT")
    val result = projectCategoryOverrides(snapshot, listOf(conflict))
    assertEquals("recusada", result.choicesByTransaction.getValue("t").lastError)
    assertEquals(TransactionCategoryOverrideState.CONFLICT, result.choicesByTransaction.getValue("t").readState())
    val invalid = choice("t", null)
    val broken = projectCategoryOverrides(snapshot, listOf(invalid))
    assertEquals(TransactionCategoryOverrideState.INVALID_INTEGRITY, broken.choicesByTransaction.getValue("t").readState())
    assertEquals("chosen", (broken.state as FinanceRepositoryState.Cached).dashboard.transactions.single().categoryId)
  }

  @Test
  fun `sem overrides preserva snapshot inteiro e metadados vazios`() {
    val result = projectCategoryOverrides(snapshot, emptyList())
    assertEquals(snapshot, result.state)
    assertTrue(result.choicesByTransaction.isEmpty())
    assertTrue(result.outsideMonth.isEmpty())
  }

  @Test
  fun `escolha de transacao do mes anterior vale em previousMonth sem mudar o fora do mes`() {
    val lastMonth = FinanceTransaction("p", "account", now.minusSeconds(40 * 86_400), -5000, "Compra", "Loja", "remote", "Food", false, recurring = true)
    val other = lastMonth.copy(id = "q")
    val withPrevious = snapshot.copy(dashboard = snapshot.dashboard.copy(previousMonth = listOf(lastMonth, other)))
    for (status in listOf("PENDING", "SYNCED")) {
      val pick = choice("p", status)
      val result = projectCategoryOverrides(withPrevious, listOf(pick))
      val dashboard = (result.state as FinanceRepositoryState.Cached).dashboard
      val projected = dashboard.previousMonth.first()
      assertEquals(status, "chosen", projected.categoryId)
      assertEquals("manual", projected.categorySource)
      assertEquals(false, projected.essential)
      assertEquals(true, projected.recurring)
      assertEquals(other, dashboard.previousMonth.last())
      assertEquals(remote, dashboard.transactions.single())
      assertTrue(result.choicesByTransaction.isEmpty())
      assertEquals(if (status == "SYNCED") emptyList() else listOf(pick), result.outsideMonth)
    }
  }

  private fun choice(id: String, state: String?) = TransactionCategoryOverrideWithSync(
    TransactionCategoryOverrideEntity(id, "chosen", "transferencia", "Transferência", false, 42, now),
    state, if (state == "CONFLICT") "recusada" else null,
  )

}
