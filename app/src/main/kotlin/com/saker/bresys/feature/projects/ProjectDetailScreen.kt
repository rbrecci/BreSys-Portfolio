package com.saker.bresys.feature.projects

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.saker.bresys.core.data.ProjectCommit
import com.saker.bresys.core.data.ProjectMetrics
import com.saker.bresys.core.data.ProjectPendingItem
import com.saker.bresys.core.data.ProjectPendingList
import com.saker.bresys.core.data.ProjectStatus
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.ui.SectionCard
import com.saker.bresys.core.ui.formatDayHour
import java.time.ZoneId

@Composable
fun ProjectDetailScreen(container: AppContainer, slug: String, onBack: () -> Unit) {
  val viewModel: ProjectDetailViewModel =
    viewModel(key = "project-detail-$slug", factory = ProjectDetailViewModel.factory(container, slug))
  val state by viewModel.uiState.collectAsStateWithLifecycle()

  when (val current = state) {
    ProjectDetailUiState.Loading -> ProjectDetailMessage("Carregando projeto", onBack)
    ProjectDetailUiState.NotFound -> ProjectNotFound(onBack)
    is ProjectDetailUiState.Content -> ProjectDetailContent(current, onBack)
  }
}

@Composable
private fun ProjectNotFound(onBack: () -> Unit) {
  ProjectDetailMessage("Projeto não encontrado", onBack)
}

@Composable
private fun ProjectDetailMessage(message: String, onBack: () -> Unit) {
  Column(modifier = Modifier.fillMaxSize().padding(24.dp)) {
    IconButton(onClick = onBack) {
      Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Voltar para projetos")
    }
    Spacer(Modifier.height(16.dp))
    Text(message, style = MaterialTheme.typography.titleMedium)
  }
}

