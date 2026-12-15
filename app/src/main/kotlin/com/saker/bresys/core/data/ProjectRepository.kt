package com.saker.bresys.core.data

import com.saker.bresys.core.remote.SelectResult
import java.io.IOException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject

const val PROJECT_CACHE_KEY = "projects-dashboard"

data class GithubDay(val day: LocalDate, val count: Int)

data class GithubRepository(
  val nameWithOwner: String,
  val isPrivate: Boolean,
  val language: String?,
  val pushedAt: Instant?,
  val lastCommitAt: Instant?,
)

data class GithubCommitHour(val day: LocalDate, val hourUtc: Int, val count: Int)

data class Project(
  val id: String,
  val name: String,
  val slug: String,
  val kind: String,
  val repo: String?,
  val pinned: Boolean,
)

data class ProjectMetric(val projectId: String, val day: LocalDate, val metrics: ProjectMetrics)

@Serializable
data class ProjectMetrics(
  val counters: List<ProjectCounter> = emptyList(),
  val pending: List<ProjectPendingList> = emptyList(),
  val next: ProjectNext? = null,
  val status: ProjectStatus? = null,
  val recentCommits: List<ProjectCommit> = emptyList(),
)

@Serializable
data class ProjectStatus(
  val state: String,
  val updated: String,
  val phase: String,
  val summary: String,
  val progress: List<String> = emptyList(),
  val next: List<String> = emptyList(),
)

@Serializable
data class ProjectCommit(
  val sha: String,
  val message: String,
  val body: String = "",
  val date: String,
  val files: List<ProjectCommitFile> = emptyList(),
  val filesTotal: Int = 0,
  val additions: Int = 0,
  val deletions: Int = 0,
)

@Serializable
data class ProjectCommitFile(val path: String, val additions: Int, val deletions: Int)

@Serializable
data class ProjectCounter(val label: String, val count: Int)

@Serializable
data class ProjectPendingList(val label: String, val items: List<ProjectPendingItem> = emptyList())

@Serializable
data class ProjectPendingItem(val text: String, val state: PendingState = PendingState.OPEN)

@Serializable
enum class PendingState {
  @SerialName("open") OPEN,
  @SerialName("resolved") RESOLVED,
  @SerialName("frozen") FROZEN,
}

@Serializable
data class ProjectNext(val label: String, val value: Int)

data class ConnectorRun(
  val id: String,
  val connector: String,
  val startedAt: Instant,
  val finishedAt: Instant?,
  val status: String,
  val error: String?,
  val stats: JsonObject,
)

data class ProjectDashboard(
  val githubDays: List<GithubDay>,
  val githubRepositories: List<GithubRepository>,
  val githubCommitHours: List<GithubCommitHour>,
  val projects: List<Project>,
  val projectMetrics: List<ProjectMetric>,
  val lastConnectorRun: ConnectorRun?,
)

sealed interface ProjectRepositoryState {
  data object Empty : ProjectRepositoryState

  data class Cached(val dashboard: ProjectDashboard, val fetchedAt: Instant) : ProjectRepositoryState
}

sealed interface ProjectRefreshResult {
  /** Leitura remota concluida agora; o cache foi regravado com este horario. */
  data class Refreshed(val fetchedAt: Instant) : ProjectRefreshResult

  /** Nao tentou a rede porque o cache tem menos de uma hora e o pedido nao foi forcado. */
  data class CacheStillValid(val fetchedAt: Instant) : ProjectRefreshResult

  /** A consulta falhou. cachedAt e o horario do cache que continua valendo, ou null se nao ha cache legivel. */
  data class Failed(val cause: Exception, val cachedAt: Instant?) : ProjectRefreshResult
}

