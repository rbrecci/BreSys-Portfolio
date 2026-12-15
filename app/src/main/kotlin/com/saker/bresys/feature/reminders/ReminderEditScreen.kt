package com.saker.bresys.feature.reminders

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.saker.bresys.core.data.ReminderKind
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.ui.SectionCard
import com.saker.bresys.feature.water.NumberField
import com.saker.bresys.feature.water.SilentWindowDialog
import com.saker.bresys.feature.water.SwitchRow
import com.saker.bresys.feature.water.TimeLabel
import com.saker.bresys.feature.water.TimePickerDialog
import com.saker.bresys.feature.water.VibrationPreset

private val EditableKinds = listOf(ReminderKind.STRETCH, ReminderKind.MEDICINE, ReminderKind.CUSTOM)

private enum class PickingTime { ADD, FROM, TO }

@Composable
fun ReminderEditScreen(
  container: AppContainer,
  reminderId: String?,
  onEnsureNotificationPermission: () -> Unit,
  onBack: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val viewModel: ReminderEditViewModel = viewModel(factory = ReminderEditViewModel.factory(container, reminderId))
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  var picking by remember { mutableStateOf<PickingTime?>(null) }
  var addingSilentWindow by remember { mutableStateOf(false) }

  LaunchedEffect(state.saved) {
    if (state.saved) onBack()
  }

  Column(
    modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      IconButton(onClick = onBack) {
        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Voltar para lembretes")
      }
      Text(
        text = if (reminderId == null) "Novo lembrete" else "Editar lembrete",
        style = MaterialTheme.typography.titleMedium,
      )
    }

    when {
      state.loading -> Text("Carregando lembrete", style = MaterialTheme.typography.bodyMedium)
      state.notFound -> Text("Lembrete não encontrado.", style = MaterialTheme.typography.bodyMedium)
      else -> {
        SectionCard(title = "Lembrete") {
          OutlinedTextField(
            value = state.name,
            onValueChange = viewModel::setName,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Nome *") },
            singleLine = true,
          )
          Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            EditableKinds.forEach { kind ->
              FilterChip(
                selected = state.kind == kind,
                onClick = { viewModel.setKind(kind) },
                label = { Text(kindLabel(kind)) },
              )
            }
          }
          SwitchRow(
            label = "Lembrete ligado",
            checked = state.enabled,
            onCheckedChange = viewModel::setEnabled,
          )
        }

        SectionCard(title = "Quando avisar") {
          Text(
            text = "Horários fixos valem no lugar do intervalo. Sem nenhum horário, o aviso repete no intervalo.",
            style = MaterialTheme.typography.bodySmall,
          )
          state.atTimes.forEachIndexed { index, time ->
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
              Text(
                text = time.format(TimeLabel),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(end = 8.dp),
              )
              IconButton(onClick = { viewModel.removeTime(index) }) {
                Icon(Icons.Filled.Delete, contentDescription = "Remover horário")
              }
            }
          }
          TextButton(onClick = { picking = PickingTime.ADD }) {
            Icon(Icons.Filled.Add, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Adicionar horário")
          }
          if (state.atTimes.isEmpty()) {
            NumberField(
              label = "Intervalo em minutos ($MIN_EVERY_MINUTES a $MAX_EVERY_MINUTES)",
              value = state.everyMinutes?.toString().orEmpty(),
              onValueChange = { text -> viewModel.setEveryMinutes(text.toIntOrNull()) },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              OutlinedButton(onClick = { picking = PickingTime.FROM }) { Text("De ${state.from.format(TimeLabel)}") }
              OutlinedButton(onClick = { picking = PickingTime.TO }) { Text("Até ${state.to.format(TimeLabel)}") }
            }
          }
        }

        SectionCard(title = "Janelas de silêncio") {
          Text(
            text = "Nada vibra dentro da janela. Janela que atravessa a meia-noite é aceita.",
            style = MaterialTheme.typography.bodySmall,
          )
          state.silentWindows.forEachIndexed { index, window ->
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
              Text(
                text = "${window.from.format(TimeLabel)} até ${window.to.format(TimeLabel)}",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(end = 8.dp),
              )
              IconButton(onClick = { viewModel.removeSilentWindow(index) }) {
                Icon(Icons.Filled.Delete, contentDescription = "Remover janela")
              }
            }
          }
          TextButton(onClick = { addingSilentWindow = true }) {
            Icon(Icons.Filled.Add, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Adicionar janela")
          }
        }

        SectionCard(title = "Vibração") {
          Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            VibrationPreset.entries.forEach { preset ->
              FilterChip(
                selected = state.vibration == preset,
                onClick = { viewModel.setVibration(preset) },
                label = { Text(preset.label) },
              )
            }
          }
          SwitchRow(
            label = "Escalar a vibração quando ignorado",
            checked = state.escalate,
            onCheckedChange = viewModel::setEscalate,
          )
        }

        SectionCard(title = "Pausa por ignorado") {
          NumberField(
            label = "Quantos ignorados pausam a cobrança",
            value = state.skipAfterIgnored.toString(),
            onValueChange = { text -> text.toIntOrNull()?.let(viewModel::setSkipAfterIgnored) },
          )
          Text(
            text = "Ao ignorar esse número de avisos seguidos, a cobrança pausa até você registrar algo.",
            style = MaterialTheme.typography.bodySmall,
          )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          Button(
            onClick = {
              // O lembrete nasce ligado, entao o switch nunca e tocado no primeiro uso.
              if (state.enabled) onEnsureNotificationPermission()
              viewModel.save()
            },
            enabled = state.canSave,
          ) {
            Text("Salvar")
          }
          OutlinedButton(onClick = onBack) { Text("Cancelar") }
        }
      }
    }
    Spacer(Modifier.height(8.dp))
  }

  when (picking) {
    PickingTime.ADD ->
      TimePickerDialog(
        title = "Novo horário",
        initial = state.from,
        onDismiss = { picking = null },
        onConfirm = { time ->
          viewModel.addTime(time)
          picking = null
        },
      )
    PickingTime.FROM ->
      TimePickerDialog(
        title = "Início da atividade",
        initial = state.from,
        onDismiss = { picking = null },
        onConfirm = { time ->
          viewModel.setFrom(time)
          picking = null
        },
      )
    PickingTime.TO ->
      TimePickerDialog(
        title = "Fim da atividade",
        initial = state.to,
        onDismiss = { picking = null },
        onConfirm = { time ->
          viewModel.setTo(time)
          picking = null
        },
      )
    null -> Unit
  }

  if (addingSilentWindow) {
    SilentWindowDialog(
      onDismiss = { addingSilentWindow = false },
      onConfirm = { window ->
        viewModel.addSilentWindow(window)
        addingSilentWindow = false
      },
    )
  }
}
