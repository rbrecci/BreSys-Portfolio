package com.saker.bresys.feature.projects

import com.saker.bresys.core.data.ProjectDashboard
import com.saker.bresys.core.data.ProjectRepositoryState
import com.saker.bresys.feature.FakeProjectRepository
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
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
class ProjectsViewModelTest {

  @Before
  fun setUp() {
    Dispatchers.setMain(StandardTestDispatcher())
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  @Test
  fun `viewmodel nao atualiza ao ser construido`() = runTest {
    val repository = FakeProjectRepository()
    val viewModel = ProjectsViewModel(repository)
    backgroundScope.launch { viewModel.uiState.collect {} }

    assertEquals(ProjectsUiState.Loading, viewModel.uiState.value)
    advanceUntilIdle()

    assertEquals(ProjectsUiState.Empty, viewModel.uiState.value)
    assertEquals(0, repository.automaticRefreshes)
  }

  @Test
  fun `viewmodel engole falha de atualizacao`() = runTest {
    val dashboard = ProjectDashboard(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), null)
    val fetchedAt = Instant.parse("2026-10-12T10:00:00Z")
    val cached = ProjectRepositoryState.Cached(dashboard, fetchedAt)
    val repository = FakeProjectRepository(cached).apply { refreshFailure = IllegalStateException("offline") }
    val viewModel = ProjectsViewModel(repository)
    backgroundScope.launch { viewModel.uiState.collect {} }
    advanceUntilIdle()

    viewModel.refresh()
    advanceUntilIdle()

    assertEquals(1, repository.automaticRefreshes)
    assertEquals(false, viewModel.refreshing.value)
  }

  @Test
  fun `refresh encaminha cada chamada ao repositorio`() = runTest {
    val repository = FakeProjectRepository()
    val viewModel = ProjectsViewModel(repository)

    assertEquals(0, repository.automaticRefreshes)
    viewModel.refresh()
    viewModel.refresh()
    advanceUntilIdle()

    assertEquals(2, repository.automaticRefreshes)
  }

  @Test
  fun `refreshing fica verdadeiro durante a atualizacao`() = runTest {
    val gate = CompletableDeferred<Unit>()
    val repository = FakeProjectRepository().apply { refreshGate = gate }
    val viewModel = ProjectsViewModel(repository)

    viewModel.refresh()
    advanceUntilIdle()

    assertEquals(true, viewModel.refreshing.value)
    gate.complete(Unit)
    advanceUntilIdle()
    assertEquals(false, viewModel.refreshing.value)
  }

  @Test
  fun `refreshing volta a falso quando o repositorio falha`() = runTest {
    val repository = FakeProjectRepository().apply { refreshFailure = IllegalStateException("offline") }
    val viewModel = ProjectsViewModel(repository)

    viewModel.refresh()
    advanceUntilIdle()

    assertEquals(false, viewModel.refreshing.value)
  }
}
