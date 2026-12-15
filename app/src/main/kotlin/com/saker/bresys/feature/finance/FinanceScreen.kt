package com.saker.bresys.feature.finance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.saker.bresys.RootMenuContentPadding
import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.data.FinanceDashboard
import com.saker.bresys.core.data.Item
import com.saker.bresys.core.data.SYNC_NOW_WORK_NAME
import com.saker.bresys.core.data.TransactionCategoryOverrideWithSync
import com.saker.bresys.core.data.TransactionCategoryOverrideState
import com.saker.bresys.core.data.enqueueSyncNow
import com.saker.bresys.core.data.readState
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.finance.BudgetStatus
import com.saker.bresys.core.finance.DebtSuggestion
import com.saker.bresys.core.finance.debtTotals
import com.saker.bresys.core.finance.GoalProgress
import com.saker.bresys.core.finance.GoalState
import com.saker.bresys.core.finance.goalProgress
import com.saker.bresys.core.finance.OpenInvoice
import com.saker.bresys.core.finance.dailyAllowance
import com.saker.bresys.core.finance.detectedSubscriptions
import com.saker.bresys.core.finance.essentialShare
import com.saker.bresys.core.finance.openInvoices
import com.saker.bresys.core.finance.pendingThisMonth
import com.saker.bresys.core.ui.SectionCard
import com.saker.bresys.core.ui.formatDayHour
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

