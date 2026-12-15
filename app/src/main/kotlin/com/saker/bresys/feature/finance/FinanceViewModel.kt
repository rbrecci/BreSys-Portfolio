package com.saker.bresys.feature.finance

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.saker.bresys.core.data.FinanceDashboard
import com.saker.bresys.core.data.FinanceCategory
import com.saker.bresys.core.data.FinanceCategoryRepository
import com.saker.bresys.core.data.FinanceTransaction
import com.saker.bresys.core.data.FinanceRefreshResult
import com.saker.bresys.core.data.FinanceRepository
import com.saker.bresys.core.data.FinanceRepositoryState
import com.saker.bresys.core.data.FinanceRuleRepository
import com.saker.bresys.core.data.Item
import com.saker.bresys.core.data.ItemRepository
import com.saker.bresys.core.data.RuleWithSync
import com.saker.bresys.core.data.TransactionCategoryOverrideWithSync
import com.saker.bresys.core.data.canonicalRule
import com.saker.bresys.core.data.findRuleForPair
import com.saker.bresys.core.finance.BUDGET_KIND
import com.saker.bresys.core.finance.BudgetStatus
import com.saker.bresys.core.finance.DEBT_KIND
import com.saker.bresys.core.finance.DebtSuggestion
import com.saker.bresys.core.finance.SAVINGS_GOAL_KIND
import com.saker.bresys.core.finance.budgetStatuses
import com.saker.bresys.core.finance.debtSuggestions
import com.saker.bresys.core.finance.normalizeMerchantKey
import com.saker.bresys.core.finance.projectCategoryOverrides
import com.saker.bresys.core.di.AppContainer
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface FinanceUiState {
  data object Loading : FinanceUiState
  data object Empty : FinanceUiState
  data class Content(val dashboard: FinanceDashboard, val fetchedAt: Instant) : FinanceUiState
}

data class FinanceTotals(
  val bankExpenseCents: Long,
  val overallExpenseCents: Long,
  val byCategory: Map<String, Long>,
)

fun calculateFinanceTotals(dashboard: FinanceDashboard, cashExpenseCents: Long): FinanceTotals {
  val categories = dashboard.categories.associateBy { it.id }
  val byCategory = linkedMapOf<String, Long>()
  var bankExpenseCents = 0L
  dashboard.transactions.forEach { transaction ->
    if (transaction.pending || transaction.amountCents >= 0) return@forEach
    val category = transaction.categoryId?.let(categories::get)
    if (category?.slug == "transferencia") return@forEach
    val label = category?.name
      ?: transaction.pluggyCategory?.takeIf { it.isNotBlank() }?.let { "Sugestão Pluggy: $it" }
      ?: "Sem categoria"
    val expenseCents = -transaction.amountCents
    bankExpenseCents += expenseCents
    byCategory[label] = (byCategory[label] ?: 0L) + expenseCents
  }
  return FinanceTotals(bankExpenseCents, bankExpenseCents + cashExpenseCents, byCategory)
}

data class FinanceCategorySelection(
  val transactionId: String,
  val transaction: FinanceTransaction,
  val categories: List<FinanceCategory>,
  val selectedCategoryId: String?,
  val saving: Boolean = false,
  val error: String? = null,
  val unavailableReason: String? = null,
  val ruleUnavailableReason: String? = null,
)

data class FinanceRuleOffer(
  val transactionId: String,
  val categoryId: String,
  val categoryName: String,
  val merchant: String,
  val direction: String,
  val previousCategoryName: String? = null,
  val confirmed: Boolean = false,
  val saving: Boolean = false,
  val error: String? = null,
) {
  val replacing: Boolean get() = previousCategoryName != null
}

data class RuleSendingSummary(val sent: Int, val pending: Int, val rejected: List<RuleWithSync>) {
  val total: Int get() = sent + pending + rejected.size
}

private data class RuleTarget(val merchantKey: String, val direction: String)

// valor zero fica de fora porque o cache nao guarda o tipo DEBIT/CREDIT, entao nao ha direcao
private fun ruleTarget(transaction: FinanceTransaction): RuleTarget? {
  if (transaction.pending || transaction.amountCents == 0L) return null
  val key = normalizeMerchantKey(transaction.merchant) ?: return null
  return RuleTarget(key, if (transaction.amountCents < 0) "expense" else "income")
}

// pendente nao entra: o seletor ja explica que a transacao nao pode ser alterada
private fun ruleUnavailableReason(transaction: FinanceTransaction): String? = when {
  transaction.pending || ruleTarget(transaction) != null -> null
  normalizeMerchantKey(transaction.merchant) == null -> "Sem estabelecimento identificado, a regra não está disponível."
  else -> "Valor zero, a regra não está disponível."
}

