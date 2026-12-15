package com.saker.bresys.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.saker.bresys.core.data.ProjectRefreshResult
import com.saker.bresys.core.data.ProjectRepository
import com.saker.bresys.core.data.ProjectRepositoryState
import com.saker.bresys.core.data.ConnectorRun
import com.saker.bresys.core.data.FinanceRefreshResult
import com.saker.bresys.core.data.FinanceRepository
import com.saker.bresys.core.data.FinanceRepositoryState
import com.saker.bresys.core.data.RestoreIssueEntity
import com.saker.bresys.core.data.RestorePhase
import com.saker.bresys.core.data.RestoreStateEntity
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.items.AgendaPlanner
import java.time.Clock
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface GithubRunState {
  data object Unavailable : GithubRunState

  data object NoRun : GithubRunState

  data class Running(val startedAt: Instant) : GithubRunState

  data class Succeeded(val startedAt: Instant, val finishedAt: Instant?) : GithubRunState

  data class Failed(val startedAt: Instant, val finishedAt: Instant?, val message: String?) : GithubRunState

  data class UnknownStatus(val raw: String, val startedAt: Instant) : GithubRunState
}

sealed interface GithubReadState {
  data object Pending : GithubReadState

  data object Current : GithubReadState

  data object CacheKept : GithubReadState

  data class Failed(val cause: String?) : GithubReadState
}

data class GithubDiagnostic(
  val run: GithubRunState,
  val cachedAt: Instant?,
  val read: GithubReadState,
)

sealed interface PluggyReadState {
  data object Pending : PluggyReadState
  data object Current : PluggyReadState
  data object CacheKept : PluggyReadState
  data class Failed(val cause: String?) : PluggyReadState
}

data class PluggyItemDiagnostic(
  val institution: String?,
  val status: String?,
  val error: String?,
  val lastSyncedAt: Instant?,
) {
  val needsAttention: Boolean get() = !status.equals("UPDATED", ignoreCase = true)
}

data class PluggyDiagnostic(
  val run: ConnectorRun?,
  val items: List<PluggyItemDiagnostic>,
  val cachedAt: Instant?,
  val read: PluggyReadState,
)

data class RestoreDiagnostic(
  val phase: String? = null,
  val message: String = "",
  val lastSuccessAt: Instant? = null,
  val lastAttemptAt: Instant? = null,
  val pendingCount: Int = 0,
  val issues: List<RestoreIssueEntity> = emptyList(),
  val error: String? = null,
)

data class AgendaDiagnostic(val lastSweepAt: Instant?, val stale: Boolean)