@Composable
fun FinanceScreen(container: AppContainer) {
  val cashViewModel: CashEntryViewModel = viewModel(factory = CashEntryViewModel.factory(container, APP_ZONE))
  val financeViewModel: FinanceViewModel = viewModel(factory = FinanceViewModel.factory(container))
  val state by cashViewModel.uiState.collectAsStateWithLifecycle()
  val entries by cashViewModel.monthEntries.collectAsStateWithLifecycle()
  val totals by cashViewModel.monthTotals.collectAsStateWithLifecycle()
  val financeState by financeViewModel.uiState.collectAsStateWithLifecycle()
  val budgets by financeViewModel.budgets.collectAsStateWithLifecycle()
  val goals by financeViewModel.goals.collectAsStateWithLifecycle()
  val debts by financeViewModel.debts.collectAsStateWithLifecycle()
  val debtSuggestions by financeViewModel.debtSuggestions.collectAsStateWithLifecycle()
  val refreshing by financeViewModel.refreshing.collectAsStateWithLifecycle()
  val refreshError by financeViewModel.refreshError.collectAsStateWithLifecycle()
  val choices by financeViewModel.categoryChoices.collectAsStateWithLifecycle()
  val outsideMonth by financeViewModel.outsideMonthChoices.collectAsStateWithLifecycle()
  val selection by financeViewModel.categorySelection.collectAsStateWithLifecycle()
  val ruleOffer by financeViewModel.ruleOffer.collectAsStateWithLifecycle()
  val ruleSummary by financeViewModel.ruleSummary.collectAsStateWithLifecycle()
  val categoryError by financeViewModel.categoryActionError.collectAsStateWithLifecycle()
  val retryingCategory by financeViewModel.retryingCategory.collectAsStateWithLifecycle()
  val context = LocalContext.current
  val syncWork by WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(SYNC_NOW_WORK_NAME)
    .collectAsStateWithLifecycle(initialValue = emptyList())
  val syncing = syncWork.any { it.state == WorkInfo.State.RUNNING }
  val remoteConfigured = container.remoteSink.isConfigured
  val choicesByTransaction = choices.associateBy { it.choice.transactionId }

  LaunchedEffect(financeViewModel) { financeViewModel.refresh() }

  Column(
    modifier = Modifier
      .fillMaxSize()
      .verticalScroll(rememberScrollState())
      .padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = RootMenuContentPadding),
    verticalArrangement = Arrangement.spacedBy(16.dp),
  ) {
    (financeState as? FinanceUiState.Content)?.let {
      AllowanceCard(it.dashboard, budgets, container.clock.instant().atZone(APP_ZONE).toLocalDate())
    }

    SectionCard(title = "Dinheiro em espécie") {
      Text("Gasto no mês: ${formatCurrency(totals.expenseCents)}")
      Text("Entradas no mês: ${formatCurrency(totals.incomeCents)}")
      Text("Saldo do mês: ${formatCurrency(totals.balanceCents)}")

      OutlinedTextField(
        value = state.amountText,
        onValueChange = cashViewModel::setAmountText,
        label = { Text("Valor") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
      )
      OutlinedTextField(
        value = state.title,
        onValueChange = cashViewModel::setTitle,
        label = { Text("Descrição, opcional") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
      )
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
          selected = state.kind == CashEntryKind.EXPENSE,
          onClick = { cashViewModel.setKind(CashEntryKind.EXPENSE) },
          label = { Text("Gasto") },
        )
        FilterChip(
          selected = state.kind == CashEntryKind.INCOME,
          onClick = { cashViewModel.setKind(CashEntryKind.INCOME) },
          label = { Text("Entrada") },
        )
      }
      Button(
        onClick = cashViewModel::submit,
        enabled = !state.isSubmitting,
        modifier = Modifier.fillMaxWidth(),
      ) {
        Text("Registrar")
      }
      state.error?.let { error ->
        Text(error, color = MaterialTheme.colorScheme.error)
      }

      if (entries.isEmpty()) {
        Text("Nenhum lançamento em dinheiro neste mês.")
      } else {
        entries.forEach { entry -> CashEntryRow(entry) }
      }
    }

    (financeState as? FinanceUiState.Content)?.let {
      val today = container.clock.instant().atZone(APP_ZONE).toLocalDate()
      MonthReadingCard(it.dashboard, today)
      SubscriptionsCard(it.dashboard, today)
    }

    if (budgets.isNotEmpty()) BudgetCard(budgets)

    val goalToday = container.clock.instant().atZone(APP_ZONE).toLocalDate()
    val goalCards = remember(goals, goalToday) { goals.mapNotNull { goalProgress(it, goalToday) } }
    if (goalCards.isNotEmpty()) GoalsCard(goalCards)

    if (debts.isNotEmpty()) DebtsCard(debts, debtSuggestions, financeViewModel::settleDebt)

    SectionCard(title = "Contas e extrato") {
      when (val current = financeState) {
        FinanceUiState.Loading -> Text("Carregando contas...")
        FinanceUiState.Empty -> Text("Nenhum dado financeiro salvo. Atualize para buscar suas contas.")
        is FinanceUiState.Content -> {
          val dashboard = current.dashboard
          val financeTotals = calculateFinanceTotals(dashboard, totals.expenseCents)
          Text("Dados lidos em ${current.fetchedAt.formatDayHour()} (cache local).", style = MaterialTheme.typography.bodySmall)
          Text("Saídas bancárias no mês: ${formatCurrency(financeTotals.bankExpenseCents)}")
          Text("Saídas registradas no mês: ${formatCurrency(financeTotals.overallExpenseCents)}")
          Text("Parte das saídas ainda não foi classificada. Sugestões Pluggy não confirmam que uma saída foi gasto.", style = MaterialTheme.typography.bodySmall)

          Text("Saldos", style = MaterialTheme.typography.titleMedium)
          if (dashboard.accounts.isEmpty()) {
            Text("Nenhuma conta encontrada.")
          } else {
            dashboard.accounts.forEach { account ->
              Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(account.name)
                Text("Saldo: ${account.balanceCents?.let(::formatCurrency) ?: "indisponível"}")
              }
            }
          }

          Text("Saídas por categoria", style = MaterialTheme.typography.titleMedium)
          if (financeTotals.byCategory.isEmpty()) {
            Text("Nenhuma saída bancária confirmada neste mês.")
          } else {
            financeTotals.byCategory.entries.sortedByDescending { it.value }.forEach { (category, amount) ->
              Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(category, modifier = Modifier.weight(1f))
                Text(formatCurrency(amount))
              }
            }
          }

          val month = YearMonth.from(container.clock.instant().atZone(APP_ZONE))
          Text("Extrato de ${month.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.forLanguageTag("pt-BR")))}", style = MaterialTheme.typography.titleMedium)
          if (dashboard.transactions.isEmpty()) {
            Text("Nenhuma transação neste mês.")
          } else {
            dashboard.transactions.sortedByDescending { it.occurredAt }.forEach { transaction ->
              Column(modifier = Modifier.fillMaxWidth()) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                  Text(transaction.merchant ?: transaction.description ?: "Transação", modifier = Modifier.weight(1f))
                  Text(formatCurrency(transaction.amountCents))
                }
                Text(
                  "${transaction.occurredAt.formatDayHour()}${if (transaction.pending) " · Pendente" else ""}",
                  style = MaterialTheme.typography.bodySmall,
                )
                val choice = choicesByTransaction[transaction.id]
                val categoryName = choice?.choice?.categoryName
                  ?: dashboard.categories.firstOrNull { it.id == transaction.categoryId }?.name
                  ?: transaction.pluggyCategory?.let { "Sugestão Pluggy: $it" }
                  ?: "Sem categoria"
                Text("Categoria: $categoryName")
                Text(
                  when (transaction.categorySource) {
                    "manual" -> "Origem: escolha manual"
                    "rule" -> "Origem: regra automática"
                    else -> "Sem classificação confirmada"
                  },
                  style = MaterialTheme.typography.bodySmall,
                )
                if (transaction.pending) {
                  Text("Disponível após a confirmação do banco", style = MaterialTheme.typography.bodySmall)
                } else {
                  TextButton(onClick = { financeViewModel.openCategorySelector(transaction.id) }) {
                    Text(if (transaction.categoryId == null) "Categorizar" else "Alterar categoria")
                  }
                }
                choice?.let {
                  CategorySendingStatus(it, remoteConfigured && !syncing && retryingCategory == null) {
                    financeViewModel.retryCategory(transaction.id) { enqueueSyncNow(context) }
                  }
                }
              }
            }
          }
        }
      }
      Button(onClick = { financeViewModel.refresh(force = true) }, enabled = !refreshing) {
        Text(if (refreshing) "Atualizando..." else "Atualizar contas")
      }
      refreshError?.let { Text(it, color = MaterialTheme.colorScheme.error) }

      if (outsideMonth.isNotEmpty()) {
        Text("Escolhas fora do extrato deste mês: ${outsideMonth.size}", style = MaterialTheme.typography.titleMedium)
        outsideMonth.forEach { choice ->
          Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("${choice.choice.categoryName} · ${choice.choice.updatedAt.formatDayHour()}")
            Text("Transação: ${choice.choice.transactionId}", style = MaterialTheme.typography.bodySmall)
            CategorySendingStatus(choice, remoteConfigured && !syncing && retryingCategory == null) {
              financeViewModel.retryCategory(choice.choice.transactionId) { enqueueSyncNow(context) }
            }
          }
        }
      }
      if (ruleSummary.total > 0) {
        Text("Regras: ${ruleSummary.sent} enviadas, ${ruleSummary.pending} pendentes, ${ruleSummary.rejected.size} recusadas")
        ruleSummary.rejected.forEach { rejected ->
          Text(rejected.rule.name, color = MaterialTheme.colorScheme.error)
          Text(ruleRejectionHint(rejected.lastError), style = MaterialTheme.typography.bodySmall)
        }
      }
      if (!remoteConfigured) {
        Text("Sincronização não configurada. As escolhas continuam salvas somente neste aparelho.")
      }
      Button(
        onClick = { enqueueSyncNow(context) },
        enabled = remoteConfigured && !syncing && choices.any { it.readState() == TransactionCategoryOverrideState.PENDING },
      ) {
        Text(if (syncing) "Enviando categorizações..." else "Enviar categorizações")
      }
      categoryError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
  }

  selection?.let { current ->
    CategorySelectionDialog(current, financeViewModel::selectCategory,
      financeViewModel::saveCategory, financeViewModel::cancelCategorySelection)
  }
  ruleOffer?.let { current ->
    RuleOfferDialog(current, financeViewModel::setRuleConfirmed,
      financeViewModel::createRule, financeViewModel::dismissRuleOffer)
  }
}

