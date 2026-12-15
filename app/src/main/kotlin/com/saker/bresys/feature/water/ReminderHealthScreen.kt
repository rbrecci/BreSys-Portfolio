package com.saker.bresys.feature.water

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.ui.GoalProgress
import com.saker.bresys.core.ui.SectionCard

@Composable
fun ReminderHealthScreen(
  container: AppContainer,
  reminderId: String,
  onOpenDiagnostics: () -> Unit,
  onOpenSettings: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val viewModel: ReminderHealthViewModel =
    viewModel(factory = ReminderHealthViewModel.factory(container, reminderId))
  val state by viewModel.uiState.collectAsStateWithLifecycle()

  LazyColumn(
    modifier = modifier.fillMaxWidth(),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp),
  ) {
    item {
      SectionCard(title = "Taxa de disparo em 7 dias") {
        if (!state.hasData) {
          Text(
            text = "Nenhum horário venceu ainda. Sem dado não há diagnóstico.",
            style = MaterialTheme.typography.bodyMedium,
          )
        } else {
          GoalProgress(
            current = "${(state.fireRate * 100).toInt()}%",
            target = "100%",
            fraction = state.fireRate,
          )
          Text(
            text = "${state.fired} de ${state.slotsDue} horários vibraram, e ${state.acted} viraram registro.",
            style = MaterialTheme.typography.bodyMedium,
          )
        }
      }
    }

    if (state.recoveredSlots > 0) {
      item {
        SectionCard(title = "Histórico recuperado") {
          Text(
            text = "${state.recoveredSlots} horário(s) recuperados ficam fora da medição deste aparelho.",
            style = MaterialTheme.typography.bodyMedium,
          )
        }
      }
    }

    if (state.hasData && state.findings.isEmpty()) {
      item {
        SectionCard(title = "Diagnóstico") {
          Text(
            text = "Nada a corrigir. O lembrete está disparando e virando registro.",
            style = MaterialTheme.typography.bodyMedium,
          )
        }
      }
    }

    items(state.findings, key = { it.diagnosis.name }) { finding ->
      SectionCard(title = finding.diagnosis.headline) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Text(text = finding.detail, style = MaterialTheme.typography.bodyMedium)
          Text(text = finding.diagnosis.nextStep, style = MaterialTheme.typography.bodySmall)
          if (finding.diagnosis.permissionRelated) {
            TextButton(onClick = onOpenDiagnostics) { Text("Abrir diagnóstico de permissões") }
          } else {
            TextButton(onClick = onOpenSettings) { Text("Mudar horário ou intervalo") }
          }
        }
      }
    }
  }
}
