package com.saker.bresys.feature.projects

import com.saker.bresys.core.data.Project
import com.saker.bresys.core.data.ProjectDashboard
import com.saker.bresys.core.data.ProjectRepositoryState
import com.saker.bresys.feature.FakeProjectRepository
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ProjectDetailViewModelTest {

  @Before
  fun setUp() {
    Dispatchers.setMain(StandardTestDispatcher())
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  @Test
  fun `observa os dados do projeto no cache e atualiza`() = runTest {
    val dashboard = dashboard()
    val fetchedAt = Instant.parse("2026-10-12T10:00:00Z")
    val repository = FakeProjectRepository(ProjectRepositoryState.Cached(dashboard, fetchedAt))
    val viewModel = ProjectDetailViewModel(repository, "projeto-exemplo")
    backgroundScope.launch { viewModel.uiState.collect {} }
    advanceUntilIdle()

    val content = viewModel.uiState.value as ProjectDetailUiState.Content
    assertEquals("project-1", content.detail.project.id)
    assertEquals(fetchedAt, content.fetchedAt)
    assertEquals(1, repository.automaticRefreshes)
  }

  @Test
  fun `slug removido do cache resulta em projeto nao encontrado`() = runTest {
    val repository = FakeProjectRepository(ProjectRepositoryState.Cached(dashboard(), Instant.EPOCH))
    val viewModel = ProjectDetailViewModel(repository, "missing")
    backgroundScope.launch { viewModel.uiState.collect {} }
    advanceUntilIdle()

    assertEquals(ProjectDetailUiState.NotFound, viewModel.uiState.value)
  }

  @Test
  fun `cache vazio nao trava a tela`() = runTest {
    val viewModel = ProjectDetailViewModel(FakeProjectRepository(), "projeto-exemplo")
    backgroundScope.launch { viewModel.uiState.collect {} }
    advanceUntilIdle()

    assertEquals(ProjectDetailUiState.NotFound, viewModel.uiState.value)
  }

  private fun dashboard() = ProjectDashboard(
    githubDays = emptyList(),
    githubRepositories = emptyList(),
    githubCommitHours = emptyList(),
    projects = listOf(Project("project-1", "Projeto Exemplo", "projeto-exemplo", "content", null, true)),
    projectMetrics = emptyList(),
    lastConnectorRun = null,
  )
}