@Composable
private fun MonthReadingCard(dashboard: FinanceDashboard, today: LocalDate) {
  val share = remember(dashboard, today) { essentialShare(dashboard) }
  val invoices = remember(dashboard, today) {
    openInvoices(dashboard.accounts, dashboard.categories, dashboard.transactions, dashboard.previousMonth,
      dashboard.previousMonthKnown, today, APP_ZONE)
  }
  SectionCard(title = "Leitura do mês") {
    if (share == null) {
      Text("Sem saídas classificadas neste mês.")
    } else {
      share.essentialPercent?.let { Text("Essencial $it%, supérfluo ${100 - it}%.") }
      if (share.unclassifiedCents > 0) Text("Sem classificação: ${formatCurrency(share.unclassifiedCents)}.")
    }
    invoices.forEach { invoice ->
      when (invoice) {
        is OpenInvoice.Projection -> {
          Text("Fatura aberta de ${invoice.accountName}: ${formatCurrency(invoice.totalCents)}")
          val closeNote = if (invoice.closeEstimated) " (fechamento estimado)" else ""
          Text(
            "Fecha em ${invoice.daysToClose} ${if (invoice.daysToClose == 1) "dia" else "dias"}$closeNote.",
            style = MaterialTheme.typography.bodySmall,
          )
          if (invoice.pendingCount > 0) {
            Text(
              "Inclui ${invoice.pendingCount} ${if (invoice.pendingCount == 1) "compra pendente" else "compras pendentes"}.",
              style = MaterialTheme.typography.bodySmall,
            )
          }
        }
        is OpenInvoice.NoCloseDate -> Text("Sem data de fechamento para ${invoice.accountName}.")
        is OpenInvoice.NeedsRefresh -> Text("Atualize as contas para calcular a fatura de ${invoice.accountName}.")
      }
    }
  }
}