class DiagnosticsViewModel(
  private val repository: ProjectRepository,
  private val financeRepository: FinanceRepository,
  private val restoreState: Flow<RestoreStateEntity?> = flowOf(null),
  private val restoreIssues: Flow<List<RestoreIssueEntity>> = flowOf(emptyList()),
  private val restoreConfigured: Boolean = false,
  private val requestRestore: suspend () -> Unit = {},
  lastAgendaSweep: Flow<Instant?> = flowOf(null),
  private val clock: Clock = Clock.systemUTC(),
) : ViewModel() {

  // A defasagem e calculada quando o fluxo e assinado, e a tela assina de novo a cada abertura.
  val agenda: StateFlow<AgendaDiagnostic> =
    lastAgendaSweep.map { AgendaDiagnostic(it, AgendaPlanner.sweepIsStale(it, clock.instant())) }
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AgendaDiagnostic(null, stale = false))

  val restore: StateFlow<RestoreDiagnostic> =
    combine(restoreState, restoreIssues) { state, issues ->
      val message = when {
        state?.phase == RestorePhase.SCHEDULING -> "Dados recuperados; falta reagendar lembretes"
        !restoreConfigured -> "Restauração não configurada"
        state?.phase == RestorePhase.FAILED -> "Restauração interrompida"
        state?.lastError?.startsWith("Rede indisponível durante a restauração") == true -> "Aguardando rede"
        state?.lastError == "Sessão indisponível para restaurar" -> "Aguardando autenticação"
        else -> when (state?.phase) {
          null, RestorePhase.PENDING -> "Aguardando execução"
          RestorePhase.SKIPPED -> "Restauração automática não necessária"
          RestorePhase.REMINDERS -> "Lendo lembretes"
          RestorePhase.EVENTS -> "Lendo eventos"
          RestorePhase.REMINDER_LOGS -> "Lendo histórico de lembretes"
          RestorePhase.ITEMS -> "Lendo registros"
          RestorePhase.RULES -> "Lendo regras de categoria"
          RestorePhase.COMPLETE -> "Concluída"
          RestorePhase.PARTIAL -> "Restauração parcial"
          else -> "Estado de restauração desconhecido"
        }
      }
      RestoreDiagnostic(
        phase = state?.phase, message = message,
        lastSuccessAt = state?.lastSuccessAt, lastAttemptAt = state?.lastAttemptAt,
        pendingCount = issues.size, issues = issues, error = state?.lastError,
      )
    }.stateIn(
      viewModelScope,
      SharingStarted.WhileSubscribed(5_000),
      RestoreDiagnostic(message = if (restoreConfigured) "Aguardando execução" else "Restauração não configurada"),
    )

  fun restoreNow() {
    viewModelScope.launch { requestRestore() }
  }

  private val readState = MutableStateFlow<GithubReadState>(GithubReadState.Pending)
  private val pluggyReadState = MutableStateFlow<PluggyReadState>(PluggyReadState.Pending)

  val pluggy: StateFlow<PluggyDiagnostic> =
    combine(financeRepository.observe(), pluggyReadState) { state, read ->
      when (state) {
        FinanceRepositoryState.Empty -> PluggyDiagnostic(null, emptyList(), null, read)
        is FinanceRepositoryState.Cached -> PluggyDiagnostic(
          run = state.dashboard.lastConnectorRun,
          items = state.dashboard.items.map { item ->
            PluggyItemDiagnostic(item.institution, item.status, item.error, item.lastSyncedAt)
          },
          cachedAt = state.fetchedAt,
          read = read,
        )
      }
    }.stateIn(
      viewModelScope,
      SharingStarted.WhileSubscribed(5_000),
      PluggyDiagnostic(null, emptyList(), null, PluggyReadState.Pending),
    )

  val github: StateFlow<GithubDiagnostic> =
    combine(repository.observe(), readState) { state, read ->
      when (state) {
        ProjectRepositoryState.Empty -> GithubDiagnostic(GithubRunState.Unavailable, null, read)
        is ProjectRepositoryState.Cached -> {
          val run = state.dashboard.lastConnectorRun
          val runState = when {
            run == null -> GithubRunState.NoRun
            run.status.equals("running", ignoreCase = true) -> GithubRunState.Running(run.startedAt)
            run.status.equals("ok", ignoreCase = true) ->
              GithubRunState.Succeeded(run.startedAt, run.finishedAt)
            run.status.equals("error", ignoreCase = true) ->
              GithubRunState.Failed(run.startedAt, run.finishedAt, run.error)
            else -> GithubRunState.UnknownStatus(run.status, run.startedAt)
          }
          GithubDiagnostic(runState, state.fetchedAt, read)
        }
      }
    }.stateIn(
      viewModelScope,
      SharingStarted.WhileSubscribed(5_000),
      GithubDiagnostic(GithubRunState.Unavailable, null, GithubReadState.Pending),
    )

  /**
   * Le o servidor de novo. A tela chama ao entrar, e nao o `init`, porque o ViewModel
   * vive com a Activity e o `init` so rodava na primeira abertura do Diagnostico.
   */
  fun reread() {
    pluggyReadState.value = PluggyReadState.Pending
    readState.value = GithubReadState.Pending
    viewModelScope.launch {
      pluggyReadState.value = try {
        when (val result = financeRepository.refresh(force = true)) {
          is FinanceRefreshResult.Refreshed -> PluggyReadState.Current
          is FinanceRefreshResult.CacheStillValid -> PluggyReadState.CacheKept
          is FinanceRefreshResult.Failed -> PluggyReadState.Failed(result.cause.message)
        }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: Exception) {
        PluggyReadState.Failed(error.message)
      }
    }
    viewModelScope.launch {
      readState.value = try {
        when (val result = repository.refresh(force = true)) {
          is ProjectRefreshResult.Refreshed -> GithubReadState.Current
          is ProjectRefreshResult.CacheStillValid -> GithubReadState.CacheKept
          is ProjectRefreshResult.Failed -> GithubReadState.Failed(result.cause.message)
        }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: Exception) {
        GithubReadState.Failed(error.message)
      }
    }
  }

  companion object {
    fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
      initializer {
        DiagnosticsViewModel(
          repository = container.projects, financeRepository = container.finance,
          restoreState = container.restoreState, restoreIssues = container.restoreIssues,
          restoreConfigured = container.restoreConfigured, requestRestore = container::requestRestore,
          lastAgendaSweep = container.appPrefs.observeLastAgendaSweep(), clock = container.clock,
        )
      }
    }
  }
}
