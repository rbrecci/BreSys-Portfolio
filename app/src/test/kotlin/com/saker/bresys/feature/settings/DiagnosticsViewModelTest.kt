package com.saker.bresys.feature.settings

import com.saker.bresys.core.data.ConnectorRun
import com.saker.bresys.core.data.FinanceDashboard
import com.saker.bresys.core.data.FinanceItem
import com.saker.bresys.core.data.FinanceRefreshResult
import com.saker.bresys.core.data.FinanceRepository
import com.saker.bresys.core.data.FinanceRepositoryState
import com.saker.bresys.core.data.ProjectDashboard
import com.saker.bresys.core.data.ProjectRefreshResult
import com.saker.bresys.core.data.ProjectRepositoryState
import com.saker.bresys.core.data.RestoreIssueEntity
import com.saker.bresys.core.data.RestorePhase
import com.saker.bresys.core.data.RestoreStateEntity
import com.saker.bresys.core.data.FlowRestoreDao
import com.saker.bresys.core.data.RestoreCoordinator
import com.saker.bresys.core.data.RestoreCycleResult
import com.saker.bresys.core.remote.RemoteSource
import com.saker.bresys.core.remote.RestoreTable
import com.saker.bresys.core.remote.RestorePageResult
import com.saker.bresys.feature.FakeProjectRepository
import java.time.Instant
import java.time.Clock
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DiagnosticsViewModelTest {

  private val startedAt = Instant.parse("2026-10-12T09:00:00Z")
  private val finishedAt = Instant.parse("2026-10-12T09:01:00Z")
  private val cachedAt = Instant.parse("2026-10-12T10:00:00Z")

  @Before
  fun setUp() {
    Dispatchers.setMain(StandardTestDispatcher())
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  @Test
  fun `pluggy informa ultima execucao e item que precisa de atencao`() = runTest {
    val finance = FakeFinanceRepository(
      FinanceRepositoryState.Cached(
        FinanceDashboard(
          accounts = emptyList(),
          transactions = emptyList(),
          categories = emptyList(),
          items = listOf(FinanceItem("item-1", "Nu Pagamentos", "ERROR", "Credenciais expiradas", null)),
          lastConnectorRun = connectorRun("error", "item sem acesso").copy(connector = "pluggy"),
        ),
        cachedAt,
      ),
    )
    val viewModel = DiagnosticsViewModel(FakeProjectRepository(), finance).also { it.reread() }
    backgroundScope.launch { viewModel.pluggy.collect {} }
    advanceUntilIdle()

    assertEquals("error", viewModel.pluggy.value.run?.status)
    assertEquals("Nu Pagamentos", viewModel.pluggy.value.items.single().institution)
    assertTrue(viewModel.pluggy.value.items.single().needsAttention)
    assertEquals(1, finance.manualRefreshes)
  }

  @Test
  fun `running preserva horario de inicio ignorando maiusculas`() = runTest {
    val run = connectorRun("RuNnInG").copy(finishedAt = null)
    val repository = FakeProjectRepository(cachedState(run))
    val viewModel = createViewModel(repository)
    backgroundScope.launch { viewModel.github.collect {} }
    advanceUntilIdle()

    assertEquals(GithubRunState.Running(startedAt), viewModel.github.value.run)
  }

  @Test
  fun `ok preserva horarios ignorando maiusculas`() = runTest {
    val repository = FakeProjectRepository(cachedState(connectorRun("OK")))
    val viewModel = createViewModel(repository)
    backgroundScope.launch { viewModel.github.collect {} }
    advanceUntilIdle()

    assertEquals(GithubRunState.Succeeded(startedAt, finishedAt), viewModel.github.value.run)
  }

  @Test
  fun `error preserva horarios e mensagem ignorando maiusculas`() = runTest {
    val repository = FakeProjectRepository(cachedState(connectorRun("ErRoR", "github offline")))
    val viewModel = createViewModel(repository)
    backgroundScope.launch { viewModel.github.collect {} }
    advanceUntilIdle()

    assertEquals(
      GithubRunState.Failed(startedAt, finishedAt, "github offline"),
      viewModel.github.value.run,
    )
  }

  @Test
  fun `status desconhecido preserva texto recebido e horario de inicio`() = runTest {
    val repository = FakeProjectRepository(cachedState(connectorRun("FutureStatus")))
    val viewModel = createViewModel(repository)
    backgroundScope.launch { viewModel.github.collect {} }
    advanceUntilIdle()

    assertEquals(GithubRunState.UnknownStatus("FutureStatus", startedAt), viewModel.github.value.run)
  }

  @Test
  fun `cache sem execucao informa ausencia de execucao conhecida`() = runTest {
    val repository = FakeProjectRepository(cachedState(null))
    val viewModel = createViewModel(repository)
    backgroundScope.launch { viewModel.github.collect {} }
    advanceUntilIdle()

    assertEquals(GithubRunState.NoRun, viewModel.github.value.run)
    assertEquals(cachedAt, viewModel.github.value.cachedAt)
  }

  @Test
  fun `ok com error preenchido nao expoe mensagem`() = runTest {
    val repository = FakeProjectRepository(cachedState(connectorRun("ok", "erro antigo")))
    val viewModel = createViewModel(repository)
    backgroundScope.launch { viewModel.github.collect {} }
    advanceUntilIdle()

    assertEquals(GithubRunState.Succeeded(startedAt, finishedAt), viewModel.github.value.run)
  }

  @Test
  fun `running com error preenchido nao expoe mensagem`() = runTest {
    val repository = FakeProjectRepository(cachedState(connectorRun("running", "erro antigo")))
    val viewModel = createViewModel(repository)
    backgroundScope.launch { viewModel.github.collect {} }
    advanceUntilIdle()

    assertEquals(GithubRunState.Running(startedAt), viewModel.github.value.run)
  }

  @Test
  fun `falha de leitura sem cache informa indisponibilidade`() = runTest {
    val cause = IllegalStateException("offline")
    val repository = FakeProjectRepository().apply {
      refreshResult = ProjectRefreshResult.Failed(cause, null)
    }
    val viewModel = createViewModel(repository)
    backgroundScope.launch { viewModel.github.collect {} }
    advanceUntilIdle()

    assertEquals(GithubRunState.Unavailable, viewModel.github.value.run)
    assertNull(viewModel.github.value.cachedAt)
    assertEquals(GithubReadState.Failed(cause.message), viewModel.github.value.read)
  }

  @Test
  fun `falha de leitura preserva execucao e horario do cache observado`() = runTest {
    val cause = IllegalStateException("offline")
    val repository = FakeProjectRepository(cachedState(connectorRun("ok"))).apply {
      refreshResult = ProjectRefreshResult.Failed(cause, cachedAt.plusSeconds(60))
    }
    val viewModel = createViewModel(repository)
    backgroundScope.launch { viewModel.github.collect {} }
    advanceUntilIdle()

    assertEquals(GithubRunState.Succeeded(startedAt, finishedAt), viewModel.github.value.run)
    assertEquals(cachedAt, viewModel.github.value.cachedAt)
    assertEquals(GithubReadState.Failed(cause.message), viewModel.github.value.read)
  }

  @Test
  fun `refresh bem sucedido informa leitura atual`() = runTest {
    val repository = FakeProjectRepository(cachedState(connectorRun("ok"))).apply {
      refreshResult = ProjectRefreshResult.Refreshed(cachedAt)
    }
    val viewModel = createViewModel(repository)
    backgroundScope.launch { viewModel.github.collect {} }
    advanceUntilIdle()

    assertEquals(GithubReadState.Current, viewModel.github.value.read)
  }

  @Test
  fun `cache ainda valido informa cache mantido`() = runTest {
    val repository = FakeProjectRepository(cachedState(connectorRun("ok"))).apply {
      refreshResult = ProjectRefreshResult.CacheStillValid(cachedAt)
    }
    val viewModel = createViewModel(repository)
    backgroundScope.launch { viewModel.github.collect {} }
    advanceUntilIdle()

    assertEquals(GithubReadState.CacheKept, viewModel.github.value.read)
  }

  @Test
  fun `leitura permanece pendente ate liberar refresh`() = runTest {
    val gate = CompletableDeferred<Unit>()
    val repository = FakeProjectRepository(cachedState(connectorRun("running"))).apply {
      refreshGate = gate
    }
    val viewModel = createViewModel(repository)

    assertEquals(
      GithubDiagnostic(GithubRunState.Unavailable, null, GithubReadState.Pending),
      viewModel.github.value,
    )
    backgroundScope.launch { viewModel.github.collect {} }
    advanceUntilIdle()

    assertEquals(GithubRunState.Running(startedAt), viewModel.github.value.run)
    assertEquals(cachedAt, viewModel.github.value.cachedAt)
    assertEquals(GithubReadState.Pending, viewModel.github.value.read)

    gate.complete(Unit)
    advanceUntilIdle()

    assertEquals(GithubReadState.Current, viewModel.github.value.read)
  }

  @Test
  fun `refresh e forcado uma unica vez mesmo ao observar novamente`() = runTest {
    val repository = FakeProjectRepository()
    val viewModel = createViewModel(repository)
    val collector = backgroundScope.launch { viewModel.github.collect {} }
    advanceUntilIdle()
    collector.cancel()
    advanceUntilIdle()

    backgroundScope.launch { viewModel.github.collect {} }
    runCurrent()
    advanceUntilIdle()

    assertEquals(1, repository.manualRefreshes)
    assertEquals(0, repository.automaticRefreshes)
  }

  @Test
  fun `reabrir a tela rele o servidor mesmo com o viewmodel vivo`() = runTest {
    val repository = FakeProjectRepository()
    val finance = FakeFinanceRepository(FinanceRepositoryState.Empty)
    val viewModel = DiagnosticsViewModel(repository, finance)
    backgroundScope.launch { viewModel.github.collect {} }

    viewModel.reread()
    advanceUntilIdle()
    viewModel.reread()
    advanceUntilIdle()

    // O ViewModel vive com a Activity: ler so no init deixava a segunda abertura com a
    // leitura da primeira, e o Diagnostico existe para dizer como esta agora.
    assertEquals(2, repository.manualRefreshes)
    assertEquals(2, finance.manualRefreshes)
  }

  @Test
  fun `excecao no refresh informa falha e continua observando cache`() = runTest {
    val cause = IllegalStateException()
    val repository = FakeProjectRepository().apply { refreshFailure = cause }
    val viewModel = createViewModel(repository)
    backgroundScope.launch { viewModel.github.collect {} }
    advanceUntilIdle()

    assertEquals(GithubRunState.Unavailable, viewModel.github.value.run)
    assertEquals(GithubReadState.Failed(cause.message), viewModel.github.value.read)

    repository.state.value = cachedState(connectorRun("ok"))
    advanceUntilIdle()

    assertEquals(GithubRunState.Succeeded(startedAt, finishedAt), viewModel.github.value.run)
    assertEquals(cachedAt, viewModel.github.value.cachedAt)
    assertEquals(GithubReadState.Failed(null), viewModel.github.value.read)
  }

  @Test
  fun restoreObservesStageLastSuccessAttemptAndIssueDetails() = runTest {
    val f = RestoreFixture(RestorePhase.REMINDERS)
    backgroundScope.launch { f.viewModel.restore.collect {} }
    runCurrent()
    advanceUntilIdle()

    assertEquals(RestorePhase.REMINDERS, f.viewModel.restore.value.phase)
    assertEquals(cachedAt, f.viewModel.restore.value.lastSuccessAt)
    assertEquals(startedAt, f.viewModel.restore.value.lastAttemptAt)
    assertEquals("Lendo lembretes", f.viewModel.restore.value.message)
    assertEquals(1, f.viewModel.restore.value.pendingCount)
    assertEquals(listOf(f.issue), f.viewModel.restore.value.issues)

    f.state.value = f.state.value!!.copy(phase = RestorePhase.EVENTS, lastAttemptAt = finishedAt)
    f.issues.value = listOf(f.issue, f.issue.copy(entity = "reminder_logs", remoteId = "log-2"))
    advanceUntilIdle()

    assertEquals(RestorePhase.EVENTS, f.viewModel.restore.value.phase)
    assertEquals("Lendo eventos", f.viewModel.restore.value.message)
    assertEquals(finishedAt, f.viewModel.restore.value.lastAttemptAt)
    assertEquals(2, f.viewModel.restore.value.pendingCount)
    assertEquals(f.issues.value, f.viewModel.restore.value.issues)

    f.state.value = f.state.value!!.copy(phase = RestorePhase.REMINDER_LOGS)
    advanceUntilIdle()
    assertEquals("Lendo histórico de lembretes", f.viewModel.restore.value.message)
    assertEquals(RestorePhase.REMINDER_LOGS, f.viewModel.restore.value.phase)
  }

  @Test
  fun schedulingPendingIsNotCompleteAndKeepsPreviousSuccess() = runTest {
    val f = RestoreFixture(RestorePhase.SCHEDULING)
    backgroundScope.launch { f.viewModel.restore.collect {} }
    runCurrent()
    advanceUntilIdle()

    assertEquals(RestorePhase.SCHEDULING, f.viewModel.restore.value.phase)
    assertEquals("Dados recuperados; falta reagendar lembretes", f.viewModel.restore.value.message)
    assertEquals(cachedAt, f.viewModel.restore.value.lastSuccessAt)

    f.issues.value = emptyList()
    f.state.value = f.state.value!!.copy(phase = RestorePhase.COMPLETE, lastSuccessAt = finishedAt)
    advanceUntilIdle()

    assertEquals(RestorePhase.COMPLETE, f.viewModel.restore.value.phase)
    assertEquals("Concluída", f.viewModel.restore.value.message)
    assertEquals(finishedAt, f.viewModel.restore.value.lastSuccessAt)
    assertEquals(0, f.viewModel.restore.value.pendingCount)
  }

  @Test
  fun partialRestoreReportsIssuesWithoutClaimingSuccess() = runTest {
    val f = RestoreFixture(RestorePhase.PARTIAL)
    backgroundScope.launch { f.viewModel.restore.collect {} }
    runCurrent()
    advanceUntilIdle()

    val diagnostic = f.viewModel.restore.value
    assertEquals(RestorePhase.PARTIAL, diagnostic.phase)
    assertEquals("Restauração parcial", diagnostic.message)
    assertFalse(diagnostic.message.contains("Concluída"))
    assertEquals(cachedAt, diagnostic.lastSuccessAt)
    assertEquals(1, diagnostic.pendingCount)
    assertEquals("events", diagnostic.issues.single().entity)
    assertEquals("remote-1", diagnostic.issues.single().remoteId)
    assertEquals("Colisão de identidade", diagnostic.issues.single().reason)
  }

  @Test
  fun unconfiguredRestoreKeepsPendingWithoutRequestingWorkOnObservation() = runTest {
    val f = RestoreFixture(RestorePhase.PENDING, configured = false)
    backgroundScope.launch { f.viewModel.restore.collect {} }
    runCurrent()
    advanceUntilIdle()

    assertEquals("Restauração não configurada", f.viewModel.restore.value.message)
    assertEquals(RestorePhase.PENDING, f.viewModel.restore.value.phase)
    assertEquals(startedAt, f.viewModel.restore.value.lastAttemptAt)
    assertEquals(RestorePhase.PENDING, f.state.value?.phase)
    assertEquals(0, f.requests)
  }

  @Test
  fun pendingRestoreShowsWaitingForExecutionAndLastAttempt() = runTest {
    val f = RestoreFixture(RestorePhase.PENDING)
    backgroundScope.launch { f.viewModel.restore.collect {} }
    runCurrent()
    advanceUntilIdle()

    assertEquals("Aguardando execução", f.viewModel.restore.value.message)
    assertEquals(startedAt, f.viewModel.restore.value.lastAttemptAt)
    assertEquals(0, f.requests)
    assertFalse(f.viewModel.restore.value.message.contains("Concluída"))
  }

  @Test
  fun interruptedNetworkReadKeepsStageAndExplainsWaitingWithoutSuccess() = runTest {
    val f = RestoreFixture(RestorePhase.EVENTS)
    f.state.value = f.state.value!!.copy(lastError = "Rede indisponível durante a restauração (IOException)")
    backgroundScope.launch { f.viewModel.restore.collect {} }
    runCurrent()
    advanceUntilIdle()

    assertEquals(RestorePhase.EVENTS, f.viewModel.restore.value.phase)
    assertEquals("Aguardando rede", f.viewModel.restore.value.message)
    assertEquals(startedAt, f.viewModel.restore.value.lastAttemptAt)
    assertEquals(cachedAt, f.viewModel.restore.value.lastSuccessAt)
    assertEquals(f.state.value!!.lastError, f.viewModel.restore.value.error)
    assertFalse(f.viewModel.restore.value.message.contains("Concluída"))
  }

  @Test
  fun restoreNowRequestsResumeWithoutChangingCheckpointLocally() = runTest {
    val f = RestoreFixture(RestorePhase.FAILED)
    f.state.value = f.state.value!!.copy(resumePhase = RestorePhase.EVENTS, resumeId = "event-42")
    val before = f.state.value
    backgroundScope.launch { f.viewModel.restore.collect {} }
    runCurrent()
    advanceUntilIdle()
    assertEquals(0, f.requests)

    f.viewModel.restoreNow()
    advanceUntilIdle()

    assertEquals(1, f.requests)
    assertEquals(before, f.state.value)
  }

  @Test
  fun failedRestoreDescribesCauseWithoutPersonalPayload() = runTest {
    val f = RestoreFixture(RestorePhase.FAILED)
    val personalPayload = """{"raw_text":"consulta pessoal sigilosa","amount_cents":123456,"token":"segredo-fixture"}"""
    val dao = object : com.saker.bresys.core.data.RestoreDao by FlowRestoreDao() {
      override suspend fun state(): RestoreStateEntity? = f.state.value
      override suspend fun saveState(state: RestoreStateEntity) { f.state.value = state }
    }
    f.state.value = f.state.value!!.copy(phase = RestorePhase.PENDING)
    val source = object : RemoteSource {
      override val isConfigured = true
      override suspend fun readPage(table: RestoreTable, afterId: String?, ownerId: String): RestorePageResult =
        RestorePageResult.Rejected(400, personalPayload)
    }
    val coordinator = RestoreCoordinator(
      source, { _, _, _ -> error("Página recusada não deve ser aplicada") }, dao, { "owner" },
      Clock.fixed(startedAt, ZoneOffset.UTC), Mutex(), { error("Falha não pode agendar") },
    )
    assertEquals(RestoreCycleResult.FAILURE, coordinator.run())
    backgroundScope.launch { f.viewModel.restore.collect {} }
    runCurrent()
    advanceUntilIdle()

    val diagnostic = f.viewModel.restore.value
    assertEquals(RestorePhase.FAILED, diagnostic.phase)
    assertEquals("Restauração interrompida", diagnostic.message)
    assertEquals("Leitura da restauração recusada (HTTP 400)", diagnostic.error)
    assertEquals(cachedAt, diagnostic.lastSuccessAt)
    assertEquals(startedAt, diagnostic.lastAttemptAt)
    assertFalse(diagnostic.message.contains("Concluída"))
    val visible = diagnostic.toString()
    listOf("consulta pessoal sigilosa", "123456", "segredo-fixture", "raw_text", "token").forEach {
      assertFalse("Diagnóstico não pode expor $it", visible.contains(it))
    }
  }

  private inner class RestoreFixture(phase: String, configured: Boolean = true) {
    val issue = RestoreIssueEntity("events", "remote-1", "local-1", "Colisão de identidade", startedAt)
    val state = MutableStateFlow<RestoreStateEntity?>(RestoreStateEntity(
      phase = phase, lastSuccessAt = cachedAt, lastAttemptAt = startedAt,
    ))
    val issues = MutableStateFlow(listOf(issue))
    var requests = 0
    val viewModel = DiagnosticsViewModel(
      repository = FakeProjectRepository(), financeRepository = FakeFinanceRepository(FinanceRepositoryState.Empty),
      restoreState = state, restoreIssues = issues, restoreConfigured = configured,
      requestRestore = { requests++ },
    )
  }

  private fun connectorRun(status: String, error: String? = null): ConnectorRun = ConnectorRun(
    id = "run-1",
    connector = "github",
    startedAt = startedAt,
    finishedAt = finishedAt,
    status = status,
    error = error,
    stats = JsonObject(emptyMap()),
  )

  private fun createViewModel(repository: FakeProjectRepository): DiagnosticsViewModel =
    DiagnosticsViewModel(repository, FakeFinanceRepository(FinanceRepositoryState.Empty)).also { it.reread() }

  private fun cachedState(run: ConnectorRun?): ProjectRepositoryState.Cached =
    ProjectRepositoryState.Cached(
      dashboard = ProjectDashboard(
        githubDays = emptyList(),
        githubRepositories = emptyList(),
        githubCommitHours = emptyList(),
        projects = emptyList(),
        projectMetrics = emptyList(),
        lastConnectorRun = run,
      ),
      fetchedAt = cachedAt,
    )
}

private class FakeFinanceRepository(initial: FinanceRepositoryState) : FinanceRepository {
  val state = MutableStateFlow(initial)
  var manualRefreshes = 0

  override fun observe() = state

  override suspend fun refresh(force: Boolean): FinanceRefreshResult {
    if (force) manualRefreshes++
    return FinanceRefreshResult.Refreshed(Instant.parse("2026-10-12T10:00:00Z"))
  }
}