@Composable
private fun AllowanceCard(dashboard: FinanceDashboard, budgets: List<BudgetStatus>, today: LocalDate) {
  val detected = remember(dashboard) { detectedSubscriptions(dashboard, APP_ZONE) }
  // Sem o mes anterior a deteccao e parcial, entao nao se desconta assinatura nenhuma e a tela avisa.
  val pending = remember(dashboard, today) {
    if (detected.previousMonthKnown) pendingThisMonth(detected.subscriptions, dashboard.transactions, today) else emptyList()
  }
  val allowance = remember(dashboard, budgets, today) { dailyAllowance(dashboard.accounts, pending, budgets, today) }
  SectionCard(title = "Quanto posso gastar hoje") {
    when {
      allowance == null -> Text("Sem saldo de conta corrente para calcular.")
      !allowance.hasRoom -> Text("Sem folga neste mês")
      else -> {
        Text(formatCurrency(allowance.perDayCents), style = MaterialTheme.typography.headlineMedium)
        Text(
          "Livre no mês: ${formatCurrency(allowance.freeCents)}, em ${allowance.daysLeft} ${if (allowance.daysLeft == 1) "dia" else "dias"}, contando hoje.",
          style = MaterialTheme.typography.bodySmall,
        )
      }
    }
    if (!detected.previousMonthKnown) {
      Text("Sem as assinaturas, dados antigos. Atualize as contas.", style = MaterialTheme.typography.bodySmall)
    }
    Text("Saldo das contas correntes menos assinaturas e o que falta dos orçamentos. A fatura do cartão não entra.", style = MaterialTheme.typography.bodySmall)
  }
}

@Composable
private fun SubscriptionsCard(dashboard: FinanceDashboard, today: LocalDate) {
  val detected = remember(dashboard) { detectedSubscriptions(dashboard, APP_ZONE) }
  val pending = remember(dashboard, today) { pendingThisMonth(detected.subscriptions, dashboard.transactions, today) }
  if (detected.subscriptions.isEmpty() && detected.previousMonthKnown) return
  SectionCard(title = "Assinaturas") {
    if (!detected.previousMonthKnown) {
      Text("Os dados do mês anterior ainda não foram lidos. Atualize as contas para ver todas as assinaturas.", style = MaterialTheme.typography.bodySmall)
    }
    detected.subscriptions.forEach { subscription ->
      Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
          Text(subscription.name, modifier = Modifier.weight(1f))
          Text(formatCurrency(subscription.monthlyCents))
        }
        Text(
          "Última cobrança em ${subscription.lastChargeOn.format(DateTimeFormatter.ofPattern("dd/MM/yyyy"))}",
          style = MaterialTheme.typography.bodySmall,
        )
      }
    }
    if (detected.subscriptions.isNotEmpty()) {
      Text("Total por mês: ${formatCurrency(detected.totalMonthlyCents)}")
      Text("Ainda vão sair este mês: ${formatCurrency(pending.sumOf { it.monthlyCents })}")
    }
  }
}

@Composable
private fun BudgetCard(budgets: List<BudgetStatus>) {
  SectionCard(title = "Orçamentos do mês") {
    budgets.forEach { status ->
      val color = when (status.level) {
        100 -> MaterialTheme.colorScheme.error
        80 -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.primary
      }
      Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
          Text(status.item.title, modifier = Modifier.weight(1f))
          Text("${status.percent}%", color = color)
        }
        LinearProgressIndicator(
          progress = { (status.spentCents.toFloat() / status.limitCents).coerceIn(0f, 1f) },
          color = color,
          modifier = Modifier.fillMaxWidth(),
        )
        Text(
          "${formatCurrency(status.spentCents)} de ${formatCurrency(status.limitCents)}",
          style = MaterialTheme.typography.bodySmall,
        )
      }
    }
  }
}