// Sem oferta quando a regra do par ja faz exatamente isso: oferecer seria pedir um no-op.
private fun buildRuleOffer(
  transaction: FinanceTransaction,
  category: FinanceCategory,
  categories: List<FinanceCategory>,
  rules: List<RuleWithSync>,
): FinanceRuleOffer? {
  val target = ruleTarget(transaction) ?: return null
  val existing = findRuleForPair(rules, target.merchantKey, target.direction)?.rule
  val existingSlug = existing?.action?.get("set_category")
  if (existing != null && existing.enabled && existingSlug == category.slug) return null
  return FinanceRuleOffer(
    transactionId = transaction.id,
    categoryId = category.id,
    categoryName = category.name,
    merchant = transaction.merchant.orEmpty().trim(),
    direction = target.direction,
    previousCategoryName = if (existing == null) null
      else categories.firstOrNull { it.slug == existingSlug }?.name ?: existingSlug.orEmpty(),
  )
}

// Conta por par canonico: a regra conflitada que a restauracao ja substituiu nao pesa mais.
// Entrada da fila ausente nao conta como enviada.
fun summarizeRules(rules: List<RuleWithSync>): RuleSendingSummary {
  val canonical = rules.groupBy { rule ->
    val key = rule.rule.match["merchant_equals"]
    val direction = rule.rule.match["direction"]
    if (key != null && direction != null) key to direction else rule.rule.id
  }.values.mapNotNull(::canonicalRule)
  var sent = 0
  var pending = 0
  val rejected = mutableListOf<RuleWithSync>()
  canonical.forEach { rule ->
    when {
      rule.rule.queueEntryId == null || rule.queueState == "SYNCED" -> sent++
      rule.queueState == "PENDING" -> pending++
      rule.queueState == "CONFLICT" -> rejected += rule
    }
  }
  return RuleSendingSummary(sent, pending, rejected)
}

fun ruleRejectionHint(lastError: String?): String = when {
  lastError.orEmpty().contains("409") -> "Rode a restauração em Diagnóstico para trazer a regra que já existe no servidor."
  lastError.orEmpty().contains("42501") -> "O servidor não autorizou esta regra. Consulte o Diagnóstico."
  else -> "O servidor recusou a regra. Consulte o Diagnóstico para o motivo técnico."
}

