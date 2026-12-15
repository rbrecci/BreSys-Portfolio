package com.saker.bresys.feature.finance

import com.saker.bresys.core.data.FinanceCategory
import com.saker.bresys.core.data.FinanceDashboard
import com.saker.bresys.core.data.FinanceTransaction
import com.saker.bresys.core.data.FinanceRepository
import com.saker.bresys.core.data.FinanceRepositoryState
import com.saker.bresys.core.data.FinanceRefreshResult
import com.saker.bresys.core.data.FinanceCategoryRepository
import com.saker.bresys.core.data.FinanceRuleRepository
import com.saker.bresys.core.data.Item
import com.saker.bresys.core.data.ItemRepository
import com.saker.bresys.core.data.RuleEntity
import com.saker.bresys.core.data.RuleWithSync
import com.saker.bresys.core.data.TransactionCategoryOverrideEntity
import com.saker.bresys.core.data.TransactionCategoryOverrideWithSync
import com.saker.bresys.core.finance.projectCategoryOverrides
import java.time.Instant
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FinanceViewModelTest {
  private val occurredAt = Instant.parse("2026-10-12T15:00:00Z")

  @Before
  fun setup() { Dispatchers.setMain(StandardTestDispatcher()) }

  @After
  fun teardown() { Dispatchers.resetMain() }

  @Test
  fun `rascunho nao altera dashboard e cancelar nao escreve nem fecha como salvo`() = runTest {
    val finance = SelectorFinanceRepository(selectorDashboard())
    val categories = SelectorCategoryRepository()
    val vm = FinanceViewModel(finance, categories, SelectorRuleRepository(), SelectorItemRepository())
    backgroundScope.launch { vm.uiState.collect {} }
    runCurrent()
    vm.openCategorySelector("expense")
    vm.selectCategory("transfer")
    assertEquals("transfer", selection(vm)!!.selectedCategoryId)
    assertEquals("food", content(vm).dashboard.transactions.single().categoryId)
    assertTrue(categories.saves.isEmpty())

    vm.cancelCategorySelection()
    vm.saveCategory()
    runCurrent()
    assertNull(selection(vm))
    assertTrue(categories.saves.isEmpty())
  }

  @Test
  fun `duplo toque salva uma vez e fecha apenas apos escrita concluida`() = runTest {
    val categories = SelectorCategoryRepository()
    val gate = CompletableDeferred<Unit>()
    categories.gate = gate
    val vm = FinanceViewModel(SelectorFinanceRepository(selectorDashboard()), categories, SelectorRuleRepository(), SelectorItemRepository())
    backgroundScope.launch { vm.uiState.collect {} }
    runCurrent()
    vm.openCategorySelector("expense")
    vm.selectCategory("transfer")
    vm.saveCategory()
    vm.saveCategory()
    runCurrent()
    assertEquals(listOf("expense" to "transfer"), categories.saves)
    assertEquals(true, selection(vm)!!.saving)
    assertFalse(categories.completed)
    gate.complete(Unit)
    runCurrent()
    assertTrue(categories.completed)
    assertNull(selection(vm))
  }

  @Test
  fun `erro local mantem dialogo escolha e erro visivel sem categoria otimista`() = runTest {
    val categories = SelectorCategoryRepository()
    categories.failure = IOException("disco cheio")
    val vm = FinanceViewModel(SelectorFinanceRepository(selectorDashboard()), categories, SelectorRuleRepository(), SelectorItemRepository())
    backgroundScope.launch { vm.uiState.collect {} }
    runCurrent()
    vm.openCategorySelector("expense")
    vm.selectCategory("transfer")
    vm.saveCategory()
    runCurrent()
    val selection = selection(vm)!!
    assertEquals("expense", selection.transactionId)
    assertEquals("transfer", selection.selectedCategoryId)
    assertEquals(false, selection.saving)
    assertTrue(selection.error.orEmpty().isNotBlank())
    assertEquals("food", content(vm).dashboard.transactions.single().categoryId)
    assertFalse(categories.completed)
  }

  @Test
  fun `sem catalogo seletor informa indisponibilidade e salvar nao escreve`() = runTest {
    val categories = SelectorCategoryRepository()
    val vm = FinanceViewModel(SelectorFinanceRepository(selectorDashboard().copy(categories = emptyList())), categories, SelectorRuleRepository(), SelectorItemRepository())
    backgroundScope.launch { vm.uiState.collect {} }
    runCurrent()
    vm.openCategorySelector("expense")
    assertTrue(selection(vm)!!.unavailableReason.orEmpty().isNotBlank())
    vm.selectCategory("food")
    vm.saveCategory()
    runCurrent()
    assertTrue(categories.saves.isEmpty())
  }

  @Test
  fun `transacao pendente e id ausente nao permitem salvar`() = runTest {
    val categories = SelectorCategoryRepository()
    val dashboard = selectorDashboard()
    val vm = FinanceViewModel(SelectorFinanceRepository(dashboard.copy(
      transactions = dashboard.transactions.map { it.copy(pending = true) },
    )), categories, SelectorRuleRepository(), SelectorItemRepository())
    backgroundScope.launch { vm.uiState.collect {} }
    runCurrent()
    vm.openCategorySelector("expense")
    vm.selectCategory("transfer")
    vm.saveCategory()
    runCurrent()
    assertTrue(categories.saves.isEmpty())
    vm.cancelCategorySelection()
    vm.openCategorySelector("missing")
    vm.saveCategory()
    runCurrent()
    assertTrue(categories.saves.isEmpty())
  }

  @Test
  fun `totais acompanham projecao gasto transferencia gasto sem duplicar otimista no ViewModel`() = runTest {
    val raw = FinanceRepositoryState.Cached(selectorDashboard(), occurredAt)
    val finance = SelectorFinanceRepository(raw.dashboard)
    val vm = FinanceViewModel(finance, SelectorCategoryRepository(), SelectorRuleRepository(), SelectorItemRepository())
    backgroundScope.launch { vm.uiState.collect {} }
    runCurrent()
    assertEquals(FinanceTotals(2500, 2800, mapOf("Alimentação" to 2500L)), calculateFinanceTotals(content(vm).dashboard, 300))
    finance.state.value = projectCategoryOverrides(raw, listOf(selectorChoice("transfer", "PENDING"))).state
    runCurrent()
    assertEquals(FinanceTotals(0, 300, emptyMap()), calculateFinanceTotals(content(vm).dashboard, 300))
    finance.state.value = projectCategoryOverrides(raw, listOf(selectorChoice("food", "CONFLICT"))).state
    runCurrent()
    assertEquals(FinanceTotals(2500, 2800, mapOf("Alimentação" to 2500L)), calculateFinanceTotals(content(vm).dashboard, 300))
    assertEquals("food", raw.dashboard.transactions.single().categoryId)
  }

  @Test
  fun `estado de envio acompanha fila e retry usa somente transacao escolhida`() = runTest {
    val categories = SelectorCategoryRepository()
    val vm = FinanceViewModel(SelectorFinanceRepository(selectorDashboard()), categories, SelectorRuleRepository(), SelectorItemRepository())
    val sending = vm.categoryChoices
    backgroundScope.launch { sending.collect {} }
    runCurrent()
    val conflict = selectorChoice("food", "CONFLICT")
    categories.choices.value = listOf(conflict)
    runCurrent()
    assertEquals(listOf(conflict), sending.value)
    vm.retryCategory("expense")
    runCurrent()
    assertEquals(listOf("expense"), categories.retries)
    val synced = conflict.copy(queueState = "SYNCED", lastError = null)
    categories.choices.value = listOf(synced)
    runCurrent()
    assertEquals(listOf(synced), sending.value)
  }

  @Test
  fun `oferta de regra surge depois de salvar a categoria e nada e gravado sem o toque`() = runTest {
    val categories = SelectorCategoryRepository()
    val rules = SelectorRuleRepository()
    val vm = ruleVm(ruleDashboard(" Padaria  Pão "), categories, rules)
    saveAs(vm, "transfer")

    val offer = vm.ruleOffer.value!!
    assertEquals(listOf("t" to "transfer"), categories.saves)
    assertNull(selection(vm))
    assertEquals(FinanceRuleOffer("t", "transfer", "Transferência", "Padaria  Pão", "expense"), offer)
    assertFalse(offer.replacing)
    assertFalse(offer.confirmed)
    assertFalse(offer.saving)
    assertTrue(rules.saves.isEmpty())
  }

  @Test
  fun `transacao de entrada oferece regra de entrada`() = runTest {
    val vm = ruleVm(ruleDashboard("Padaria", amountCents = 2500))
    saveAs(vm, "transfer")
    assertEquals("income", vm.ruleOffer.value!!.direction)
  }

  @Test
  fun `sem estabelecimento ou com valor zero nao ha oferta e o seletor explica`() = runTest {
    val noMerchant = "Sem estabelecimento identificado, a regra não está disponível."
    val cases = listOf(
      ruleDashboard(null) to noMerchant,
      ruleDashboard("   ") to noMerchant,
      ruleDashboard("Padaria", amountCents = 0) to "Valor zero, a regra não está disponível.",
    )
    for ((dashboard, reason) in cases) {
      val rules = SelectorRuleRepository()
      val vm = ruleVm(dashboard, rules = rules)
      vm.openCategorySelector("t")
      assertEquals(reason, selection(vm)!!.ruleUnavailableReason)
      vm.selectCategory("transfer")
      vm.saveCategory()
      runCurrent()
      assertNull(vm.ruleOffer.value)
      assertTrue(rules.saves.isEmpty())
    }
  }

  @Test
  fun `seletor com estabelecimento ou transacao pendente nao mostra aviso de regra`() = runTest {
    val vm = ruleVm(ruleDashboard("Padaria"))
    vm.openCategorySelector("t")
    assertNull(selection(vm)!!.ruleUnavailableReason)
    val pending = ruleVm(ruleDashboard(null, pending = true))
    pending.openCategorySelector("t")
    assertNull(selection(pending)!!.ruleUnavailableReason)
    assertNotNull(selection(pending)!!.unavailableReason)
  }

  @Test
  fun `falha ao salvar a categoria nao gera oferta`() = runTest {
    val categories = SelectorCategoryRepository()
    categories.failure = IOException("disco cheio")
    val vm = ruleVm(ruleDashboard("Padaria"), categories)
    saveAs(vm, "transfer")
    assertNull(vm.ruleOffer.value)
    assertNotNull(selection(vm))
  }

  @Test
  fun `falha ao ler as regras nao desfaz a categoria salva e nao gera oferta`() = runTest {
    val categories = SelectorCategoryRepository()
    val rules = SelectorRuleRepository()
    rules.observeFailure = IOException("disco cheio")
    val vm = ruleVm(ruleDashboard("Padaria"), categories, rules)
    saveAs(vm, "transfer")
    assertTrue(categories.completed)
    assertNull(selection(vm))
    assertNull(vm.ruleOffer.value)
  }

  @Test
  fun `regra existente para o par mostra a categoria anterior e vira substituicao`() = runTest {
    val rules = SelectorRuleRepository()
    rules.rules.value = listOf(
      ruleRow("r1", "alimentacao"),
      ruleRow("r2", "alimentacao", direction = "income"),
    )
    val vm = ruleVm(ruleDashboard("Padaria"), rules = rules)
    saveAs(vm, "transfer")
    assertTrue(vm.ruleOffer.value!!.replacing)
    assertEquals("Alimentação", vm.ruleOffer.value!!.previousCategoryName)

    val other = SelectorRuleRepository()
    other.rules.value = listOf(ruleRow("r2", "alimentacao", direction = "income"))
    val vmOther = ruleVm(ruleDashboard("Padaria"), rules = other)
    saveAs(vmOther, "transfer")
    assertFalse(vmOther.ruleOffer.value!!.replacing)
  }

  @Test
  fun `regra ativa com a mesma categoria nao gera oferta e desabilitada gera`() = runTest {
    val active = SelectorRuleRepository()
    active.rules.value = listOf(ruleRow("r1", "transferencia"))
    val vmActive = ruleVm(ruleDashboard("Padaria"), rules = active)
    saveAs(vmActive, "transfer")
    assertNull(vmActive.ruleOffer.value)

    val disabled = SelectorRuleRepository()
    disabled.rules.value = listOf(ruleRow("r1", "transferencia", enabled = false))
    val vmDisabled = ruleVm(ruleDashboard("Padaria"), rules = disabled)
    saveAs(vmDisabled, "transfer")
    assertEquals("Transferência", vmDisabled.ruleOffer.value!!.previousCategoryName)
  }

  @Test
  fun `com duas regras locais do mesmo par a oferta olha a canonica`() = runTest {
    val rules = SelectorRuleRepository()
    rules.rules.value = listOf(
      ruleRow("conflicted", "transferencia", queueEntryId = 7, queueState = "CONFLICT"),
      ruleRow("restored", "alimentacao", queueEntryId = null, queueState = null),
    )
    val vm = ruleVm(ruleDashboard("Padaria"), rules = rules)
    saveAs(vm, "transfer")
    assertEquals("Alimentação", vm.ruleOffer.value!!.previousCategoryName)
  }

  @Test
  fun `criar regra exige marcar, grava uma vez no duplo toque e fecha so depois da escrita`() = runTest {
    val categories = SelectorCategoryRepository()
    val rules = SelectorRuleRepository()
    val gate = CompletableDeferred<Unit>()
    rules.gate = gate
    val vm = ruleVm(ruleDashboard("Padaria"), categories, rules)
    saveAs(vm, "transfer")

    vm.createRule()
    runCurrent()
    assertTrue(rules.saves.isEmpty())

    vm.setRuleConfirmed(true)
    vm.createRule()
    vm.createRule()
    runCurrent()
    assertEquals(listOf("t" to "transfer"), rules.saves)
    assertTrue(vm.ruleOffer.value!!.saving)
    vm.dismissRuleOffer()
    assertNotNull(vm.ruleOffer.value)

    gate.complete(Unit)
    runCurrent()
    assertNull(vm.ruleOffer.value)
    assertEquals(listOf("t" to "transfer"), categories.saves)
  }

  @Test
  fun `falha ao gravar a regra mantem a oferta com erro e nao mexe na categoria`() = runTest {
    val categories = SelectorCategoryRepository()
    val rules = SelectorRuleRepository()
    rules.failure = IOException("disco cheio")
    val vm = ruleVm(ruleDashboard("Padaria"), categories, rules)
    saveAs(vm, "transfer")
    vm.setRuleConfirmed(true)
    vm.createRule()
    runCurrent()

    val offer = vm.ruleOffer.value!!
    assertFalse(offer.saving)
    assertTrue(offer.error.orEmpty().isNotBlank())
    assertEquals(listOf("t" to "transfer"), categories.saves)
    assertTrue(categories.completed)
  }

  @Test
  fun `cancelar a oferta nao escreve`() = runTest {
    val rules = SelectorRuleRepository()
    val vm = ruleVm(ruleDashboard("Padaria"), rules = rules)
    saveAs(vm, "transfer")
    vm.setRuleConfirmed(true)
    vm.dismissRuleOffer()
    vm.createRule()
    runCurrent()
    assertNull(vm.ruleOffer.value)
    assertTrue(rules.saves.isEmpty())
  }

  @Test
  fun `resumo conta por par canonico, sem contar a regra conflitada que a restauracao substituiu`() {
    val summary = summarizeRules(listOf(
      ruleRow("sent", "mercado", key = "a", queueState = "SYNCED"),
      ruleRow("pending", "mercado", key = "b", queueState = "PENDING"),
      ruleRow("rejected", "mercado", key = "c", queueState = "CONFLICT"),
      ruleRow("conflicted", "mercado", key = "d", queueEntryId = 9, queueState = "CONFLICT"),
      ruleRow("restored", "mercado", key = "d", queueEntryId = null, queueState = null),
      ruleRow("orphan", "mercado", key = "e", queueEntryId = 10, queueState = null),
    ))
    assertEquals(2, summary.sent)
    assertEquals(1, summary.pending)
    assertEquals(listOf("rejected"), summary.rejected.map { it.rule.id })
    assertEquals(4, summary.total)
    assertEquals(0, summarizeRules(emptyList()).total)
  }

  @Test
  fun `dica de recusa manda restaurar no 409 e ao Diagnostico nos demais`() {
    assertEquals(
      "Rode a restauração em Diagnóstico para trazer a regra que já existe no servidor.",
      ruleRejectionHint("409: duplicate key"),
    )
    assertEquals("O servidor não autorizou esta regra. Consulte o Diagnóstico.", ruleRejectionHint("403: 42501"))
    assertEquals(
      "O servidor recusou a regra. Consulte o Diagnóstico para o motivo técnico.",
      ruleRejectionHint(null),
    )
  }

  private fun TestScope.ruleVm(
    dashboard: FinanceDashboard,
    categories: SelectorCategoryRepository = SelectorCategoryRepository(),
    rules: SelectorRuleRepository = SelectorRuleRepository(),
  ): FinanceViewModel {
    val vm = FinanceViewModel(SelectorFinanceRepository(dashboard), categories, rules, SelectorItemRepository())
    backgroundScope.launch { vm.uiState.collect {} }
    runCurrent()
    return vm
  }

  private fun TestScope.saveAs(vm: FinanceViewModel, categoryId: String) {
    vm.openCategorySelector("t")
    vm.selectCategory(categoryId)
    vm.saveCategory()
    runCurrent()
  }

  private fun ruleDashboard(merchant: String?, amountCents: Long = -2500, pending: Boolean = false) = FinanceDashboard(
    emptyList(),
    listOf(FinanceTransaction("t", null, occurredAt, amountCents, "Compra", merchant, "food", null, pending)),
    listOf(FinanceCategory("food", "alimentacao", "Alimentação", true),
      FinanceCategory("transfer", "transferencia", "Transferência", false)),
    emptyList(), null,
  )

  private fun ruleRow(
    id: String,
    category: String,
    key: String = "padaria",
    direction: String = "expense",
    enabled: Boolean = true,
    queueEntryId: Long? = 1,
    queueState: String? = "SYNCED",
  ) = RuleWithSync(
    RuleEntity(id, "Estabelecimento $key", enabled, 100,
      mapOf("merchant_equals" to key, "direction" to direction),
      mapOf("set_category" to category), occurredAt, occurredAt, queueEntryId),
    queueState, null,
  )

  private fun selection(vm: FinanceViewModel) = vm.categorySelection.value
  private fun content(vm: FinanceViewModel) = vm.uiState.value as FinanceUiState.Content

  private fun selectorDashboard() = FinanceDashboard(emptyList(),
    listOf(transaction("expense", -2500, "food", null)),
    listOf(FinanceCategory("food", "alimentacao", "Alimentação", true),
      FinanceCategory("transfer", "transferencia", "Transferência", false)), emptyList(), null)

  private fun selectorChoice(category: String, state: String) = TransactionCategoryOverrideWithSync(
    TransactionCategoryOverrideEntity("expense", category,
      if (category == "transfer") "transferencia" else "alimentacao",
      if (category == "transfer") "Transferência" else "Alimentação", category != "transfer", 42, occurredAt),
    state, if (state == "CONFLICT") "recusada" else null,
  )

  @Test
  fun `monthly expenses exclude transfers and pending and add cash only to overall total`() {
    val dashboard = FinanceDashboard(
      accounts = emptyList(),
      transactions = listOf(
        transaction("food", -2500, "food", null),
        transaction("suggested", -1000, null, "Groceries"),
        transaction("transfer", -5000, "transferencia", null),
        transaction("pending", -700, "food", null, pending = true),
        transaction("income", 9000, "food", null),
      ),
      categories = listOf(
        FinanceCategory("food", "alimentacao", "Alimentação", true),
        FinanceCategory("transferencia", "transferencia", "Transferência", false),
      ),
      items = emptyList(),
      lastConnectorRun = null,
    )

    val totals = calculateFinanceTotals(dashboard, cashExpenseCents = 300)

    assertEquals(3500L, totals.bankExpenseCents)
    assertEquals(3800L, totals.overallExpenseCents)
    assertEquals(2500L, totals.byCategory["Alimentação"])
    assertEquals(1000L, totals.byCategory["Sugestão Pluggy: Groceries"])
    assertEquals(null, totals.byCategory["Transferência"])
  }

  @Test
  fun `orcamentos combinam os itens budget com o gasto do snapshot`() = runTest {
    val items = SelectorItemRepository()
    items.items.value = listOf(
      Item("b", "budget", "Mercado", mapOf("category" to "alimentacao", "limit" to "5000")),
      Item("sem-limite", "budget", "Quebrado", mapOf("category" to "alimentacao")),
    )
    val vm = FinanceViewModel(
      SelectorFinanceRepository(selectorDashboard()), SelectorCategoryRepository(), SelectorRuleRepository(), items,
    )
    backgroundScope.launch { vm.budgets.collect {} }
    runCurrent()

    val status = vm.budgets.value.single()
    assertEquals("b", status.item.id)
    assertEquals(2500L, status.spentCents)
    assertEquals(50, status.percent)
  }

  @Test
  fun `dar baixa arquiva a divida uma vez so, mesmo com toque duplo, e nada arquiva sozinho`() = runTest {
    val items = SelectorItemRepository()
    items.items.value = listOf(Item("d1", "debt", "Ana", mapOf("amount" to "2500", "direction" to "owe_me")))
    val vm = FinanceViewModel(
      SelectorFinanceRepository(selectorDashboard().copy(
        transactions = listOf(transaction("pix", 2500, null, null).copy(description = "Pix ANA SOUZA")),
      )),
      SelectorCategoryRepository(), SelectorRuleRepository(), items,
    )
    backgroundScope.launch { vm.uiState.collect {} }
    backgroundScope.launch { vm.debtSuggestions.collect {} }
    runCurrent()

    assertEquals(listOf("d1" to "pix"), vm.debtSuggestions.value.map { it.debt.id to it.transaction.id })
    assertTrue(items.archived.isEmpty())

    vm.settleDebt("d1")
    vm.settleDebt("d1")
    runCurrent()
    assertEquals(listOf("d1"), items.archived)
  }

  private fun transaction(
    id: String,
    amountCents: Long,
    categoryId: String?,
    pluggyCategory: String?,
    pending: Boolean = false,
  ) = FinanceTransaction(
    id = id,
    accountId = null,
    occurredAt = occurredAt,
    amountCents = amountCents,
    description = id,
    merchant = null,
    categoryId = categoryId,
    pluggyCategory = pluggyCategory,
    pending = pending,
  )
}

