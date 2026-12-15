package com.saker.bresys.feature.reminders

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.saker.bresys.RootMenuContentPadding
import com.saker.bresys.core.data.Reminder
import com.saker.bresys.core.data.ReminderKind
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.feature.water.TimeLabel

@Composable
fun RemindersScreen(
  container: AppContainer,
  onNew: () -> Unit,
  onEdit: (reminderId: String) -> Unit,
  onOpenWater: () -> Unit,
  onOpenHealth: (reminderId: String) -> Unit,
  modifier: Modifier = Modifier,
) {
  val viewModel: RemindersViewModel = viewModel(factory = RemindersViewModel.factory(container))
  val reminders by viewModel.uiState.collectAsStateWithLifecycle()
  val medicineAdherence by viewModel.medicineAdherence.collectAsStateWithLifecycle()
  var pendingDelete by remember { mutableStateOf<Reminder?>(null) }

  LazyColumn(
    modifier = modifier.fillMaxWidth(),
    contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = RootMenuContentPadding),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    item {
      Button(onClick = onNew, modifier = Modifier.fillMaxWidth()) {
        Icon(Icons.Filled.Add, contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text("Adicionar")
      }
    }

    if (reminders.isEmpty()) {
      item {
        Text(text = "Nenhum lembrete ainda.", style = MaterialTheme.typography.bodyMedium)
      }
    }

    items(reminders, key = { it.id }) { reminder ->
      val isWater = reminder.kind == ReminderKind.WATER
      ReminderCard(
        reminder = reminder,
        medicineState = medicineAdherence[reminder.id],
        onOpen = { if (isWater) onOpenWater() else onEdit(reminder.id) },
        onOpenHealth = { onOpenHealth(reminder.id) },
        // A agua tem id fixo e tela propria, entao nao se apaga por aqui.
        onDelete = if (isWater) null else ({ pendingDelete = reminder }),
      )
    }
  }

  pendingDelete?.let { reminder ->
    AlertDialog(
      onDismissRequest = { pendingDelete = null },
      title = { Text("Apagar lembrete?") },
      text = { Text("\"${reminder.name}\" deixa de avisar e o histórico de disparos dele some. Não tem volta.") },
      confirmButton = {
        TextButton(
          onClick = {
            viewModel.delete(reminder.id)
            pendingDelete = null
          }
        ) {
          Text("Apagar")
        }
      },
      dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("Cancelar") } },
    )
  }
}

@Composable
private fun ReminderCard(
  reminder: Reminder,
  medicineState: MedicineAdherenceUiState?,
  onOpen: () -> Unit,
  onOpenHealth: () -> Unit,
  onDelete: (() -> Unit)?,
) {
  Card(modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen)) {
    Row(
      modifier = Modifier.padding(start = 16.dp, top = 12.dp, end = 4.dp, bottom = 12.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(reminder.name, style = MaterialTheme.typography.titleMedium)
        Text(kindLabel(reminder.kind) + if (reminder.enabled) "" else ", desligado", style = MaterialTheme.typography.bodySmall)
        Text(scheduleLabel(reminder), style = MaterialTheme.typography.bodyMedium)
        if (reminder.kind == ReminderKind.MEDICINE) {
          if (medicineState == null) {
            Text("Calculando adesão...", style = MaterialTheme.typography.bodySmall)
          } else {
            if (medicineState.pausedByIgnored) {
              Text(
                "Pausado por avisos ignorados",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
              )
            }
            val adherence = medicineState.adherence
            Text(
              text = adherence.percentage?.let { "Adesão aos avisos: $it%" }
                ?: "Sem avisos disparados para calcular",
              style = MaterialTheme.typography.bodyMedium,
            )
            Text(
              "${adherence.registeredCount} de ${adherence.firedCount} avisos respondidos",
              style = MaterialTheme.typography.bodySmall,
            )
            Text(
              "Sem registro até agora: ${adherence.unregisteredCount}",
              style = MaterialTheme.typography.bodySmall,
            )
            Text(
              text = if (adherence.notFiredCount == 1) "1 horário sem disparo"
                else "${adherence.notFiredCount} horários sem disparo",
              style = MaterialTheme.typography.bodySmall,
              color = if (adherence.notFiredCount > 0) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
              "Horários recuperados excluídos: ${adherence.recoveredExcludedCount}",
              style = MaterialTheme.typography.bodySmall,
            )
          }
          Text("Últimos 7 dias, com 5 minutos de folga.", style = MaterialTheme.typography.bodySmall)
          Text(
            "Mede respostas aos avisos, não todas as doses planejadas",
            style = MaterialTheme.typography.bodySmall,
          )
        }
      }
      IconButton(onClick = onOpenHealth) { Icon(Icons.Filled.MonitorHeart, contentDescription = "Saúde do lembrete") }
      if (onDelete != null) {
        IconButton(onClick = onDelete) { Icon(Icons.Filled.Delete, contentDescription = "Apagar") }
      }
    }
  }
}

internal fun kindLabel(kind: ReminderKind): String = when (kind) {
  ReminderKind.WATER -> "Água"
  ReminderKind.STRETCH -> "Alongamento"
  ReminderKind.MEDICINE -> "Remédio"
  ReminderKind.CUSTOM -> "Livre"
}

private fun scheduleLabel(reminder: Reminder): String {
  val schedule = reminder.schedule
  return when {
    schedule.atTimes.isNotEmpty() -> "Às " + schedule.atTimes.joinToString(", ") { it.format(TimeLabel) }
    schedule.everyMinutes != null ->
      "A cada ${schedule.everyMinutes} min, das ${schedule.from.format(TimeLabel)} às ${schedule.to.format(TimeLabel)}"
    else -> "Sem agenda"
  }
}