@Composable
private fun ProjectDetailContent(state: ProjectDetailUiState.Content, onBack: () -> Unit) {
  val detail = state.detail
  val project = detail.project
  val metrics = detail.metric?.metrics ?: ProjectMetrics()
  val localZone = ZoneId.systemDefault()

  LazyColumn(
    modifier = Modifier.fillMaxSize(),
    contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 24.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    item {
      Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) {
          Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Voltar para projetos")
        }
        Column {
          Text(project.name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
          Text(project.repo ?: "Repositório não vinculado", style = MaterialTheme.typography.bodySmall)
        }
      }
    }

    if (project.kind == "content") {
      item { StatusCard(metrics.status) }
      if (metrics.counters.isNotEmpty() || metrics.next != null) {
        item { IndicatorsCard(metrics) }
      }
      metrics.status?.let { status ->
        if (status.progress.isNotEmpty()) {
          item { SectionCard(title = "Progresso") { BulletList(status.progress) } }
        }
        if (status.next.isNotEmpty()) {
          item { SectionCard(title = "Próximos passos") { BulletList(status.next) } }
        }
      }
      item { CommitsCard(metrics.recentCommits) }
      metrics.pending.forEachIndexed { index, pendingList ->
        item(key = "pending-${project.id}-$index") { PendingCard(pendingList) }
      }
    } else {
      item {
        SectionCard(title = "Repositório") {
          DetailValue("Linguagem", detail.repository?.language ?: "Não disponível")
          DetailValue("Último commit", detail.repository?.lastCommitAt?.formatDayHour() ?: "Não disponível")
          DetailValue("Último push", detail.repository?.pushedAt?.formatDayHour() ?: "Não disponível")
        }
      }
    }

    item {
      Text(
        state.fetchedAt.formatRepositoryReadAt(localZone),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}

@Composable
private fun StatusCard(status: ProjectStatus?) {
  if (status == null) {
    SectionCard(title = "Status não lido") {
      Text(
        "Confira o BreSysData/status.md no repositório do projeto",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
    return
  }
  SectionCard(title = "Status") {
    val (container, content) = status.state.toStatusChipStyle().colors()
    Surface(shape = RoundedCornerShape(50), color = container, contentColor = content) {
      Text(
        status.state.toStateLabel(),
        style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
      )
    }
    Text(status.phase, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
    Text(status.summary, style = MaterialTheme.typography.bodyMedium)
    Text(
      "Atualizado em ${formatStatusUpdated(status.updated)}",
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
  }
}

@Composable
private fun StatusChipStyle.colors(): Pair<Color, Color> =
  when (this) {
    StatusChipStyle.IN_PROGRESS -> MaterialTheme.colorScheme.primary to MaterialTheme.colorScheme.onPrimary
    StatusChipStyle.PAUSED -> MaterialTheme.colorScheme.tertiary to MaterialTheme.colorScheme.onTertiary
    StatusChipStyle.DONE -> MaterialTheme.colorScheme.secondary to MaterialTheme.colorScheme.onSecondary
    StatusChipStyle.NEUTRAL -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
  }

@Composable
private fun IndicatorsCard(metrics: ProjectMetrics) {
  val indicators =
    metrics.counters.map { it.label to it.count } +
      listOfNotNull(metrics.next?.let { it.label to it.value })
  SectionCard(title = "Indicadores") {
    indicators.chunked(2).forEach { row ->
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        row.forEach { (label, value) -> IndicatorBlock(label, value, Modifier.weight(1f)) }
        if (row.size == 1) Spacer(Modifier.weight(1f))
      }
    }
  }
}

@Composable
private fun IndicatorBlock(label: String, value: Int, modifier: Modifier = Modifier) {
  Surface(modifier = modifier, shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceVariant) {
    Column(modifier = Modifier.padding(12.dp)) {
      Text(value.toString(), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
      Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
  }
}

@Composable
private fun BulletList(items: List<String>) {
  Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    items.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
  }
}

@Composable
private fun CommitsCard(commits: List<ProjectCommit>) {
  SectionCard(title = "Últimos commits") {
    if (commits.isEmpty()) {
      Text("Sem commits lidos", style = MaterialTheme.typography.bodyMedium)
    } else {
      commits.take(3).forEach { CommitCard(it) }
    }
  }
}

@Composable
private fun CommitCard(commit: ProjectCommit) {
  Card(
    modifier = Modifier.fillMaxWidth(),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
  ) {
    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Text(commit.message, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(commit.sha.take(7), style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace)
        Text(formatCommitDate(commit.date), style = MaterialTheme.typography.labelMedium)
      }
      if (commit.body.isNotBlank()) {
        Text(
          commit.body,
          style = MaterialTheme.typography.bodySmall,
          maxLines = 3,
          overflow = TextOverflow.Ellipsis,
        )
      }
      Text(commit.changeSummary(), style = MaterialTheme.typography.labelMedium)
      commit.visibleFiles().forEach { file ->
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          Text(
            shortenPath(file.path),
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
          )
          Text("+${file.additions} -${file.deletions}", style = MaterialTheme.typography.bodySmall)
        }
      }
      val hidden = commit.hiddenFilesCount()
      if (hidden > 0) {
        Text(
          "e mais $hidden ${if (hidden == 1) "arquivo" else "arquivos"}",
          style = MaterialTheme.typography.bodySmall,
        )
      }
    }
  }
}

// Sem contagem de abertos de proposito: o numero sairia errado (regra de 2026-10-08, vide projects.ts).
// Unico numero na tela e o do botao dos recolhidos, que e a contagem exata dos marcados.
@Composable
private fun PendingCard(pendingList: ProjectPendingList) {
  SectionCard(title = pendingList.label) {
    if (pendingList.items.isEmpty()) {
      Text("Nenhum item lido neste arquivo", style = MaterialTheme.typography.bodyMedium)
      return@SectionCard
    }
    val (open, marked) = splitPendingItems(pendingList.items)
    open.forEach { PendingItemText(it) }
    if (marked.isNotEmpty()) {
      var showMarked by rememberSaveable { mutableStateOf(false) }
      TextButton(onClick = { showMarked = !showMarked }) {
        Text(
          if (showMarked) "Ocultar resolvidos e congelados (${marked.size})"
          else "Mostrar resolvidos e congelados (${marked.size})",
        )
      }
      if (showMarked) marked.forEach { PendingItemText(it) }
    }
  }
}

@Composable
private fun PendingItemText(item: ProjectPendingItem) {
  var expanded by rememberSaveable { mutableStateOf(false) }
  val color = when (item.state.toPendingItemStyle()) {
    PendingItemStyle.NORMAL -> MaterialTheme.colorScheme.onSurface
    PendingItemStyle.DIMMED -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
  }
  Text(
    "• ${plainPendingText(item.text)}",
    color = color,
    style = MaterialTheme.typography.bodyMedium,
    maxLines = if (expanded) Int.MAX_VALUE else 3,
    overflow = TextOverflow.Ellipsis,
    modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded },
  )
}

@Composable
private fun DetailValue(label: String, value: String) {
  Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
    Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(value, style = MaterialTheme.typography.bodyMedium)
  }
}