private class SelectorFinanceRepository(dashboard: FinanceDashboard) : FinanceRepository {
  val state = MutableStateFlow<FinanceRepositoryState>(FinanceRepositoryState.Cached(dashboard, Instant.EPOCH))
  override fun observe(): Flow<FinanceRepositoryState> = state
  override suspend fun refresh(force: Boolean): FinanceRefreshResult = FinanceRefreshResult.Refreshed(Instant.EPOCH)
}

private class SelectorItemRepository : ItemRepository {
  val items = MutableStateFlow<List<Item>>(emptyList())
  override fun observeByKind(kind: String): Flow<List<Item>> = items.map { rows -> rows.filter { it.kind == kind } }
  override fun observeDated(): Flow<List<Item>> = items
  override suspend fun save(item: Item): String = item.id
  val archived = mutableListOf<String>()
  override suspend fun archive(id: String) { archived += id }
  override suspend fun delete(id: String) = Unit
}

private class SelectorRuleRepository : FinanceRuleRepository {
  val rules = MutableStateFlow<List<RuleWithSync>>(emptyList())
  val saves = mutableListOf<Pair<String, String>>()
  var gate: CompletableDeferred<Unit>? = null
  var failure: Exception? = null
  var observeFailure: Exception? = null
  override fun observe(): Flow<List<RuleWithSync>> = flow {
    observeFailure?.let { throw it }
    emitAll(rules)
  }
  override suspend fun save(transactionId: String, categoryId: String) {
    saves += transactionId to categoryId
    gate?.await()
    failure?.let { throw it }
  }
}

private class SelectorCategoryRepository : FinanceCategoryRepository {
  val choices = MutableStateFlow<List<TransactionCategoryOverrideWithSync>>(emptyList())
  val saves = mutableListOf<Pair<String, String>>()
  val retries = mutableListOf<String>()
  var gate: CompletableDeferred<Unit>? = null
  var failure: Exception? = null
  var completed = false
  override fun observe(): Flow<List<TransactionCategoryOverrideWithSync>> = choices
  override suspend fun save(transactionId: String, categoryId: String) {
    saves += transactionId to categoryId
    gate?.await()
    failure?.let { throw it }
    completed = true
  }
  override suspend fun retry(transactionId: String) { retries += transactionId }
}
