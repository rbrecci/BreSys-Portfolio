package com.saker.bresys.feature.items

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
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
import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.data.Item
import com.saker.bresys.core.data.ItemRepeat
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.items.BIRTH_YEAR_KEY
import com.saker.bresys.core.items.DUE_KEY
import com.saker.bresys.core.items.FieldSpec
import com.saker.bresys.core.items.FieldType
import com.saker.bresys.core.items.ItemKindSpec
import com.saker.bresys.core.items.RegistrosKinds
import com.saker.bresys.core.items.TITLE_KEY
import com.saker.bresys.core.items.birthdayAge
import com.saker.bresys.core.items.inputText
import com.saker.bresys.core.items.nextDueOn
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

private val DateLabel: DateTimeFormatter =
  DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.forLanguageTag("pt-BR"))

private enum class PendingAction { ARCHIVE, DELETE }

@Composable
fun ItemsScreen(
  container: AppContainer,
  onNew: (kind: String) -> Unit,
  onEdit: (kind: String, itemId: String) -> Unit,
  modifier: Modifier = Modifier,
) {
  val viewModel: ItemsViewModel = viewModel(factory = ItemsViewModel.factory(container, APP_ZONE))
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  var pending by remember { mutableStateOf<Pair<PendingAction, Item>?>(null) }

  LazyColumn(
    modifier = modifier.fillMaxWidth(),
    contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = RootMenuContentPadding),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    item {
      Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        RegistrosKinds.forEach { spec ->
          FilterChip(
            selected = state.kind.kind == spec.kind,
            onClick = { viewModel.selectKind(spec.kind) },
            leadingIcon = { Icon(spec.icon, contentDescription = null) },
            label = { Text(spec.label) },
          )
        }
      }
    }

    item {
      Button(onClick = { onNew(state.kind.kind) }, modifier = Modifier.fillMaxWidth()) {
        Icon(Icons.Filled.Add, contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text("Adicionar")
      }
    }

    if (state.items.isEmpty()) {
      item {
        Text(
          text = "Nenhum registro deste tipo ainda.",
          style = MaterialTheme.typography.bodyMedium,
        )
      }
    }

    items(state.items, key = { it.id }) { item ->
      ItemCard(
        spec = state.kind,
        item = item,
        today = state.today,
        onEdit = { onEdit(item.kind, item.id) },
        onArchive = { pending = PendingAction.ARCHIVE to item },
        onDelete = { pending = PendingAction.DELETE to item },
      )
    }
  }

  pending?.let { (action, item) ->
    AlertDialog(
      onDismissRequest = { pending = null },
      title = { Text(if (action == PendingAction.DELETE) "Apagar registro?" else "Arquivar registro?") },
      text = {
        Text(
          if (action == PendingAction.DELETE) "\"${item.title}\" será apagado de vez e não tem volta."
          else "\"${item.title}\" sai da lista e deixa de avisar. Os dados continuam guardados."
        )
      },
      confirmButton = {
        TextButton(
          onClick = {
            if (action == PendingAction.DELETE) viewModel.delete(item.id) else viewModel.archive(item.id)
            pending = null
          }
        ) {
          Text(if (action == PendingAction.DELETE) "Apagar" else "Arquivar")
        }
      },
      dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancelar") } },
    )
  }
}

@Composable
private fun ItemCard(
  spec: ItemKindSpec,
  item: Item,
  today: LocalDate,
  onEdit: () -> Unit,
  onArchive: () -> Unit,
  onDelete: () -> Unit,
) {
  Card(modifier = Modifier.fillMaxWidth().clickable(onClick = onEdit)) {
    Row(
      modifier = Modifier.padding(start = 16.dp, top = 12.dp, end = 4.dp, bottom = 12.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(item.title, style = MaterialTheme.typography.titleMedium)
        detailLines(spec, item, today).forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
      }
      IconButton(onClick = onArchive) { Icon(Icons.Filled.Archive, contentDescription = "Arquivar") }
      IconButton(onClick = onDelete) { Icon(Icons.Filled.Delete, contentDescription = "Apagar") }
    }
  }
}

private fun detailLines(spec: ItemKindSpec, item: Item, today: LocalDate): List<String> = buildList {
  spec.fields
    .filter { it.key != TITLE_KEY && it.key != DUE_KEY }
    .forEach { field ->
      val stored = item.data[field.key]?.takeIf { it.isNotEmpty() } ?: return@forEach
      add("${field.label}: ${displayValue(field, stored)}")
    }

  val dueLabel = spec.fields.firstOrNull { it.key == DUE_KEY }?.label ?: return@buildList
  val next = nextDueOn(item, today)
  if (next == null) {
    add("$dueLabel: não informada")
  } else if (item.repeat == ItemRepeat.YEARLY) {
    add("Próxima data: ${next.format(DateLabel)} (${relativeDay(next, today)})")
    birthdayAge(item.data[BIRTH_YEAR_KEY], next)?.let { age ->
      add("Faz $age ${if (age == 1) "ano" else "anos"}")
    }
  } else {
    add("$dueLabel: ${next.format(DateLabel)} (${relativeDay(next, today)})")
  }
}

private fun displayValue(field: FieldSpec, stored: String): String =
  when (val type = field.type) {
    is FieldType.Choice -> type.labelOf(stored)
    FieldType.Money -> "R$ ${inputText(field, stored)}"
    FieldType.Date -> runCatching { LocalDate.parse(stored).format(DateLabel) }.getOrDefault(stored)
    FieldType.Bool -> if (stored == "true") "Sim" else "Não"
    else -> stored
  }

private fun relativeDay(date: LocalDate, today: LocalDate): String {
  val days = ChronoUnit.DAYS.between(today, date)
  return when {
    days == 0L -> "hoje"
    days == 1L -> "amanhã"
    days == -1L -> "ontem"
    days > 1 -> "em $days dias"
    else -> "há ${-days} dias"
  }
}
