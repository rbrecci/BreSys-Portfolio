package com.saker.bresys.feature.projects

import com.saker.bresys.core.data.GithubRepository
import com.saker.bresys.core.data.PendingState
import com.saker.bresys.core.data.Project
import com.saker.bresys.core.data.ProjectCommit
import com.saker.bresys.core.data.ProjectCommitFile
import com.saker.bresys.core.data.ProjectDashboard
import com.saker.bresys.core.data.ProjectMetric
import com.saker.bresys.core.data.ProjectPendingItem
import com.saker.bresys.core.ui.formatDayHour
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

data class ProjectDetail(
  val project: Project,
  val metric: ProjectMetric?,
  val repository: GithubRepository?,
)

enum class PendingItemStyle {
  NORMAL,
  DIMMED,
}

fun selectProjectDetail(dashboard: ProjectDashboard, slug: String): ProjectDetail? {
  val project = dashboard.projects.firstOrNull { it.slug == slug } ?: return null
  val metric = dashboard.projectMetrics
    .filter { it.projectId == project.id }
    .maxByOrNull { it.day }
  val repository = project.repo?.let { repo ->
    dashboard.githubRepositories.firstOrNull { it.nameWithOwner.equals(repo, ignoreCase = true) }
  }
  return ProjectDetail(project, metric, repository)
}

fun plainPendingText(text: String): String {
  val withoutCode = text.replace("`", "")
  val withoutStrong = withoutCode.replace(Regex("""(\*\*|__)(.+?)\1"""), "$2")
  return withoutStrong
    .replace(Regex("""(?<!\*)\*(?!\s)(.+?)(?<!\s)\*(?!\*)"""), "$1")
    .replace(Regex("""(?<![\w])_(?!\s)(.+?)(?<!\s)_(?![\w])"""), "$1")
}

fun PendingState.toPendingItemStyle(): PendingItemStyle =
  when (this) {
    PendingState.OPEN -> PendingItemStyle.NORMAL
    PendingState.RESOLVED, PendingState.FROZEN -> PendingItemStyle.DIMMED
  }

enum class StatusChipStyle {
  IN_PROGRESS,
  PAUSED,
  DONE,
  NEUTRAL,
}

fun String.toStatusChipStyle(): StatusChipStyle =
  when (this) {
    "em andamento" -> StatusChipStyle.IN_PROGRESS
    "pausado" -> StatusChipStyle.PAUSED
    "concluído" -> StatusChipStyle.DONE
    else -> StatusChipStyle.NEUTRAL
  }

fun String.toStateLabel(): String = replaceFirstChar { it.uppercase(Locale.forLanguageTag("pt-BR")) }

// O `updated` vem de um arquivo escrito a mao, entao um valor fora de aaaa-mm-dd aparece como esta.
fun formatStatusUpdated(updated: String): String =
  try {
    LocalDate.parse(updated).format(statusDateFormatter)
  } catch (_: DateTimeParseException) {
    updated
  }

// O servidor grava date vazio quando o commit vem sem committer; parse que lancaria aqui
// quebraria a composicao e o cache repetiria o crash a cada abertura.
fun formatCommitDate(date: String): String =
  try {
    OffsetDateTime.parse(date).toInstant().formatDayHour()
  } catch (_: DateTimeParseException) {
    date
  }

private const val COMMIT_FILES_SHOWN = 5

private fun ProjectCommit.totalFiles(): Int = maxOf(filesTotal, files.size)

/**
 * O total de itens abertos pode estar incompleto. A tela mostra apenas a
 * contagem de itens resolvidos e congelados.
 */
data class PendingSplit(val open: List<ProjectPendingItem>, val marked: List<ProjectPendingItem>)

fun splitPendingItems(items: List<ProjectPendingItem>): PendingSplit {
  val (open, marked) = items.partition { it.state == PendingState.OPEN }
  return PendingSplit(open, marked)
}

fun ProjectCommit.changeSummary(): String {
  val total = totalFiles()
  return "$total ${if (total == 1) "arquivo" else "arquivos"}, +$additions -$deletions"
}

fun ProjectCommit.visibleFiles(): List<ProjectCommitFile> = files.take(COMMIT_FILES_SHOWN)

fun ProjectCommit.hiddenFilesCount(): Int = totalFiles() - visibleFiles().size

/** Guarda o fim do caminho, que e onde esta o nome do arquivo. */
fun shortenPath(path: String, maxLength: Int = 34): String =
  if (path.length <= maxLength) path else "…" + path.takeLast(maxLength - 1)

fun Instant.formatRepositoryReadAt(zone: ZoneId): String =
  atZone(zone).format(repositoryReadAtFormatter)

private val statusDateFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.forLanguageTag("pt-BR"))

private val repositoryReadAtFormatter =
  DateTimeFormatter.ofPattern("'Lido do repositório em' dd/MM 'às' HH:mm", Locale.forLanguageTag("pt-BR"))
