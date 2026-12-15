package com.saker.bresys.feature.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.items.ItemKinds
import com.saker.bresys.core.search.searchTerms
import com.saker.bresys.core.ui.label
import java.time.format.DateTimeFormatter
import java.util.Locale

private val EventDateLabel = DateTimeFormatter.ofPattern("dd/MM/yyyy 'às' HH:mm", Locale.forLanguageTag("pt-BR"))

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
  container: AppContainer,
  onBack: () -> Unit,
  onEdit: (String, String) -> Unit,
  modifier: Modifier = Modifier,
) {
  val viewModel: SearchViewModel = viewModel(factory = SearchViewModel.factory(container))
  val query by viewModel.query.collectAsStateWithLifecycle()
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val focusRequester = remember { FocusRequester() }
  val kindLabels = remember { ItemKinds.associate { it.kind to it.label } }

  LaunchedEffect(Unit) { focusRequester.requestFocus() }

  Column(modifier = modifier.fillMaxSize().imePadding()) {
    TopAppBar(
      title = { Text("Buscar") },
      navigationIcon = {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Voltar") }
      },
    )
    OutlinedTextField(
      value = query,
      onValueChange = viewModel::setQuery,
      modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).focusRequester(focusRequester),
      label = { Text("Buscar eventos e registros") },
      singleLine = true,
    )

    when {
      searchTerms(query).isEmpty() -> Text("Digite ao menos 2 letras.", modifier = Modifier.padding(16.dp))
      state.query != query.trim() -> Unit
      else -> LazyColumn(
        modifier = Modifier.weight(1f),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        if (state.items.isEmpty() && state.events.isEmpty()) {
          item { Text("Nada encontrado.") }
        }
        item {
          Text("Registros (${state.items.size})", style = MaterialTheme.typography.titleMedium)
        }
        items(state.items, key = { "item-${it.id}" }) { record ->
          Card(modifier = Modifier.fillMaxWidth().clickable { onEdit(record.kind, record.id) }) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
              Text(record.title, style = MaterialTheme.typography.bodyLarge)
              Text(kindLabels.getValue(record.kind), style = MaterialTheme.typography.bodySmall)
            }
          }
        }
        item {
          Text("Eventos (${state.events.size})", style = MaterialTheme.typography.titleMedium)
        }
        if (state.events.size == 30) {
          item { Text("Mostrando os 30 mais recentes.", style = MaterialTheme.typography.bodySmall) }
        }
        items(state.events, key = { "event-${it.id}" }) { event ->
          Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
              Text(event.title ?: event.rawText ?: event.type.label(), style = MaterialTheme.typography.bodyLarge)
              Text(
                "${event.occurredAt.atZone(APP_ZONE).format(EventDateLabel)} | ${event.type.label()}",
                style = MaterialTheme.typography.bodySmall,
              )
            }
          }
        }
      }
    }
  }
}
