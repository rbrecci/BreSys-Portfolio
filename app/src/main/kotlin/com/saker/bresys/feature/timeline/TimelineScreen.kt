package com.saker.bresys.feature.timeline

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.saker.bresys.RootMenuContentPadding
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.ui.formatDayHeader
import com.saker.bresys.core.ui.formatHour
import com.saker.bresys.core.ui.formatQuantity
import com.saker.bresys.core.ui.label

@Composable
fun TimelineScreen(container: AppContainer, modifier: Modifier = Modifier) {
  val viewModel: TimelineViewModel = viewModel(factory = TimelineViewModel.factory(container, APP_ZONE))
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  var editing by remember { mutableStateOf<Event?>(null) }

  Column(modifier = modifier.fillMaxWidth()) {
    Filters(
      query = state.query,
      onText = viewModel::setText,
      onPeriod = viewModel::setPeriod,
      onType = viewModel::toggleType,
      onSource = viewModel::toggleSource,
      onStatus = viewModel::toggleStatus,
      onClear = viewModel::clearFilters,
    )

    if (state.groups.isEmpty()) {
      Text(
        text = "Nenhum evento com esses filtros.",
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.padding(16.dp),
      )
      return@Column
    }

    LazyColumn(
      contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = RootMenuContentPadding),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      state.groups.forEach { group ->
        item(key = "header-${group.date}") {
          Text(
            text = group.date.formatDayHeader(state.today),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 8.dp),
          )
        }
        items(group.events, key = { it.id }) { event ->
          EventRow(event = event, canEdit = viewModel.canEdit(event), onClick = { editing = event })
        }
      }
    }
  }

  editing?.let { event ->
    EditDialog(
      event = event,
      canSave = { title, quantity -> viewModel.canSaveEdit(event, title, quantity) },
      onDismiss = { editing = null },
      onSave = { title, quantity ->
        viewModel.edit(event, title, quantity)
        editing = null
      },
    )
  }
}

@Composable
private fun Filters(
  query: TimelineQuery,
  onText: (String) -> Unit,
  onPeriod: (TimelinePeriod) -> Unit,
  onType: (EventType) -> Unit,
  onSource: (EventSource) -> Unit,
  onStatus: (EventStatus) -> Unit,
  onClear: () -> Unit,
) {
  Column(
    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    OutlinedTextField(
      value = query.text,
      onValueChange = onText,
      modifier = Modifier.fillMaxWidth(),
      label = { Text("Buscar no título ou no texto") },
      leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
      singleLine = true,
    )
    ChipRow {
      TimelinePeriod.entries.forEach { period ->
        FilterChip(
          selected = query.period == period,
          onClick = { onPeriod(period) },
          label = { Text(period.label) },
        )
      }
    }
    ChipRow {
      EventType.entries.forEach { type ->
        FilterChip(
          selected = type in query.types,
          onClick = { onType(type) },
          label = { Text(type.label()) },
        )
      }
    }
    ChipRow {
      EventSource.entries.forEach { source ->
        FilterChip(
          selected = source in query.sources,
          onClick = { onSource(source) },
          label = { Text(source.label()) },
        )
      }
    }
    ChipRow {
      EventStatus.entries.forEach { status ->
        FilterChip(
          selected = status in query.statuses,
          onClick = { onStatus(status) },
          label = { Text(status.label()) },
        )
      }
      TextButton(onClick = onClear) { Text("Limpar") }
    }
  }
}

@Composable
private fun ChipRow(content: @Composable () -> Unit) {
  Row(
    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    content()
  }
}

@Composable
private fun EventRow(event: Event, canEdit: Boolean, onClick: () -> Unit) {
  Card(modifier = Modifier.fillMaxWidth().clickable(enabled = canEdit, onClick = onClick)) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(12.dp),
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Text(text = event.occurredAt.formatHour(), style = MaterialTheme.typography.titleSmall)
      Column(modifier = Modifier.fillMaxWidth()) {
        Text(
          text = event.title ?: event.rawText ?: event.type.label(),
          style = MaterialTheme.typography.bodyLarge,
        )
        Text(
          text = buildString {
            append(event.type.label())
            append(" | ")
            append(event.source.label())
            if (event.status != EventStatus.CONFIRMED) {
              append(" | ")
              append(event.status.label())
            }
            event.quantity?.let { quantity ->
              append(" | ")
              append(formatQuantity(quantity))
              event.unit?.let {
                append(" ")
                append(it)
              }
            }
          },
          style = MaterialTheme.typography.bodySmall,
        )
        if (!canEdit) {
          Text(text = "Somente leitura", style = MaterialTheme.typography.labelSmall)
        }
      }
    }
  }
}

@Composable
private fun EditDialog(
  event: Event,
  canSave: (String, String) -> Boolean,
  onDismiss: () -> Unit,
  onSave: (String, String) -> Unit,
) {
  var title by remember { mutableStateOf(event.title.orEmpty()) }
  var quantity by remember { mutableStateOf(event.quantity?.let { formatQuantity(it) }.orEmpty()) }
  val valid = canSave(title, quantity)

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Corrigir evento") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(
          value = title,
          onValueChange = { title = it },
          label = { Text("Título") },
          isError = event.type == EventType.MEAL && !valid,
          singleLine = true,
        )
        if (event.type != EventType.MEAL) {
          OutlinedTextField(
            value = quantity,
            onValueChange = { quantity = it },
            label = {
              Text(if (event.type == EventType.WEIGHT) "Peso em kg" else "Quantidade em ${event.unit ?: "unidades"}")
            },
            isError = event.type == EventType.WEIGHT && !valid,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            singleLine = true,
          )
        }
      }
    },
    confirmButton = {
      TextButton(enabled = valid, onClick = { onSave(title, quantity) }) { Text("Salvar") }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
  )
}