class RoomProjectRepository(
  private val cache: RemoteCacheDao,
  private val remoteSelect: suspend (String, String) -> SelectResult,
  private val clock: Clock,
) : ProjectRepository {

  private val refreshMutex = Mutex()

  override fun observe(): Flow<ProjectRepositoryState> =
    cache.observe(PROJECT_CACHE_KEY)
      .map { entry -> entry?.toState() ?: ProjectRepositoryState.Empty }
      .catch { emit(ProjectRepositoryState.Empty) }

  override suspend fun refresh(force: Boolean): ProjectRefreshResult {
    return refreshMutex.withLock {
      val previous = cache.get(PROJECT_CACHE_KEY)
      val now = clock.instant()
      val fresh = previous != null && previous.fetchedAt.isAfter(now.minus(REFRESH_INTERVAL)) &&
        previous.toState() is ProjectRepositoryState.Cached
      if (!force && previous != null && fresh) return@withLock ProjectRefreshResult.CacheStillValid(previous.fetchedAt)

      try {
        val dashboard = fetchDashboard(now)
        cache.upsert(RemoteCacheEntity(PROJECT_CACHE_KEY, dashboard.toCacheJson(), now))
        ProjectRefreshResult.Refreshed(now)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (failure: Exception) {
        val cachedAt = previous?.takeIf { it.toState() is ProjectRepositoryState.Cached }?.fetchedAt
        ProjectRefreshResult.Failed(failure, cachedAt)
      }
    }
  }

  private suspend fun fetchDashboard(now: Instant): ProjectDashboard {
    val today = now.atZone(ZoneOffset.UTC).toLocalDate()
    val githubDays = selectRows<GithubDayRow>(
      "github_days",
      "select=day,count&day=gte.${today.minusDays(GITHUB_DAYS)}&order=day.asc",
    ).map { GithubDay(LocalDate.parse(it.day), it.count) }
    val githubRepositories = selectRows<GithubRepositoryRow>(
      "github_repos",
      "select=name_with_owner,is_private,language,pushed_at,last_commit_at&order=name_with_owner.asc",
    ).map {
      GithubRepository(
        it.nameWithOwner,
        it.isPrivate,
        it.language,
        it.pushedAt?.let(::parseInstant),
        it.lastCommitAt?.let(::parseInstant),
      )
    }
    val githubCommitHours = selectRows<GithubCommitHourRow>(
      "github_commit_hours",
      "select=day,hour_utc,count&day=gte.${today.minusDays(COMMIT_HOUR_DAYS)}&order=day.asc,hour_utc.asc",
    ).map { GithubCommitHour(LocalDate.parse(it.day), it.hourUtc, it.count) }
    val projects = selectRows<ProjectRow>(
      "projects",
      "select=id,name,slug,kind,repo,pinned&pinned=eq.true&order=name.asc",
    ).map { Project(it.id, it.name, it.slug, it.kind, it.repo, it.pinned) }
    val latestMetrics = selectRows<ProjectMetricRow>(
      "project_metrics",
      "select=project_id,day,metrics&order=day.desc",
    ).groupBy { it.projectId }
      .values
      .map { rows -> rows.maxBy { it.day } }
      .map { ProjectMetric(it.projectId, LocalDate.parse(it.day), it.metrics) }
    val lastRun = selectRows<ConnectorRunRow>(
      "connector_runs",
      "select=id,connector,started_at,finished_at,status,error,stats&connector=eq.github&order=started_at.desc&limit=1",
    ).firstOrNull()?.let {
      ConnectorRun(
        it.id,
        it.connector,
        parseInstant(it.startedAt),
        it.finishedAt?.let(::parseInstant),
        it.status,
        it.error,
        it.stats,
      )
    }

    return ProjectDashboard(githubDays, githubRepositories, githubCommitHours, projects, latestMetrics, lastRun)
  }

  private suspend inline fun <reified T> selectRows(table: String, query: String): List<T> =
    when (val result = remoteSelect(table, query)) {
      is SelectResult.Success -> dataJson.decodeFromString(result.body)
      SelectResult.Unauthorized -> throw IOException("Sessao recusada pelo servidor")
      is SelectResult.Rejected -> throw IOException("HTTP ${result.status}: ${result.body.orEmpty()}")
      is SelectResult.Unavailable -> throw result.cause
    }

  private fun RemoteCacheEntity.toState(): ProjectRepositoryState =
    try {
      ProjectRepositoryState.Cached(dataJson.decodeFromString<ProjectDashboardCache>(json).toDashboard(), fetchedAt)
    } catch (_: Exception) {
      ProjectRepositoryState.Empty
    }

  private fun ProjectDashboard.toCacheJson(): String =
    dataJson.encodeToString(
      ProjectDashboardCache(
        githubDays.map { GithubDayRow(it.day.toString(), it.count) },
        githubRepositories.map {
          GithubRepositoryRow(
            it.nameWithOwner,
            it.isPrivate,
            it.language,
            it.pushedAt?.toString(),
            it.lastCommitAt?.toString(),
          )
        },
        githubCommitHours.map { GithubCommitHourRow(it.day.toString(), it.hourUtc, it.count) },
        projects.map { ProjectRow(it.id, it.name, it.slug, it.kind, it.repo, it.pinned) },
        projectMetrics.map {
          ProjectMetricRow(it.projectId, it.day.toString(), it.metrics)
        },
        lastConnectorRun?.let {
          ConnectorRunRow(
            it.id,
            it.connector,
            it.startedAt.toString(),
            it.finishedAt?.toString(),
            it.status,
            it.error,
            it.stats,
          )
        },
      ),
    )

  private fun ProjectDashboardCache.toDashboard(): ProjectDashboard =
    ProjectDashboard(
      githubDays.map { GithubDay(LocalDate.parse(it.day), it.count) },
      githubRepositories.map {
        GithubRepository(
          it.nameWithOwner,
          it.isPrivate,
          it.language,
          it.pushedAt?.let(::parseInstant),
          it.lastCommitAt?.let(::parseInstant),
        )
      },
      githubCommitHours.map { GithubCommitHour(LocalDate.parse(it.day), it.hourUtc, it.count) },
      projects.map { Project(it.id, it.name, it.slug, it.kind, it.repo, it.pinned) },
      projectMetrics.map {
        ProjectMetric(it.projectId, LocalDate.parse(it.day), it.metrics)
      },
      lastConnectorRun?.let {
        ConnectorRun(
          it.id,
          it.connector,
          parseInstant(it.startedAt),
          it.finishedAt?.let(::parseInstant),
          it.status,
          it.error,
          it.stats,
        )
      },
    )

  // O PostgREST devolve timestamptz com deslocamento (+00:00), que Instant.parse só aceita
  // a partir do JDK 12; OffsetDateTime.parse aceita nos dois e o Android 13 não foi provado.
  private fun parseInstant(text: String): Instant = OffsetDateTime.parse(text).toInstant()

  private companion object {
    val REFRESH_INTERVAL: Duration = Duration.ofHours(1)
    const val GITHUB_DAYS = 365L
    const val COMMIT_HOUR_DAYS = 90L
  }
}

@Serializable
private data class GithubDayRow(val day: String, val count: Int)

@Serializable
private data class GithubRepositoryRow(
  @SerialName("name_with_owner") val nameWithOwner: String,
  @SerialName("is_private") val isPrivate: Boolean,
  val language: String?,
  @SerialName("pushed_at") val pushedAt: String?,
  @SerialName("last_commit_at") val lastCommitAt: String?,
)

@Serializable
private data class GithubCommitHourRow(
  val day: String,
  @SerialName("hour_utc") val hourUtc: Int,
  val count: Int,
)

@Serializable
private data class ProjectRow(
  val id: String,
  val name: String,
  val slug: String,
  val kind: String,
  val repo: String?,
  val pinned: Boolean,
)

@Serializable
private data class ProjectMetricRow(
  @SerialName("project_id") val projectId: String,
  val day: String,
  val metrics: ProjectMetrics,
)

@Serializable
private data class ConnectorRunRow(
  val id: String,
  val connector: String,
  @SerialName("started_at") val startedAt: String,
  @SerialName("finished_at") val finishedAt: String?,
  val status: String,
  val error: String?,
  val stats: JsonObject = JsonObject(emptyMap()),
)

@Serializable
private data class ProjectDashboardCache(
  val githubDays: List<GithubDayRow>,
  val githubRepositories: List<GithubRepositoryRow>,
  val githubCommitHours: List<GithubCommitHourRow>,
  val projects: List<ProjectRow>,
  val projectMetrics: List<ProjectMetricRow>,
  val lastConnectorRun: ConnectorRunRow?,
)
