package com.saker.bresys.feature.tasks

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.saker.bresys.RootMenuContentPadding
import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.data.Item
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.items.PRIORITY_KEY
import com.saker.bresys.core.items.postponedCount
import java.time.LocalDate
import java.time.temporal.ChronoUnit

private enum class TaskTab(val label: String, val empty: String) {
  TODAY("Hoje", "Nada para hoje."),
  INBOX("Caixa de entrada", "Caixa de entrada vazia."),
  UPCOMING("Próximas", "Nada agendado pela frente."),
  ZOMBIES("Zumbis", "Nenhuma tarefa zumbi."),
}

@Composable
fun TasksScreen(
  container: AppContainer,
  onNew: () -> Unit,
  onEdit: (itemId: String) -> Unit,
  modifier: Modifier = Modifier,
) {
  val viewModel: TasksViewModel = viewModel(factory = TasksViewModel.factory(container, APP_ZONE))
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val notice by viewModel.notice.collectAsStateWithLifecycle()
  var tab by rememberSaveable { mutableStateOf(TaskTab.TODAY) }
  var draft by rememberSaveable { mutableStateOf("") }
  val snackbar = remember { SnackbarHostState() }

  // A janela de 6 segundos e do ViewModel: quando o aviso vira nulo, este efeito reinicia e a barra some.
  LaunchedEffect(notice) {
    val current = notice ?: return@LaunchedEffect
    val result =
      snackbar.showSnackbar(
        message = "Concluída: ${current.title}",
        actionLabel = "Desfazer",
        duration = SnackbarDuration.Indefinite,
      )
    if (result == SnackbarResult.ActionPerformed) viewModel.undo(current.receipt) else viewModel.dismissNotice(current)
  }

  val board = state.board
  val counts =
    mapOf(
      TaskTab.TODAY to board.overdue.size + board.today.size,
      TaskTab.INBOX to board.inbox.size,
      TaskTab.UPCOMING to board.upcoming.size,
      TaskTab.ZOMBIES to board.zombies.size,
    )
  val rows =
    when (tab) {
      TaskTab.TODAY -> board.overdue + board.today
      TaskTab.INBOX -> board.inbox
      TaskTab.UPCOMING -> board.upcoming
      TaskTab.ZOMBIES -> board.zombies
    }
  val add = {
    if (draft.isNotBlank()) {
      viewModel.quickAdd(draft)
      draft = ""
    }
  }

  Box(modifier = modifier.fillMaxSize()) {
    LazyColumn(
      modifier = Modifier.fillMaxWidth(),
      contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = RootMenuContentPadding),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      item {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            label = { Text("Nova tarefa") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { add() }),
            modifier = Modifier.weight(1f),
          )
          Button(onClick = { add() }, enabled = draft.isNotBlank()) { Text("Adicionar") }
        }
      }

      item {
        Row(
          modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          TaskTab.entries.forEach { entry ->
            FilterChip(
              selected = tab == entry,
              onClick = { tab = entry },
              label = { Text("${entry.label} ${counts.getValue(entry)}") },
            )
          }
        }
      }

      item {
        TextButton(onClick = onNew) { Text("Nova tarefa completa") }
      }

      if (rows.isEmpty()) {
        item { Text(text = tab.empty, style = MaterialTheme.typography.bodyMedium) }
      }

      items(rows, key = { it.id }) { item ->
        TaskRow(
          item = item,
          today = state.today,
          tab = tab,
          enabled = item.id !in state.busy,
          onComplete = { viewModel.complete(item) },
          onPostpone = { viewModel.postpone(item) },
          onEdit = { onEdit(item.id) },
          onGiveUp = { viewModel.giveUp(item) },
        )
      }
    }

    SnackbarHost(
      hostState = snackbar,
      modifier = Modifier.align(Alignment.BottomCenter).padding(start = 16.dp, end = 16.dp, bottom = RootMenuContentPadding),
    )
  }
}

@Composable
private fun TaskRow(
  item: Item,
  today: LocalDate,
  tab: TaskTab,
  enabled: Boolean,
  onComplete: () -> Unit,
  onPostpone: () -> Unit,
  onEdit: () -> Unit,
  onGiveUp: () -> Unit,
) {
  Card(modifier = Modifier.fillMaxWidth()) {
    Row(
      modifier = Modifier.padding(start = 16.dp, top = 12.dp, end = 4.dp, bottom = 12.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(item.title, style = MaterialTheme.typography.titleMedium)
        Text(detailLine(item, today, tab), style = MaterialTheme.typography.bodyMedium)
      }
      IconButton(onClick = onComplete, enabled = enabled) {
        Icon(Icons.Filled.Check, contentDescription = "Concluir")
      }
      when (tab) {
        TaskTab.INBOX -> TextButton(onClick = onEdit) { Text("Dar data") }
        TaskTab.ZOMBIES -> {
          IconButton(onClick = onEdit) { Icon(Icons.Filled.Edit, contentDescription = "Editar") }
          IconButton(onClick = onGiveUp, enabled = enabled) {
            Icon(Icons.Filled.Archive, contentDescription = "Desistir")
          }
        }
        else -> {
          IconButton(onClick = onPostpone, enabled = enabled && item.dueOn != null) {
            Icon(Icons.Filled.Schedule, contentDescription = "Adiar")
          }
          IconButton(onClick = onEdit) { Icon(Icons.Filled.Edit, contentDescription = "Editar") }
        }
      }
    }
  }
}

private fun detailLine(item: Item, today: LocalDate, tab: TaskTab): String =
  buildList {
      add(priorityLabel(item))
      item.projectSlug?.let { add("Projeto: $it") }
      item.dueOn?.let { add(dueLabel(it, today)) }
      if (tab == TaskTab.ZOMBIES) add("Adiada ${postponedCount(item)} vezes")
    }
    .joinToString(" · ")

private fun priorityLabel(item: Item): String =
  when (item.data[PRIORITY_KEY]) {
    "high" -> "Alta"
    "low" -> "Baixa"
    else -> "Normal"
  }

private fun dueLabel(due: LocalDate, today: LocalDate): String {
  val days = ChronoUnit.DAYS.between(today, due)
  return when {
    days < -1 -> "atrasada há ${-days} dias"
    days == -1L -> "atrasada há 1 dia"
    days == 0L -> "hoje"
    days == 1L -> "amanhã"
    else -> "em $days dias"
  }
}
