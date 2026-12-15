package com.saker.bresys.feature.settings

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.export.ExportContract
import com.saker.bresys.core.export.ExportFormat
import com.saker.bresys.core.ui.SectionCard

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DataExportScreen(container: AppContainer, onBack: () -> Unit) {
  var operationPending by rememberSaveable { mutableStateOf(false) }
  var consumedRequest by rememberSaveable { mutableStateOf<Long?>(null) }
  var jsonRequest by rememberSaveable { mutableStateOf<Long?>(null) }
  var zipRequest by rememberSaveable { mutableStateOf<Long?>(null) }
  var destinationChosen by rememberSaveable { mutableStateOf(false) }
  val resolver = LocalContext.current.applicationContext.contentResolver
  val factory = remember(container, resolver) {
    DataExportViewModel.factory(container, exportDocumentDestination(resolver), operationPending)
  }
  val model: DataExportViewModel = viewModel(factory = factory)
  val state by model.state.collectAsStateWithLifecycle()
  val pending by model.pending.collectAsStateWithLifecycle()
  val request by model.destinationRequest.collectAsStateWithLifecycle()
  val jsonLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
    jsonRequest?.let {
      destinationChosen = uri != null
      model.destinationSelected(it, uri?.toString())
    }
    jsonRequest = null
  }
  val zipLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
    zipRequest?.let {
      destinationChosen = uri != null
      model.destinationSelected(it, uri?.toString())
    }
    zipRequest = null
  }

  LaunchedEffect(pending) { operationPending = pending }
  LaunchedEffect(request) {
    val next = request ?: return@LaunchedEffect
    if (consumedRequest == next.id || !model.consumeDestinationRequest(next.id)) return@LaunchedEffect
    consumedRequest = next.id
    try {
      when (next.format) {
        ExportFormat.JSON -> {
          jsonRequest = next.id
          jsonLauncher.launch(next.suggestedName)
        }
        ExportFormat.CSV_ZIP -> {
          zipRequest = next.id
          zipLauncher.launch(next.suggestedName)
        }
      }
    } catch (_: ActivityNotFoundException) {
      jsonRequest = null
      zipRequest = null
      model.selectorUnavailable(next.id)
    }
  }

  Scaffold(topBar = {
    TopAppBar(
      title = { Text("Exportar dados") },
      navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Voltar") } },
    )
  }) { padding ->
    Column(
      modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      SectionCard(title = "Dados deste aparelho") {
        Text(ExportContract.COVERAGE_DESCRIPTION)
        Text("O arquivo contém dados pessoais sem criptografia. Escolha um destino de confiança.")
        Text("Para exportar sem internet, escolha um armazenamento local. Um provedor de nuvem pode exigir conexão.")
      }
      when (val current = state) {
        DataExportState.Idle -> Unit
        is DataExportState.Preparing -> {
          Text("Preparando exportação. Mantenha o app aberto.")
          Text("${current.processed} registro(s) processado(s).")
          LinearProgressIndicator()
        }
        is DataExportState.AwaitingDestination -> Text("Escolha onde salvar a exportação no seletor de arquivos.")
        DataExportState.Saving -> {
          Text("Salvando exportação. Mantenha o app aberto.")
          LinearProgressIndicator()
        }
        is DataExportState.Success -> SectionCard(title = "Exportação salva") {
          Text(if (current.summary.format == ExportFormat.JSON) "Formato: JSON" else "Formato: CSVs (ZIP)")
          Text("Nome sugerido: ${current.summary.suggestedName}")
          current.summary.rowCounts.forEach { (dataset, count) -> Text("${datasetLabels.getValue(dataset)}: $count") }
          Text(current.summary.coverageDescription)
        }
        DataExportState.Cancelled -> Text(
          if (destinationChosen) "Exportação cancelada. Confira e apague qualquer arquivo incompleto no destino."
          else "Exportação cancelada. Nenhum arquivo foi salvo pelo app.",
        )
        is DataExportState.Failed -> Text(current.reason.message)
      }
      Button(onClick = {
        destinationChosen = false
        operationPending = true
        model.export(ExportFormat.JSON)
      }, enabled = !pending) {
        Text("Exportar JSON")
      }
      Button(onClick = {
        destinationChosen = false
        operationPending = true
        model.export(ExportFormat.CSV_ZIP)
      }, enabled = !pending) {
        Text("Exportar CSVs (ZIP)")
      }
      if (pending) OutlinedButton(onClick = model::cancel) { Text("Cancelar exportação") }
      SectionCard(title = "Como abrir os CSVs") { Text(ExportContract.CSV_IMPORT_INSTRUCTIONS) }
    }
  }
}

internal val datasetLabels = mapOf(
  "events" to "Eventos", "reminders" to "Lembretes", "reminder_logs" to "Histórico de lembretes",
  "items" to "Registros", "rules" to "Regras de categoria",
  "sync_queue" to "Fila de sincronização", "remote_cache" to "Caches locais", "accounts" to "Contas",
  "transactions" to "Transações", "categories" to "Categorias", "pluggy_items" to "Conexões bancárias",
  "github_days" to "Contribuições diárias", "github_repos" to "Repositórios",
  "github_commit_hours" to "Horários de commits", "projects" to "Projetos",
  "project_metrics" to "Métricas de projetos", "connector_runs" to "Execuções dos conectores",
  "transaction_category_overrides" to "Categorias escolhidas à mão",
)
