package com.saker.bresys.core.data

import com.saker.bresys.core.remote.SelectResult
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectRepositoryTest {

  @Test
  fun skipsAutomaticRefreshInsideOneHour() = runTest {
    val clock = MutableClock(Instant.parse("2026-10-12T12:00:00Z"))
    val remote = successfulRemote()
    val repository = RoomProjectRepository(FakeRemoteCacheDao(), remote::select, clock)

    repository.refresh()
    repository.refresh()

    assertEquals(6, remote.calls.size)
  }

  @Test
  fun refreshesAutomaticallyAtOneHour() = runTest {
    val clock = MutableClock(Instant.parse("2026-10-12T12:00:00Z"))
    val remote = successfulRemote()
    val repository = RoomProjectRepository(FakeRemoteCacheDao(), remote::select, clock)

    repository.refresh()
    clock.advanceSeconds(3600)
    repository.refresh()

    assertEquals(12, remote.calls.size)
  }

  @Test
  fun manualRefreshIgnoresOneHourWindow() = runTest {
    val clock = MutableClock(Instant.parse("2026-10-12T12:00:00Z"))
    val remote = successfulRemote()
    val repository = RoomProjectRepository(FakeRemoteCacheDao(), remote::select, clock)

    repository.refresh()
    repository.refresh(force = true)

    assertEquals(12, remote.calls.size)
  }

  @Test
  fun networkFailureKeepsPreviousCacheAndTimestamp() = runTest {
    val clock = MutableClock(Instant.parse("2026-10-12T12:00:00Z"))
    val dao = FakeRemoteCacheDao()
    val remote = successfulRemote()
    val repository = RoomProjectRepository(dao, remote::select, clock)
    repository.refresh()
    val previous = dao.get(PROJECT_CACHE_KEY)
    clock.advanceSeconds(7200)
    remote.response = { _, _ -> SelectResult.Unavailable(IllegalStateException("offline")) }

    repository.refresh()

    assertEquals(previous, dao.get(PROJECT_CACHE_KEY))
  }

  @Test
  fun corruptCacheEmitsEmptyStateWithoutThrowing() = runTest {
    val clock = MutableClock(Instant.parse("2026-10-12T12:00:00Z"))
    val dao = FakeRemoteCacheDao()
    dao.upsert(RemoteCacheEntity(PROJECT_CACHE_KEY, "{corrupt", clock.instant()))
    val repository = RoomProjectRepository(dao, successfulRemote().let { it::select }, clock)

    assertTrue(repository.observe().first() is ProjectRepositoryState.Empty)
  }

  @Test
  fun networkFailureWithoutCacheEmitsEmptyState() = runTest {
    val clock = MutableClock(Instant.parse("2026-10-12T12:00:00Z"))
    val remote = RecordingProjectRemote { _, _ -> SelectResult.Unavailable(IllegalStateException("offline")) }
    val repository = RoomProjectRepository(FakeRemoteCacheDao(), remote::select, clock)

    repository.refresh()

    assertTrue(repository.observe().first() is ProjectRepositoryState.Empty)
  }

  @Test
  fun decodesTimestampsAndMetricsInTheShapePostgrestReturns() = runTest {
    val clock = MutableClock(Instant.parse("2026-10-12T12:00:00Z"))
    val bodies = mapOf(
      "github_days" to """[{"day":"2026-10-12","count":3}]""",
      "github_repos" to """[{"name_with_owner":"equipe-exemplo/app-demo","is_private":true,"language":"Kotlin","pushed_at":"2026-10-11T22:10:00+00:00","last_commit_at":null}]""",
      "github_commit_hours" to """[{"day":"2026-10-12","hour_utc":9,"count":2}]""",
      "projects" to """[{"id":"p1","name":"Projeto Exemplo","slug":"projeto-exemplo","kind":"content","repo":"equipe-exemplo/projeto-exemplo","pinned":true}]""",
      "project_metrics" to """[{"project_id":"p1","day":"2026-10-12","metrics":{"counters":[{"label":"NPCs","count":45}],"pending":[{"label":"Gaps","items":[{"text":"item","state":"frozen"}]}],"next":{"label":"Sessao","value":7}}}]""",
      "connector_runs" to """[{"id":"run-1","connector":"github","started_at":"2026-10-12T09:00:01.123456+00:00","finished_at":"2026-10-12T09:00:05+00:00","status":"ok","error":null,"stats":{}}]""",
    )
    val remote = RecordingProjectRemote { table, _ -> SelectResult.Success(bodies.getValue(table)) }
    val repository = RoomProjectRepository(FakeRemoteCacheDao(), remote::select, clock)

    repository.refresh()
    val state = repository.observe().first()

    assertTrue(state is ProjectRepositoryState.Cached)
    val dashboard = (state as ProjectRepositoryState.Cached).dashboard
    assertEquals(Instant.parse("2026-10-11T22:10:00Z"), dashboard.githubRepositories.single().pushedAt)
    assertEquals(Instant.parse("2026-10-12T09:00:05Z"), dashboard.lastConnectorRun?.finishedAt)
    assertEquals(PendingState.FROZEN, dashboard.projectMetrics.single().metrics.pending.single().items.single().state)
  }

  @Test
  fun decodesStatusAndRecentCommitsAndKeepsThemThroughTheCache() = runTest {
    val metrics = """{"counters":[],"pending":[],"next":null,"status":{"state":"em andamento","updated":"2026-10-12","phase":"Parte 1","summary":"Resumo","progress":["a"],"next":["b","c"]},"recentCommits":[{"sha":"abc1234","message":"Msg","body":"Corpo","date":"2026-10-12T22:05:00-03:00","files":[{"path":"docs/a.md","additions":3,"deletions":1}],"filesTotal":6,"additions":10,"deletions":2},{"sha":"def5678","message":"Sem extras","date":"2026-10-11T09:00:00+00:00"}]}"""

    val metric = observeMetrics(metrics)

    val status = metric.status!!
    assertEquals("em andamento", status.state)
    assertEquals("2026-10-12", status.updated)
    assertEquals(listOf("b", "c"), status.next)
    val (full, bare) = metric.recentCommits
    assertEquals("docs/a.md", full.files.single().path)
    assertEquals(6, full.filesTotal)
    assertEquals(10, full.additions)
    assertEquals("", bare.body)
    assertTrue(bare.files.isEmpty())
    assertEquals(0, bare.filesTotal)
  }

  @Test
  fun oldMetricsJsonWithoutTheNewFieldsStillDecodes() = runTest {
    val metric = observeMetrics("""{"counters":[{"label":"NPCs","count":45}],"pending":[],"next":null}""")

    assertNull(metric.status)
    assertTrue(metric.recentCommits.isEmpty())
    assertEquals(45, metric.counters.single().count)
  }

  @Test
  fun nullStatusDecodesAsNoStatus() = runTest {
    val metric = observeMetrics("""{"counters":[],"pending":[],"next":null,"status":null,"recentCommits":[]}""")

    assertNull(metric.status)
    assertTrue(metric.recentCommits.isEmpty())
  }

  @Test
  fun statusWithoutProgressAndNextDecodesWithEmptyLists() = runTest {
    val metric = observeMetrics("""{"status":{"state":"pausado","updated":"2026-10-12","phase":"P","summary":"S"}}""")

    val status = metric.status!!
    assertTrue(status.progress.isEmpty())
    assertTrue(status.next.isEmpty())
  }

  @Test
  fun undecodableCacheDoesNotBlockTheAutomaticRefresh() = runTest {
    val clock = MutableClock(Instant.parse("2026-10-12T12:00:00Z"))
    val dao = FakeRemoteCacheDao()
    dao.upsert(RemoteCacheEntity(PROJECT_CACHE_KEY, "{corrupt", clock.instant()))
    val remote = successfulRemote()
    val repository = RoomProjectRepository(dao, remote::select, clock)

    repository.refresh()

    assertEquals(6, remote.calls.size)
  }

  @Test
  fun successfulRefreshReturnsFetchedAtFromClock() = runTest {
    val fetchedAt = Instant.parse("2026-10-12T12:00:00Z")
    val clock = MutableClock(fetchedAt)
    val remote = successfulRemote()
    val repository = RoomProjectRepository(FakeRemoteCacheDao(), remote::select, clock)

    val result = repository.refresh()

    assertEquals(ProjectRefreshResult.Refreshed(fetchedAt), result)
  }

  @Test
  fun automaticRefreshInsideOneHourReturnsPreviousFetchedAt() = runTest {
    val fetchedAt = Instant.parse("2026-10-12T12:00:00Z")
    val clock = MutableClock(fetchedAt)
    val remote = successfulRemote()
    val repository = RoomProjectRepository(FakeRemoteCacheDao(), remote::select, clock)
    repository.refresh()
    clock.advanceSeconds(60)

    val result = repository.refresh()

    assertEquals(ProjectRefreshResult.CacheStillValid(fetchedAt), result)
    assertEquals(6, remote.calls.size)
  }

  @Test
  fun forcedRefreshInsideOneHourReturnsNewFetchedAt() = runTest {
    val clock = MutableClock(Instant.parse("2026-10-12T12:00:00Z"))
    val remote = successfulRemote()
    val repository = RoomProjectRepository(FakeRemoteCacheDao(), remote::select, clock)
    repository.refresh()
    clock.advanceSeconds(60)

    val result = repository.refresh(force = true)

    assertEquals(ProjectRefreshResult.Refreshed(clock.instant()), result)
    assertEquals(12, remote.calls.size)
  }

  @Test
  fun failedRefreshReturnsCauseAndPreviousCachedAtWithoutChangingCache() = runTest {
    val cachedAt = Instant.parse("2026-10-12T12:00:00Z")
    val clock = MutableClock(cachedAt)
    val dao = FakeRemoteCacheDao()
    val remote = successfulRemote()
    val repository = RoomProjectRepository(dao, remote::select, clock)
    repository.refresh()
    val previous = dao.get(PROJECT_CACHE_KEY)
    clock.advanceSeconds(7200)
    val cause = IllegalStateException("offline")
    remote.response = { _, _ -> SelectResult.Unavailable(cause) }

    val result = repository.refresh()

    assertEquals(ProjectRefreshResult.Failed(cause, cachedAt), result)
    assertEquals(previous, dao.get(PROJECT_CACHE_KEY))
  }

  @Test
  fun failedRefreshWithoutCacheReturnsCauseAndNullCachedAt() = runTest {
    val clock = MutableClock(Instant.parse("2026-10-12T12:00:00Z"))
    val dao = FakeRemoteCacheDao()
    val cause = IllegalStateException("offline")
    val remote = RecordingProjectRemote { _, _ -> SelectResult.Unavailable(cause) }
    val repository = RoomProjectRepository(dao, remote::select, clock)

    val result = repository.refresh()

    assertEquals(ProjectRefreshResult.Failed(cause, null), result)
    assertNull(dao.get(PROJECT_CACHE_KEY))
  }

  @Test
  fun failedRefreshWithCorruptCacheReturnsCauseAndNullCachedAt() = runTest {
    val clock = MutableClock(Instant.parse("2026-10-12T12:00:00Z"))
    val dao = FakeRemoteCacheDao()
    dao.upsert(RemoteCacheEntity(PROJECT_CACHE_KEY, "{corrupt", clock.instant()))
    val cause = IllegalStateException("offline")
    val remote = RecordingProjectRemote { _, _ -> SelectResult.Unavailable(cause) }
    val repository = RoomProjectRepository(dao, remote::select, clock)

    val result = repository.refresh()

    assertEquals(ProjectRefreshResult.Failed(cause, null), result)
  }

  private suspend fun observeMetrics(metricsJson: String): ProjectMetrics {
    val bodies = mapOf(
      "github_days" to "[]",
      "github_repos" to "[]",
      "github_commit_hours" to "[]",
      "projects" to "[]",
      "project_metrics" to """[{"project_id":"p1","day":"2026-10-12","metrics":$metricsJson}]""",
      "connector_runs" to "[]",
    )
    val remote = RecordingProjectRemote { table, _ -> SelectResult.Success(bodies.getValue(table)) }
    val clock = MutableClock(Instant.parse("2026-10-12T12:00:00Z"))
    val repository = RoomProjectRepository(FakeRemoteCacheDao(), remote::select, clock)

    repository.refresh()

    return (repository.observe().first() as ProjectRepositoryState.Cached).dashboard.projectMetrics.single().metrics
  }

  private fun successfulRemote(): RecordingProjectRemote {
    val bodies = mapOf(
      "github_days" to "[{\"day\":\"2026-10-12\",\"count\":3}]",
      "github_repos" to "[]",
      "github_commit_hours" to "[]",
      "projects" to "[]",
      "project_metrics" to "[]",
      "connector_runs" to "[]",
    )
    return RecordingProjectRemote { table, _ -> SelectResult.Success(bodies.getValue(table)) }
  }
}

private class RecordingProjectRemote(
  var response: suspend (String, String) -> SelectResult,
) {
  val calls = mutableListOf<Pair<String, String>>()

  suspend fun select(table: String, query: String): SelectResult {
    calls += table to query
    return response(table, query)
  }
}

private class FakeRemoteCacheDao : RemoteCacheDao {
  private val rows = MutableStateFlow<Map<String, RemoteCacheEntity>>(emptyMap())

  override suspend fun upsert(entity: RemoteCacheEntity) {
    rows.value = rows.value + (entity.key to entity)
  }

  override suspend fun get(key: String): RemoteCacheEntity? = rows.value[key]

  override fun observe(key: String): Flow<RemoteCacheEntity?> = rows.map { it[key] }

  override suspend fun delete(key: String) {
    rows.value = rows.value - key
  }
}

private class MutableClock(private var value: Instant) : Clock() {
  override fun getZone(): ZoneId = ZoneId.of("UTC")

  override fun withZone(zone: ZoneId): Clock = this

  override fun instant(): Instant = value

  fun advanceSeconds(seconds: Long) {
    value = value.plusSeconds(seconds)
  }
}
