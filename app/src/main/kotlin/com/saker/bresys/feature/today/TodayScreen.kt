package com.saker.bresys.feature.today

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.LocalDrink
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.saker.bresys.RootMenuContentPadding
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.hydration.WaterGoalReason
import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.ui.GoalProgress
import com.saker.bresys.core.ui.SectionCard
import com.saker.bresys.core.ui.formatDayHeader
import com.saker.bresys.core.ui.formatHour
import com.saker.bresys.core.ui.formatQuantity
import com.saker.bresys.core.ui.label

@Composable
fun TodayScreen(
  container: AppContainer,
  onOpenWaterSettings: () -> Unit,
  onOpenReminderHealth: () -> Unit,
  onOpenTasks: () -> Unit,
  onOpenHabits: () -> Unit,
  onOpenFocus: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val viewModel: TodayViewModel = viewModel(factory = TodayViewModel.factory(container, APP_ZONE))
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  LaunchedEffect(viewModel) { viewModel.onEnter() }

  Box(modifier = modifier.fillMaxSize()) {
    TodayContent(
      state = state,
      container = container,
      onOpenTasks = onOpenTasks,
      onOpenHabits = onOpenHabits,
      onOpenFocus = onOpenFocus,
      onRecordCup = viewModel::recordCup,
      onConfirm = viewModel::confirm,
      onDismiss = viewModel::dismiss,
      onOpenWaterSettings = onOpenWaterSettings,
      onOpenReminderHealth = onOpenReminderHealth,
    )
  }
}

@Composable
private fun TodayContent(
  state: TodayUiState,
  container: AppContainer,
  onOpenTasks: () -> Unit,
  onOpenHabits: () -> Unit,
  onOpenFocus: () -> Unit,
  onRecordCup: () -> Unit,
  onConfirm: (String) -> Unit,
  onDismiss: (String) -> Unit,
  onOpenWaterSettings: () -> Unit,
  onOpenReminderHealth: () -> Unit,
  modifier: Modifier = Modifier,
) {
  LazyColumn(
    modifier = modifier.fillMaxWidth(),
    // O rodape sobra para o botao de voz nao cobrir o ultimo card.
    contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = RootMenuContentPadding),
    verticalArrangement = Arrangement.spacedBy(16.dp),
  ) {
    item {
      SectionCard(title = "Hidratação de hoje") {
        if (state.waterTarget == null) {
          Text(
            text = "Sem meta definida. Configure o lembrete de água para acompanhar o progresso.",
            style = MaterialTheme.typography.bodyMedium,
          )
        } else {
          GoalProgress(
            current = "${formatQuantity(state.waterTotal)} ${state.waterUnit}",
            target = "${formatQuantity(state.waterTarget)} ${state.waterUnit}",
            fraction = state.waterFraction,
          )
          Text(
            text =
              if (state.waterRemaining <= 0.0) "Meta do dia batida."
              else "Faltam ${formatQuantity(state.waterRemaining)} ${state.waterUnit}.",
            style = MaterialTheme.typography.bodyMedium,
          )
        }
        state.waterGoalReason?.let { reason ->
          Text(
            text = when (reason) {
              WaterGoalReason.ADAPTIVE -> "Meta ajustada pelo peso e clima."
              WaterGoalReason.DISABLED -> "Ajuste desligado. Vale a meta base."
              WaterGoalReason.NO_CITY -> "Sem cidade selecionada. Vale a meta base."
              WaterGoalReason.OFFLINE -> "Sem conexão. Vale a meta base."
              WaterGoalReason.NO_CURRENT_WEATHER -> "Sem clima válido de hoje. Vale a meta base."
              WaterGoalReason.INVALID_BASE -> "Configure uma meta base maior que zero."
            },
            style = MaterialTheme.typography.bodySmall,
          )
        }
        Button(
          onClick = onRecordCup,
          modifier = Modifier.fillMaxWidth().height(64.dp),
        ) {
          Icon(Icons.Filled.LocalDrink, contentDescription = null)
          Spacer(Modifier.width(8.dp))
          Text(
            text = "Registrar ${formatQuantity(state.stepQuantity)} ${state.waterUnit}",
            style = MaterialTheme.typography.titleMedium,
          )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          TextButton(onClick = onOpenWaterSettings) {
            Icon(Icons.Filled.Tune, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Configurar lembrete")
          }
          TextButton(onClick = onOpenReminderHealth) {
            Icon(Icons.Filled.MonitorHeart, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Saúde")
          }
        }
        if (!state.reminderEnabled) {
          Text(
            text = "O lembrete de água está desligado.",
            style = MaterialTheme.typography.bodySmall,
          )
        }
      }
    }

    item { TodayTasksCard(container = container, onOpenTasks = onOpenTasks) }

    item { TodayHabitsCard(container = container, onOpenHabits = onOpenHabits) }

    item { MoodEnergyCard(container = container) }

    item { TodayFocusCard(container = container, onOpenFocus = onOpenFocus) }

    item {
      SectionCard(title = "Próximos 7 dias") {
        if (state.upcoming.isEmpty()) {
          Text(text = "Nada com data nos próximos 7 dias.", style = MaterialTheme.typography.bodyMedium)
        } else {
          state.upcoming.forEach { notice ->
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Text(
                text = notice.item.title,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
              )
              Text(
                text = notice.occurrence.formatDayHeader(state.date),
                style = MaterialTheme.typography.bodyMedium,
              )
            }
          }
        }
      }
    }

    if (state.syncPending > 0) {
      item {
        SectionCard(title = "Fila de sincronização") {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Filled.CloudOff, contentDescription = null)
            Text(
              text =
                "${state.syncPending} registro(s) esperando. O dado está salvo no aparelho e sobe " +
                  "no próximo ciclo de sincronização.",
              style = MaterialTheme.typography.bodyMedium,
            )
          }
        }
      }
    }

    item {
      SectionCard(title = "Eventos de hoje") {
        if (state.countsByType.isEmpty()) {
          Text(text = "Nada registrado ainda.", style = MaterialTheme.typography.bodyMedium)
        } else {
          Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            state.countsByType.forEach { entry ->
              AssistChip(onClick = {}, label = { Text("${entry.type.label()}: ${entry.count}") })
            }
          }
        }
      }
    }

    if (state.pending.isNotEmpty()) {
      item {
        Text(
          text = "Esperando confirmação",
          style = MaterialTheme.typography.titleMedium,
          modifier = Modifier.padding(top = 8.dp),
        )
      }
      items(state.pending, key = { it.id }) { event ->
        PendingRow(event = event, onConfirm = { onConfirm(event.id) }, onDismiss = { onDismiss(event.id) })
      }
    }
  }
}

@Composable
private fun PendingRow(event: Event, onConfirm: () -> Unit, onDismiss: () -> Unit) {
  SectionCard(title = "${event.occurredAt.formatHour()}  ${event.type.label()}") {
    Text(text = event.title ?: event.rawText ?: "Sem título", style = MaterialTheme.typography.bodyMedium)
    event.quantity?.let { quantity ->
      Text(
        text = "${formatQuantity(quantity)} ${event.unit.orEmpty()}".trim(),
        style = MaterialTheme.typography.bodySmall,
      )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      IconButton(onClick = onConfirm) { Icon(Icons.Filled.Check, contentDescription = "Confirmar") }
      IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, contentDescription = "Descartar") }
    }
  }
}