@Composable
private fun GoalsCard(goals: List<GoalProgress>) {
  SectionCard(title = "Metas") {
    goals.forEach { goal ->
      val color = when (goal.state) {
        GoalState.REACHED -> MaterialTheme.colorScheme.tertiary
        GoalState.OVERDUE -> MaterialTheme.colorScheme.error
        GoalState.IN_PROGRESS -> MaterialTheme.colorScheme.primary
      }
      Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
          Text(goal.item.title, modifier = Modifier.weight(1f))
          Text("${goal.percent}%", color = color)
        }
        LinearProgressIndicator(
          progress = { goal.percent / 100f },
          color = color,
          modifier = Modifier.fillMaxWidth(),
        )
        Text(
          "${formatCurrency(goal.savedCents)} de ${formatCurrency(goal.targetCents)}",
          style = MaterialTheme.typography.bodySmall,
        )
        goal.item.dueOn?.let { due ->
          Text("Prazo: ${due.format(DateTimeFormatter.ofPattern("dd/MM/yyyy"))}", style = MaterialTheme.typography.bodySmall)
        }
        goal.monthlyNeededCents?.let {
          Text("Guardar ${formatCurrency(it)} por mês para chegar no prazo.", style = MaterialTheme.typography.bodySmall)
        }
        when (goal.state) {
          GoalState.REACHED -> Text("Meta alcançada.", color = color)
          GoalState.OVERDUE -> Text("Atrasada: faltam ${formatCurrency(goal.remainingCents)}.", color = color)
          GoalState.IN_PROGRESS -> Unit
        }
      }
    }
  }
}

@Composable
private fun DebtsCard(debts: List<Item>, suggestions: List<DebtSuggestion>, onSettle: (String) -> Unit) {
  val totals = remember(debts) { debtTotals(debts) }
  SectionCard(title = "Dívidas") {
    Text("Me devem: ${formatCurrency(totals.owedToMeCents)}")
    Text("Eu devo: ${formatCurrency(totals.iOweCents)}")
    suggestions.forEach { suggestion ->
      val transaction = suggestion.transaction
      val person = suggestion.debt.title
      val what = transaction.description ?: transaction.merchant ?: "Transação"
      val on = transaction.occurredAt.atZone(APP_ZONE).toLocalDate().format(DateTimeFormatter.ofPattern("dd/MM/yyyy"))
      val value = formatCurrency(abs(transaction.amountCents))
      Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
          if (transaction.amountCents > 0) "Entrou um Pix de $value de $what em $on. Dar baixa em $person?"
          else "Saiu um Pix de $value para $what em $on. Dar baixa em $person?",
        )
        // Duas dividas iguais da mesma pessoa casam com a mesma transacao: a data combinada diz qual e qual.
        val agreed = suggestion.debt.dueOn?.format(DateTimeFormatter.ofPattern("dd/MM/yyyy"))
        Text(
          "Dívida de $person: $value${agreed?.let { ", combinada para $it" }.orEmpty()}.",
          style = MaterialTheme.typography.bodySmall,
        )
        TextButton(onClick = { onSettle(suggestion.debt.id) }) { Text("Dar baixa") }
      }
    }
    Text("Só detecta Pix com o nome no extrato.", style = MaterialTheme.typography.bodySmall)
  }
}

@Composable
private fun RuleOfferDialog(
  offer: FinanceRuleOffer,
  onConfirmedChange: (Boolean) -> Unit,
  onCreate: () -> Unit,
  onDismiss: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Regra de categoria") },
    text = {
      Column(
        modifier = Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth().toggleable(
            value = offer.confirmed,
            enabled = !offer.saving,
            role = Role.Checkbox,
            onValueChange = onConfirmedChange,
          ).padding(vertical = 8.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Checkbox(checked = offer.confirmed, onCheckedChange = null, enabled = !offer.saving)
          Text("Sempre categorizar ${offer.merchant} como ${offer.categoryName}", modifier = Modifier.weight(1f))
        }
        Text(if (offer.direction == "expense") "Para saídas deste estabelecimento" else "Para entradas deste estabelecimento")
        offer.previousCategoryName?.let { Text("A regra atual usa a categoria $it.") }
        Text("Vale na próxima sincronização bancária, para as transações da janela reprocessada.",
          style = MaterialTheme.typography.bodySmall)
        offer.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
      }
    },
    confirmButton = {
      TextButton(onClick = onCreate, enabled = offer.confirmed && !offer.saving) {
        Text(if (offer.saving) "Salvando..." else if (offer.replacing) "Substituir regra" else "Criar regra")
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss, enabled = !offer.saving) { Text("Cancelar") }
    },
  )
}

