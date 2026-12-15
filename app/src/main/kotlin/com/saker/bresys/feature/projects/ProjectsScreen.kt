package com.saker.bresys.feature.projects

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.saker.bresys.RootMenuContentPadding
import com.saker.bresys.core.data.Project
import com.saker.bresys.core.data.ProjectDashboard
import com.saker.bresys.core.data.ProjectMetric
import com.saker.bresys.core.data.ProjectMetrics
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.ui.SectionCard
import com.saker.bresys.core.ui.formatDayHour
import java.time.Instant
import java.time.ZoneId

@Composable
fun ProjectsScreen(
  container: AppContainer,
  onOpenProject: (String) -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val viewModel: ProjectsViewModel = viewModel(factory = ProjectsViewModel.factory(container))
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val refreshing by viewModel.refreshing.collectAsStateWithLifecycle()

  LaunchedEffect(Unit) { viewModel.refresh() }

  when (val current = state) {
    ProjectsUiState.Loading -> LoadingProjects(modifier)
    ProjectsUiState.Empty -> EmptyProjects(
      onRefresh = { viewModel.refresh(force = true) },
      refreshing = refreshing,
      modifier = modifier,
    )
    is ProjectsUiState.Content -> {
      if (current.dashboard.isEmpty()) {
        EmptyProjects(
          updatedAt = current.fetchedAt,
          onRefresh = { viewModel.refresh(force = true) },
          refreshing = refreshing,
          modifier = modifier,
        )
      } else {
        ProjectsContent(
          dashboard = current.dashboard,
          fetchedAt = current.fetchedAt,
          now = container.clock.instant(),
          onOpenProject = onOpenProject,
          onRefresh = { viewModel.refresh(force = true) },
          refreshing = refreshing,
          modifier = modifier,
        )
      }
    }
  }
}

@Composable
private fun LoadingProjects(modifier: Modifier = Modifier) {
  Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
      CircularProgressIndicator()
      Text("Carregando projetos", style = MaterialTheme.typography.bodyMedium)
    }
  }
}

@Composable
private fun EmptyProjects(
  onRefresh: () -> Unit,
  refreshing: Boolean,
  modifier: Modifier = Modifier,
  updatedAt: Instant? = null,
) {
  Column(
    modifier = modifier.fillMaxSize().padding(24.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.Center,
  ) {
    Text("Nenhum dado de projeto disponível", style = MaterialTheme.typography.titleMedium)
    Spacer(Modifier.height(8.dp))
    Text(
      "Atualize para buscar os projetos e a atividade do GitHub.",
      style = MaterialTheme.typography.bodyMedium,
    )
    updatedAt?.let {
      Spacer(Modifier.height(8.dp))
      Text("Atualizado em ${it.formatDayHour()}", style = MaterialTheme.typography.bodySmall)
    }
    if (refreshing) {
      Spacer(Modifier.height(12.dp))
      CircularProgressIndicator()
    }
    IconButton(onClick = onRefresh) {
      if (refreshing) {
        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
      } else {
        Icon(Icons.Filled.Refresh, contentDescription = "Atualizar projetos")
      }
    }
  }
}

@Composable
private fun ProjectsContent(
  dashboard: ProjectDashboard,
  fetchedAt: Instant,
  now: Instant,
  onOpenProject: (String) -> Unit,
  onRefresh: () -> Unit,
  refreshing: Boolean,
  modifier: Modifier = Modifier,
) {
  val pinnedProjects = remember(dashboard.projects) { dashboard.projects.filter(Project::pinned) }
  val metricsByProject = remember(dashboard.projectMetrics) { dashboard.projectMetrics.associateBy(ProjectMetric::projectId) }
  val heatmap = remember(dashboard.githubDays) { buildHeatmapGrid(dashboard.githubDays) }
  val hourCounts = remember(dashboard.githubCommitHours) {
    localCommitHourCounts(dashboard.githubCommitHours, ZoneId.systemDefault())
  }
  val stopped = remember(dashboard.githubRepositories, now) {
    stoppedRepositories(dashboard.githubRepositories, now)
  }

  // Fica aqui e nao dentro do item porque o item some da composicao ao rolar para longe.
  var stoppedPage by rememberSaveable { mutableIntStateOf(0) }

  LazyColumn(
    modifier = modifier.fillMaxSize(),
    contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = RootMenuContentPadding),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    item {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Text(
          "Atualizado em ${fetchedAt.formatDayHour()}",
          style = MaterialTheme.typography.bodySmall,
          modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onRefresh) {
          if (refreshing) {
            CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
          } else {
            Icon(Icons.Filled.Refresh, contentDescription = "Atualizar projetos")
          }
        }
      }
    }

    if (pinnedProjects.isNotEmpty()) {
      item {
        SectionCard(title = "Projetos fixados") {
          pinnedProjects.forEach { project ->
            ProjectSummaryCard(project, metricsByProject[project.id]?.metrics ?: ProjectMetrics()) {
              onOpenProject(project.slug)
            }
          }
        }
      }
    }

    if (heatmap.isNotEmpty()) {
      item {
        SectionCard(title = "Atividade no GitHub") {
          Text("Commits por dia no último período sincronizado", style = MaterialTheme.typography.bodySmall)
          HeatmapChart(weeks = heatmap)
        }
      }
    }

    if (dashboard.githubCommitHours.isNotEmpty()) {
      item {
        SectionCard(title = "Horários de commit") {
          Text("Horário local", style = MaterialTheme.typography.bodySmall)
          CommitHoursChart(counts = hourCounts)
        }
      }
    }

    val stoppedRepositories = stopped
    if (stoppedRepositories.isNotEmpty()) {
      item {
        SectionCard(title = "Repositórios sem atividade recente") {
          val page = paginate(stoppedRepositories, stoppedPage)
          page.items.forEach { item ->
            Text(
              "${item.repository.nameWithOwner}: ${item.label}",
              style = MaterialTheme.typography.bodyMedium,
            )
          }
          if (page.pageCount > 1) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              TextButton(onClick = { stoppedPage = page.index - 1 }, enabled = page.index > 0) {
                Text("Anterior")
              }
              Text("Página ${page.index + 1} de ${page.pageCount}", style = MaterialTheme.typography.bodySmall)
              TextButton(onClick = { stoppedPage = page.index + 1 }, enabled = page.index < page.pageCount - 1) {
                Text("Próxima")
              }
            }
          }
        }
      }
    }

  }
}