class FinanceViewModel(
  private val repository: FinanceRepository,
  private val categoryRepository: FinanceCategoryRepository,
  private val ruleRepository: FinanceRuleRepository,
  private val itemRepository: ItemRepository,
) : ViewModel() {
  private val _refreshing = MutableStateFlow(false)
  val refreshing: StateFlow<Boolean> = _refreshing

  private val _refreshError = MutableStateFlow<String?>(null)
  val refreshError: StateFlow<String?> = _refreshError

  val uiState: StateFlow<FinanceUiState> = repository.observe()
    .map { state ->
      when (state) {
        FinanceRepositoryState.Empty -> FinanceUiState.Empty
        is FinanceRepositoryState.Cached -> FinanceUiState.Content(state.dashboard, state.fetchedAt)
      }
    }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FinanceUiState.Loading)

  val budgets: StateFlow<List<BudgetStatus>> =
    combine(uiState, itemRepository.observeByKind(BUDGET_KIND)) { state, items ->
      (state as? FinanceUiState.Content)?.let { budgetStatuses(items, it.dashboard) }.orEmpty()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

  // O progresso depende do dia de hoje, que a tela ja tem pelo relogio do container.
  val goals: StateFlow<List<Item>> = itemRepository.observeByKind(SAVINGS_GOAL_KIND)
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

  val debts: StateFlow<List<Item>> = itemRepository.observeByKind(DEBT_KIND)
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

  val debtSuggestions: StateFlow<List<DebtSuggestion>> =
    combine(uiState, debts) { state, items ->
      (state as? FinanceUiState.Content)?.let { debtSuggestions(items, it.dashboard) }.orEmpty()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

  // Ids com baixa em andamento: o segundo toque antes de a lista atualizar nao arquiva de novo.
  private val settling = mutableSetOf<String>()

  val categoryChoices: StateFlow<List<TransactionCategoryOverrideWithSync>> = categoryRepository.observe()
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

  val outsideMonthChoices: StateFlow<List<TransactionCategoryOverrideWithSync>> =
    combine(uiState, categoryChoices) { state, choices ->
      val snapshot = (state as? FinanceUiState.Content)?.let {
        FinanceRepositoryState.Cached(it.dashboard, it.fetchedAt)
      } ?: FinanceRepositoryState.Empty
      projectCategoryOverrides(snapshot, choices).outsideMonth
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

  val ruleSummary: StateFlow<RuleSendingSummary> = ruleRepository.observe()
    .map(::summarizeRules)
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RuleSendingSummary(0, 0, emptyList()))

  private val _categorySelection = MutableStateFlow<FinanceCategorySelection?>(null)
  val categorySelection: StateFlow<FinanceCategorySelection?> = _categorySelection

  private val _ruleOffer = MutableStateFlow<FinanceRuleOffer?>(null)
  val ruleOffer: StateFlow<FinanceRuleOffer?> = _ruleOffer

  private val _categoryActionError = MutableStateFlow<String?>(null)
  val categoryActionError: StateFlow<String?> = _categoryActionError

  private val _retryingCategory = MutableStateFlow<String?>(null)
  val retryingCategory: StateFlow<String?> = _retryingCategory

  fun openCategorySelector(transactionId: String) {
    if (_categorySelection.value?.saving == true) return
    val dashboard = (uiState.value as? FinanceUiState.Content)?.dashboard ?: return
    val transaction = dashboard.transactions.singleOrNull { it.id == transactionId } ?: return
    val unavailable = when {
      transaction.pending -> "Disponível após a confirmação do banco."
      dashboard.categories.isEmpty() -> "Atualize as contas antes da primeira escolha de categoria."
      else -> null
    }
    _categorySelection.value = FinanceCategorySelection(
      transactionId, transaction, dashboard.categories.sortedBy { it.name }, transaction.categoryId,
      unavailableReason = unavailable,
      ruleUnavailableReason = ruleUnavailableReason(transaction),
    )
  }

  fun selectCategory(categoryId: String) {
    val selection = _categorySelection.value ?: return
    if (selection.saving || selection.unavailableReason != null || selection.categories.none { it.id == categoryId }) return
    _categorySelection.value = selection.copy(selectedCategoryId = categoryId, error = null)
  }

  fun cancelCategorySelection() {
    if (_categorySelection.value?.saving != true) _categorySelection.value = null
  }

  fun saveCategory() {
    val selection = _categorySelection.value ?: return
    val categoryId = selection.selectedCategoryId ?: return
    if (selection.saving || selection.unavailableReason != null) return
    _categorySelection.value = selection.copy(saving = true, error = null)
    viewModelScope.launch {
      try {
        categoryRepository.save(selection.transactionId, categoryId)
        _ruleOffer.value = offerAfterSave(selection, categoryId)
        _categorySelection.value = null
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        _categorySelection.value = selection.copy(error = "Não foi possível salvar a categoria neste aparelho. Tente novamente.")
      }
    }
  }

  // a categoria ja esta salva: falha ao ler as regras so esconde a oferta, nunca vira erro de categoria
  private suspend fun offerAfterSave(selection: FinanceCategorySelection, categoryId: String): FinanceRuleOffer? {
    val category = selection.categories.firstOrNull { it.id == categoryId } ?: return null
    return try {
      buildRuleOffer(selection.transaction, category, selection.categories, ruleRepository.observe().first())
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      null
    }
  }

  fun setRuleConfirmed(confirmed: Boolean) {
    val offer = _ruleOffer.value ?: return
    if (offer.saving) return
    _ruleOffer.value = offer.copy(confirmed = confirmed, error = null)
  }

  fun dismissRuleOffer() {
    if (_ruleOffer.value?.saving != true) _ruleOffer.value = null
  }

  fun createRule() {
    val offer = _ruleOffer.value ?: return
    if (!offer.confirmed || offer.saving) return
    _ruleOffer.value = offer.copy(saving = true, error = null)
    viewModelScope.launch {
      try {
        ruleRepository.save(offer.transactionId, offer.categoryId)
        _ruleOffer.value = null
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        _ruleOffer.value = offer.copy(error = "Não foi possível salvar a regra neste aparelho. A categoria da transação foi mantida.")
      }
    }
  }

  fun retryCategory(transactionId: String, onRetried: () -> Unit = {}) {
    if (_retryingCategory.value != null) return
    _retryingCategory.value = transactionId
    _categoryActionError.value = null
    viewModelScope.launch {
      try {
        categoryRepository.retry(transactionId)
        onRetried()
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        _categoryActionError.value = "Não foi possível preparar o envio. Consulte o Diagnóstico e tente novamente."
      } finally {
        _retryingCategory.value = null
      }
    }
  }

  // So o toque em "Dar baixa" chama isto: a sugestao nunca arquiva sozinha.
  fun settleDebt(itemId: String) {
    if (!settling.add(itemId)) return
    viewModelScope.launch {
      try {
        itemRepository.archive(itemId)
      } finally {
        settling.remove(itemId)
      }
    }
  }

  fun refresh(force: Boolean = false) {
    if (_refreshing.value) return
    viewModelScope.launch {
      _refreshing.value = true
      try {
        when (repository.refresh(force)) {
          is FinanceRefreshResult.Failed -> _refreshError.value = "Não foi possível atualizar. Verifique a conexão."
          is FinanceRefreshResult.Refreshed, is FinanceRefreshResult.CacheStillValid -> _refreshError.value = null
        }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        _refreshError.value = "Não foi possível atualizar. Verifique a conexão."
      } finally {
        _refreshing.value = false
      }
    }
  }

  companion object {
    fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
      initializer { FinanceViewModel(container.finance, container.financeCategories, container.financeRules, container.items) }
    }
  }
}