@Composable
private fun CategorySendingStatus(
  choice: TransactionCategoryOverrideWithSync,
  retryEnabled: Boolean,
  onRetry: () -> Unit,
) {
  when (choice.readState()) {
    TransactionCategoryOverrideState.PENDING -> Text("Categoria salva neste aparelho. Envio pendente.")
    TransactionCategoryOverrideState.SYNCED -> Text("Categoria manual enviada")
    TransactionCategoryOverrideState.CONFLICT -> {
      Text("Categoria salva neste aparelho, mas o servidor recusou o envio", color = MaterialTheme.colorScheme.error)
      Text(when {
        choice.lastError.orEmpty().contains("23503") -> "A categoria não está disponível no servidor. Atualize as contas e escolha outra categoria."
        choice.lastError.orEmpty().contains("42501") -> "O servidor não autorizou esta alteração. Consulte o Diagnóstico."
        choice.lastError.orEmpty().contains("409") -> "A transação está indisponível para categorização. Atualize as contas."
        else -> "A alteração foi recusada pelo servidor. Atualize as contas e consulte o Diagnóstico para o motivo técnico."
      }, style = MaterialTheme.typography.bodySmall)
      TextButton(onClick = onRetry, enabled = retryEnabled) { Text("Tentar enviar") }
    }
    TransactionCategoryOverrideState.INVALID_INTEGRITY -> Text(
      "A categoria está salva, mas o registro de envio não foi encontrado. Consulte o Diagnóstico.",
      color = MaterialTheme.colorScheme.error,
    )
  }
}

@Composable
private fun CategorySelectionDialog(
  selection: FinanceCategorySelection,
  onSelect: (String) -> Unit,
  onSave: () -> Unit,
  onCancel: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onCancel,
    title = { Text("Escolher categoria") },
    text = {
      Column(
        modifier = Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Text(selection.transaction.description ?: selection.transaction.merchant ?: "Transação")
        Text(formatCurrency(selection.transaction.amountCents))
        selection.unavailableReason?.let { Text(it) }
        Column(modifier = Modifier.selectableGroup()) {
          selection.categories.forEach { category ->
            Row(
              modifier = Modifier.fillMaxWidth().selectable(
                selected = selection.selectedCategoryId == category.id,
                enabled = !selection.saving && selection.unavailableReason == null,
                role = Role.RadioButton,
                onClick = { onSelect(category.id) },
              ).padding(vertical = 8.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              RadioButton(selected = selection.selectedCategoryId == category.id, onClick = null,
                enabled = !selection.saving && selection.unavailableReason == null)
              Text(category.name, modifier = Modifier.weight(1f))
            }
          }
        }
        selection.ruleUnavailableReason?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        selection.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
      }
    },
    confirmButton = {
      TextButton(onClick = onSave,
        enabled = !selection.saving && selection.unavailableReason == null && selection.selectedCategoryId != null) {
        Text(if (selection.saving) "Salvando..." else "Salvar categoria")
      }
    },
    dismissButton = {
      TextButton(onClick = onCancel, enabled = !selection.saving) { Text("Cancelar") }
    },
  )
}

@Composable
private fun CashEntryRow(entry: Event) {
  Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
      Text(entry.title.orEmpty())
      val amount = formatAbsoluteCents(entry.amountCents ?: 0L)
      Text(if (entry.type == EventType.EXPENSE) "-R$ $amount" else "R$ $amount")
    }
    Text(entry.occurredAt.formatDayHour(), style = MaterialTheme.typography.bodySmall)
  }
}

private fun formatAbsoluteCents(cents: Long): String {
  val amount = BigDecimal.valueOf(cents).movePointLeft(2).abs().setScale(2).toPlainString().replace('.', ',')
  return amount
}

private fun formatCurrency(cents: Long): String =
  "${if (cents < 0) "-" else ""}R$ ${formatAbsoluteCents(cents)}"
