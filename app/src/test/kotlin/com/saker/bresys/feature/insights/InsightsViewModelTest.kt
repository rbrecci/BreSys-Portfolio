package com.saker.bresys.feature.insights

import com.saker.bresys.core.data.GithubDay
import com.saker.bresys.core.data.ProjectDashboard
import com.saker.bresys.core.data.ProjectRepositoryState
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.events.TimelineFilter
import com.saker.bresys.feature.FakeEventRepository
import com.saker.bresys.feature.FakeProjectRepository
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class InsightsViewModelTest {
  private val zone = ZoneId.of("America/Sao_Paulo")
  private val now = Instant.parse("2026-10-15T15:00:00Z")
  private val clock = Clock.fixed(now, ZoneOffset.UTC)
  private val today = LocalDate.of(2026, 10, 15)
  private val fetchedAt = Instant.parse("2026-10-15T12:00:00Z")

  @Before
  fun setUp() {
    Dispatchers.setMain(StandardTestDispatcher())
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  private fun cached(daysBack: Int) = ProjectRepositoryState.Cached(
    ProjectDashboard(
      githubDays = (1..daysBack).map { GithubDay(today.minusDays(it.toLong()), 2) },
      githubRepositories = emptyList(),
      githubCommitHours = emptyList(),
      projects = emptyList(),
      projectMetrics = emptyList(),
      lastConnectorRun = null,
    ),
    fetchedAt,
  )

  private fun sleepNight(daysAgo: Int, hours: Double, status: EventStatus = EventStatus.CONFIRMED) = Event(
    id = "sleep-$daysAgo-$hours-$status",
    occurredAt = today.minusDays(daysAgo.toLong()).atTime(10, 0).atZone(zone).toInstant(),
    type = EventType.SLEEP,
    source = EventSource.MANUAL,
    quantity = hours,
    unit = "hour",
    status = status,
  )

  private fun TestScope.collecting(viewModel: InsightsViewModel) {
    backgroundScope.launch { viewModel.uiState.collect {} }
  }

  @Test
  fun `comeca em Loading e vai a Content com o cache e sem nenhum sono`() = runTest {
    val viewModel = InsightsViewModel(FakeEventRepository(), FakeProjectRepository(cached(60)), clock, zone)
    collecting(viewModel)

    assertEquals(InsightsUiState.Loading, viewModel.uiState.value)
    advanceUntilIdle()

    val content = viewModel.uiState.value as InsightsUiState.Content
    assertTrue(content.weekday is WeekdayProductivity.Ready)
    assertEquals(SleepVsContributions.Insufficient(pairedNights = 0, needed = 14), content.sleep)
    assertEquals(fetchedAt, content.githubCachedAt)
  }

  @Test
  fun `GitHub ainda nao lido deixa weekday e sleep nulos mesmo com sono gravado`() = runTest {
    val events = FakeEventRepository((1..14).map { sleepNight(it, 7.0) })
    val viewModel = InsightsViewModel(events, FakeProjectRepository(ProjectRepositoryState.Empty), clock, zone)
    collecting(viewModel)
    advanceUntilIdle()

    assertEquals(InsightsUiState.Content(weekday = null, sleep = null, githubCachedAt = null), viewModel.uiState.value)
  }

  @Test
  fun `recalcula quando entra um evento de sono novo`() = runTest {
    val events = FakeEventRepository()
    val viewModel = InsightsViewModel(events, FakeProjectRepository(cached(60)), clock, zone)
    collecting(viewModel)
    advanceUntilIdle()
    assertEquals(SleepVsContributions.Insufficient(0, 14), (viewModel.uiState.value as InsightsUiState.Content).sleep)

    events.events.value = (1..14).map { sleepNight(it, if (it % 2 == 0) 6.0 else 8.0) }
    advanceUntilIdle()

    val sleep = (viewModel.uiState.value as InsightsUiState.Content).sleep
    assertTrue(sleep is SleepVsContributions.Ready)
    assertEquals(14, (sleep as SleepVsContributions.Ready).pairedNights)
  }

  @Test
  fun `emissao do GitHub apos virada do dia inclui sono gravado depois da abertura`() = runTest {
    val advancingClock = MutableClock(now, ZoneOffset.UTC)
    val events = FakeEventRepository((1..13).map { sleepNight(it, if (it % 2 == 0) 6.0 else 8.0) })
    val initialCache = cached(13).let { cache ->
      cache.copy(dashboard = cache.dashboard.copy(githubDays = cache.dashboard.githubDays + GithubDay(today, 2)))
    }
    val projects = FakeProjectRepository(initialCache)
    val viewModel = InsightsViewModel(events, projects, advancingClock, zone)
    collecting(viewModel)
    advanceUntilIdle()
    assertEquals(SleepVsContributions.Insufficient(13, 14), (viewModel.uiState.value as InsightsUiState.Content).sleep)

    advancingClock.currentInstant = now.plusSeconds(3_600)
    events.record(sleepNight(0, 6.0).copy(occurredAt = advancingClock.instant()))
    advanceUntilIdle()
    assertEquals(SleepVsContributions.Insufficient(13, 14), (viewModel.uiState.value as InsightsUiState.Content).sleep)

    advancingClock.currentInstant = today.plusDays(1).atStartOfDay(zone).toInstant()
    projects.state.value = initialCache.copy(fetchedAt = advancingClock.instant())
    advanceUntilIdle()

    val sleep = (viewModel.uiState.value as InsightsUiState.Content).sleep
    assertTrue(sleep is SleepVsContributions.Ready)
    sleep as SleepVsContributions.Ready
    assertEquals(14, sleep.pairedNights)
    assertEquals(7.0, sleep.medianHours, 0.0)
    assertEquals(7, sleep.lessSleep.nights)
    assertEquals(7, sleep.moreSleep.nights)
  }

  @Test
  fun `sono pendente ou fora da janela de 364 dias nao chega ao calculo`() = runTest {
    val events = FakeEventRepository(
      listOf(sleepNight(1, 7.0, EventStatus.PENDING), sleepNight(1, 7.0, EventStatus.DISMISSED), sleepNight(400, 7.0)),
    )
    val viewModel = InsightsViewModel(events, FakeProjectRepository(cached(60)), clock, zone)
    collecting(viewModel)
    advanceUntilIdle()

    assertEquals(SleepVsContributions.Insufficient(0, 14), (viewModel.uiState.value as InsightsUiState.Content).sleep)
  }

  @Test
  fun `consulta de sono usa tipo status e inicio da janela de 364 dias sem teto`() = runTest {
    val events = FakeEventRepository()
    val viewModel = InsightsViewModel(events, FakeProjectRepository(cached(60)), clock, zone)
    collecting(viewModel)
    advanceUntilIdle()

    assertEquals(
      TimelineFilter(
        types = setOf(EventType.SLEEP),
        statuses = setOf(EventStatus.CONFIRMED),
        from = Instant.parse("2025-10-16T03:00:00Z"),
        to = null,
      ),
      events.lastFilter,
    )
  }

  @Test
  fun `refresh chama a leitura nao forcada uma vez e so quando pedido`() = runTest {
    val projects = FakeProjectRepository(cached(60))
    val viewModel = InsightsViewModel(FakeEventRepository(), projects, clock, zone)
    collecting(viewModel)
    advanceUntilIdle()
    assertEquals(0, projects.automaticRefreshes)

    viewModel.refresh()
    advanceUntilIdle()

    assertEquals(1, projects.automaticRefreshes)
    assertEquals(0, projects.manualRefreshes)
  }

  @Test
  fun `refresh engole falha da leitura`() = runTest {
    val projects = FakeProjectRepository(cached(60)).apply { refreshFailure = IllegalStateException("offline") }
    val viewModel = InsightsViewModel(FakeEventRepository(), projects, clock, zone)
    collecting(viewModel)

    viewModel.refresh()
    advanceUntilIdle()

    assertEquals(1, projects.automaticRefreshes)
    assertTrue(viewModel.uiState.value is InsightsUiState.Content)
  }

  private class MutableClock(var currentInstant: Instant, private val zone: ZoneId) : Clock() {
    override fun instant(): Instant = currentInstant
    override fun getZone(): ZoneId = zone
    override fun withZone(zone: ZoneId): Clock = MutableClock(currentInstant, zone)
  }
}