@Composable
fun ProjectSummaryCard(project: Project, metrics: ProjectMetrics, onClick: () -> Unit = {}) {
  Card(modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Text(project.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
      metrics.counters.forEach { counter ->
        Text("${counter.label}: ${counter.count}", style = MaterialTheme.typography.bodyMedium)
      }
      metrics.next?.let { Text("${it.label}: ${it.value}", style = MaterialTheme.typography.bodyMedium) }
    }
  }
}

@Composable
private fun HeatmapChart(weeks: List<List<HeatmapDay?>>) {
  val scroll = rememberScrollState()
  val colors = listOf(
    MaterialTheme.colorScheme.surfaceVariant,
    MaterialTheme.colorScheme.primary.copy(alpha = 0.28f),
    MaterialTheme.colorScheme.primary.copy(alpha = 0.48f),
    MaterialTheme.colorScheme.primary.copy(alpha = 0.72f),
    MaterialTheme.colorScheme.primary,
  )
  val description = remember(weeks) {
    val dayCount = weeks.flatten().count { it != null }
    val commitCount = weeks.flatten().sumOf { it?.count ?: 0 }
    "Mapa de atividade com $dayCount dias e $commitCount commits"
  }
  LaunchedEffect(scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
  Row(
    modifier = Modifier.fillMaxWidth().horizontalScroll(scroll),
    horizontalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    val columnsWidth = (weeks.size * 12).coerceAtLeast(12)
    Canvas(
      modifier = Modifier.width(columnsWidth.dp).height(92.dp)
        .semantics { contentDescription = description },
    ) {
      val cell = 8.dp.toPx()
      val gap = 4.dp.toPx()
      weeks.forEachIndexed { weekIndex, week ->
        week.forEachIndexed { dayIndex, day ->
          if (day != null) {
            drawRoundRect(
              color = colors[day.level.coerceIn(0, colors.lastIndex)],
              topLeft = androidx.compose.ui.geometry.Offset(weekIndex * (cell + gap), dayIndex * (cell + gap)),
              size = androidx.compose.ui.geometry.Size(cell, cell),
              cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()),
            )
          }
        }
      }
    }
  }
}

@Composable
private fun CommitHoursChart(counts: List<Int>) {
  val maximum = counts.maxOrNull()?.coerceAtLeast(1) ?: 1
  val description = "Gráfico de commits por hora local, máximo de $maximum commits em uma hora"
  val barColor = MaterialTheme.colorScheme.primary
  Column {
    Canvas(
      modifier = Modifier.fillMaxWidth().height(128.dp)
        .semantics { contentDescription = description },
    ) {
      val gap = 3.dp.toPx()
      val barWidth = (size.width - gap * (counts.size - 1)) / counts.size
      counts.forEachIndexed { index, count ->
        val barHeight = size.height * count / maximum.toFloat()
        if (count > 0) {
          drawRoundRect(
            color = barColor,
            topLeft = androidx.compose.ui.geometry.Offset(index * (barWidth + gap), size.height - barHeight),
            size = androidx.compose.ui.geometry.Size(barWidth, barHeight.coerceAtLeast(2.dp.toPx())),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()),
          )
        }
      }
    }
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
      Text("00h", style = MaterialTheme.typography.labelSmall)
      Text("06h", style = MaterialTheme.typography.labelSmall)
      Text("12h", style = MaterialTheme.typography.labelSmall)
      Text("18h", style = MaterialTheme.typography.labelSmall)
      Text("23h", style = MaterialTheme.typography.labelSmall)
    }
  }
}

private fun ProjectDashboard.isEmpty(): Boolean =
  githubDays.isEmpty() && githubRepositories.isEmpty() && githubCommitHours.isEmpty() &&
    projects.isEmpty() && projectMetrics.isEmpty()
