package com.saker.bresys.feature.focus

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.saker.bresys.RootMenuContentPadding
import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.focus.FOCUS_DEFAULT_MINUTES
import com.saker.bresys.core.focus.FOCUS_PRESETS
import com.saker.bresys.core.focus.FocusStatus
import com.saker.bresys.core.notify.MiuiSetup
import com.saker.bresys.core.ui.SectionCard

private enum class PendingFocusAction { START, RESUME }

@Composable
fun FocusScreen(
  container: AppContainer,
  onEnsureNotificationPermission: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val viewModel: FocusViewModel = viewModel(factory = FocusViewModel.factory(container, APP_ZONE, context))
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val notice by viewModel.notice.collectAsStateWithLifecycle()
  var plannedMinutes by rememberSaveable { mutableStateOf(FOCUS_DEFAULT_MINUTES) }
  var selectedTaskId by rememberSaveable { mutableStateOf<String?>(null) }
  var pendingAction by rememberSaveable { mutableStateOf<PendingFocusAction?>(null) }
  var permissionRequested by rememberSaveable { mutableStateOf(false) }
  val snackbar = remember { SnackbarHostState() }
  val selectedTask = state.tasks.firstOrNull { it.id == selectedTaskId }
  val notificationsEnabled =
    MiuiSetup.notificationsGranted(context) && NotificationManagerCompat.from(context).areNotificationsEnabled()

  LaunchedEffect(notice) {
    val message = notice ?: return@LaunchedEffect
    snackbar.showSnackbar(message)
    viewModel.dismissNotice()
  }

  LaunchedEffect(state.status) {
    if (pendingAction == PendingFocusAction.START && state.status != FocusStatus.IDLE ||
      pendingAction == PendingFocusAction.RESUME && state.status != FocusStatus.INTERRUPTED) {
      pendingAction = null
    }
  }

  val startOrResume: (PendingFocusAction) -> Unit = { action ->
    if (notificationsEnabled) {
      onEnsureNotificationPermission()
      when (action) {
        PendingFocusAction.START -> viewModel.start(plannedMinutes, selectedTask)
        PendingFocusAction.RESUME -> viewModel.resume()
      }
    } else {
      permissionRequested = false
      pendingAction = action
    }
  }

  Box(modifier = modifier.fillMaxSize()) {
    LazyColumn(
      modifier = Modifier.fillMaxWidth(),
      contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = RootMenuContentPadding),
      verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      item {
        SectionCard(title = "Foco") {
          when (state.status) {
            FocusStatus.IDLE -> {
              Text("Duração", style = MaterialTheme.typography.titleSmall)
              Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                FOCUS_PRESETS.forEach { minutes ->
                  FilterChip(
                    selected = plannedMinutes == minutes,
                    onClick = { plannedMinutes = minutes },
                    label = { Text("$minutes min") },
                  )
                }
              }
              Text("Tarefa opcional", style = MaterialTheme.typography.titleSmall)
              Column(modifier = Modifier.selectableGroup()) {
                FocusTaskOption(
                  title = "Sem tarefa",
                  selected = selectedTask == null,
                  onClick = { selectedTaskId = null },
                )
                state.tasks.forEach { task ->
                  FocusTaskOption(
                    title = task.title,
                    selected = selectedTask?.id == task.id,
                    onClick = { selectedTaskId = task.id },
                  )
                }
              }
              if (state.tasks.isEmpty()) {
                Text("Nenhuma tarefa aberta.", style = MaterialTheme.typography.bodySmall)
              }
              Button(
                onClick = { startOrResume(PendingFocusAction.START) },
                modifier = Modifier.fillMaxWidth(),
              ) { Text("Iniciar foco") }
            }
            FocusStatus.RUNNING -> {
              state.session?.title?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
              val seconds = state.remainingSeconds
              Text(
                text = "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}",
                style = MaterialTheme.typography.displayLarge,
              )
              Button(onClick = viewModel::stop, modifier = Modifier.fillMaxWidth()) { Text("Parar") }
            }
            FocusStatus.INTERRUPTED -> {
              state.session?.title?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
              Text(
                "O Android encerrou o foco antes do fim. Passaram ${state.elapsedMinutes} min.",
                style = MaterialTheme.typography.bodyMedium,
              )
              Button(
                onClick = { startOrResume(PendingFocusAction.RESUME) },
                modifier = Modifier.fillMaxWidth(),
              ) { Text("Retomar") }
              OutlinedButton(onClick = viewModel::registerAndClose, modifier = Modifier.fillMaxWidth()) {
                Text("Registrar ${state.elapsedMinutes} min e encerrar")
              }
              Text(
                "Na MIUI, remova a restrição de bateria e permita o início automático do BreSys. " +
                  "Essas opções não podem ser verificadas pelo app.",
                style = MaterialTheme.typography.bodySmall,
              )
              TextButton(onClick = { MiuiSetup.openBatterySaver(context) }) { Text("Abrir bateria") }
              TextButton(onClick = { MiuiSetup.openAutostart(context) }) { Text("Abrir início automático") }
            }
            FocusStatus.ENDED_UNRECORDED -> {
              state.session?.let { session ->
                session.title?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
                Text(
                  "O foco terminou com o app fechado. Registrar ${session.plannedMinutes} min?",
                  style = MaterialTheme.typography.bodyMedium,
                )
                Button(onClick = viewModel::registerAndClose, modifier = Modifier.fillMaxWidth()) {
                  Text("Registrar")
                }
                OutlinedButton(onClick = viewModel::discard, modifier = Modifier.fillMaxWidth()) {
                  Text("Descartar")
                }
              }
            }
          }
        }
      }
      item {
        SectionCard(title = "Hoje") {
          Text(
            "Hoje: ${state.summary.sessions} sessões, ${state.summary.minutes} min",
            style = MaterialTheme.typography.bodyMedium,
          )
        }
      }
    }
    SnackbarHost(
      hostState = snackbar,
      modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = RootMenuContentPadding),
    )
  }

  pendingAction?.let { action ->
    AlertDialog(
      onDismissRequest = { pendingAction = null },
      title = { Text("Aviso ao terminar") },
      text = {
        Text(
          "Sem permissão de notificação, o foco continua, mas o fim não será notificado. " +
            "Peça a permissão antes de iniciar. Se você negar, ainda pode continuar sem o aviso.",
        )
      },
      confirmButton = {
        TextButton(
          onClick = {
            if (!permissionRequested) {
              permissionRequested = true
              onEnsureNotificationPermission()
            } else {
              pendingAction = null
              when (action) {
                PendingFocusAction.START -> viewModel.start(plannedMinutes, selectedTask)
                PendingFocusAction.RESUME -> viewModel.resume()
              }
            }
          },
        ) {
          Text(
            when {
              !permissionRequested -> "Pedir permissão"
              !notificationsEnabled -> if (action == PendingFocusAction.RESUME) "Retomar sem aviso" else "Iniciar sem aviso"
              action == PendingFocusAction.RESUME -> "Retomar"
              else -> "Iniciar foco"
            },
          )
        }
      },
      dismissButton = { TextButton(onClick = { pendingAction = null }) { Text("Cancelar") } },
    )
  }
}

@Composable
private fun FocusTaskOption(title: String, selected: Boolean, onClick: () -> Unit) {
  Row(
    modifier = Modifier.fillMaxWidth().selectable(selected = selected, onClick = onClick, role = Role.RadioButton)
      .padding(vertical = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    RadioButton(selected = selected, onClick = null)
    Text(title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 8.dp))
  }
}
