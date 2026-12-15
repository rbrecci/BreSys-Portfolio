package com.saker.bresys.core.data

import com.saker.bresys.core.remote.SelectResult
import com.saker.bresys.core.finance.projectCategoryOverrides
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FinanceRepositoryTest {
  @Test
  fun emptyAccountsKeepTheConnectorStatusAvailable() = runTest {
    val repository = RoomFinanceRepository(FinanceFakeCache(), { table, _ ->
      SelectResult.Success(when (table) {
        "pluggy_items" -> """[{"id":"i","institution":"Nu","status":"WAITING_USER_INPUT","error":"Renovar acesso","last_synced_at":null}]"""
        else -> "[]"
      })
    }, Clock.fixed(Instant.parse("2026-10-13T12:00:00Z"), APP_ZONE))

    repository.refresh()

    val dashboard = (repository.observe().first() as FinanceRepositoryState.Cached).dashboard
    assertTrue(dashboard.accounts.isEmpty())
    assertEquals("WAITING_USER_INPUT", dashboard.items.single().status)
  }

  @Test
  fun usesLocalMonthBoundariesInUtcAndPreservesPluggyCategory() = runTest {
    val calls = mutableListOf<Pair<String, String>>()
    val repository = RoomFinanceRepository(FinanceFakeCache(), { table, query ->
      calls += table to query
      SelectResult.Success(when (table) {
        "accounts" -> """[{"id":"a","name":"Nubank","type":"checking","balance_cents":1234,"credit_limit_cents":null,"due_day":null}]"""
        "transactions" -> if (query.contains("gte.2026-09-01T03:00:00Z")) "[]" else
          """[{"id":"t","account_id":"a","occurred_at":"2026-10-01T03:00:00+00:00","amount_cents":-100,"description":"Compra","merchant":null,"category_id":null,"pluggy_category":"Food","pending":false}]"""
        else -> "[]"
      })
    }, Clock.fixed(Instant.parse("2026-10-13T12:00:00Z"), APP_ZONE))

    repository.refresh()

    val columns = "select=id,account_id,occurred_at,amount_cents,description,merchant,category_id,pluggy_category,pending,category_source,essential,recurring"
    assertEquals(
      listOf(
        "$columns&occurred_at=gte.2026-10-01T03:00:00Z&occurred_at=lt.2026-11-01T03:00:00Z&order=occurred_at.desc",
        "$columns&occurred_at=gte.2026-09-01T03:00:00Z&occurred_at=lt.2026-10-01T03:00:00Z&order=occurred_at.desc",
      ),
      calls.filter { it.first == "transactions" }.map { it.second },
    )
    assertEquals("select=id,name,type,balance_cents,credit_limit_cents,due_day,close_day&order=name.asc", calls.single { it.first == "accounts" }.second)
    assertEquals("Food", (repository.observe().first() as FinanceRepositoryState.Cached).dashboard.transactions.single().pluggyCategory)
  }

  @Test
  fun `mes anterior vai para previousMonth sem entrar em transactions e sobrevive a releitura sem rede`() = runTest {
    val now = Instant.parse("2026-10-13T12:00:00Z")
    val cache = FinanceFakeCache()
    val repository = RoomFinanceRepository(cache, { table, query ->
      SelectResult.Success(when (table) {
        "accounts" -> """[{"id":"a","name":"Cartao","type":"credit_card","balance_cents":null,"credit_limit_cents":null,"due_day":5,"close_day":28}]"""
        "transactions" ->
          if (query.contains("gte.2026-09-01T03:00:00Z")) """[{"id":"p","account_id":"a","occurred_at":"2026-09-20T15:00:00+00:00","amount_cents":-4000,"description":"Streaming","merchant":null,"category_id":null,"pluggy_category":null,"pending":false,"recurring":true}]"""
          else "[$oldTransaction]"
        else -> "[]"
      })
    }, Clock.fixed(now, APP_ZONE))

    assertTrue(repository.refresh() is FinanceRefreshResult.Refreshed)

    val reopened = RoomFinanceRepository(cache, { _, _ -> error("Sem rede") }, Clock.fixed(now, APP_ZONE))
    val dashboard = (reopened.observe().first() as FinanceRepositoryState.Cached).dashboard
    assertEquals(listOf("t"), dashboard.transactions.map { it.id })
    assertEquals(false, dashboard.transactions.single().recurring)
    assertEquals(listOf("p"), dashboard.previousMonth.map { it.id })
    assertEquals(true, dashboard.previousMonth.single().recurring)
    assertEquals(28, dashboard.accounts.single().closeDay)
    assertEquals(5, dashboard.accounts.single().dueDay)
    assertEquals(true, dashboard.previousMonthKnown)
    assertTrue(cache.get("finance-dashboard-2026-10")!!.json.contains("\"version\":2"))
  }

  @Test
  fun `snapshot antigo le com padroes e vence apesar de recente`() = runTest {
    val now = Instant.parse("2026-10-13T12:00:00Z")
    val cache = FinanceFakeCache()
    cache.upsert(RemoteCacheEntity("finance-dashboard-2026-10", """{"accounts":[{"id":"a","name":"Conta","type":"credit_card","balance_cents":null,"credit_limit_cents":null,"due_day":5}],"transactions":[$oldTransaction],"categories":[],"items":[],"lastConnectorRun":null}""", now))
    var selects = 0
    val repository = RoomFinanceRepository(cache, { _, _ -> selects++; SelectResult.Success("[]") }, Clock.fixed(now, APP_ZONE))

    val dashboard = (repository.observe().first() as FinanceRepositoryState.Cached).dashboard
    assertNull(dashboard.accounts.single().closeDay)
    assertEquals(false, dashboard.transactions.single().recurring)
    assertTrue(dashboard.previousMonth.isEmpty())
    assertEquals(false, dashboard.previousMonthKnown)
    assertTrue(repository.refresh() is FinanceRefreshResult.Refreshed)
    assertTrue(selects > 0)
    assertTrue(repository.refresh() is FinanceRefreshResult.CacheStillValid)
    val refreshed = (repository.observe().first() as FinanceRepositoryState.Cached).dashboard
    assertTrue(refreshed.previousMonth.isEmpty())
    assertEquals(true, refreshed.previousMonthKnown)
  }

  @Test
  fun `snapshot de versao 1 nao conhece o mes anterior mesmo com a lista presente`() = runTest {
    val now = Instant.parse("2026-10-13T12:00:00Z")
    val cache = FinanceFakeCache()
    cache.upsert(RemoteCacheEntity("finance-dashboard-2026-10", """{"version":1,"accounts":[],"transactions":[],"previousMonth":[],"categories":[],"items":[],"lastConnectorRun":null}""", now))
    val repository = RoomFinanceRepository(cache, { _, _ -> error("Sem rede") }, Clock.fixed(now, APP_ZONE))

    assertEquals(false, (repository.observe().first() as FinanceRepositoryState.Cached).dashboard.previousMonthKnown)
  }

  @Test
  fun `snapshot de versao 1 recente vence e o gravado na versao atual basta`() = runTest {
    val now = Instant.parse("2026-10-13T12:00:00Z")
    val cache = FinanceFakeCache()
    cache.upsert(RemoteCacheEntity("finance-dashboard-2026-10", """{"version":1,"accounts":[],"transactions":[],"previousMonth":[],"categories":[],"items":[],"lastConnectorRun":null}""", now))
    var selects = 0
    val repository = RoomFinanceRepository(cache, { _, _ -> selects++; SelectResult.Success("[]") }, Clock.fixed(now, APP_ZONE))

    assertTrue(repository.refresh() is FinanceRefreshResult.Refreshed)
    val afterRefresh = selects
    assertTrue(repository.refresh() is FinanceRefreshResult.CacheStillValid)
    assertEquals(afterRefresh, selects)
  }

  @Test
  fun `falha no select do mes anterior falha o refresh inteiro e conserva o snapshot anterior`() = runTest {
    val now = Instant.parse("2026-10-13T12:00:00Z")
    val cache = FinanceFakeCache()
    var fail = false
    val repository = RoomFinanceRepository(cache, { table, query ->
      if (fail && table == "transactions" && query.contains("gte.2026-09-01T03:00:00Z")) SelectResult.Unavailable(IllegalStateException("offline"))
      else SelectResult.Success(if (table == "accounts") """[{"id":"a","name":${if (fail) "\"Nova\"" else "\"Conta\""},"type":"checking","balance_cents":null,"credit_limit_cents":null,"due_day":null}]""" else "[]")
    }, Clock.fixed(now, APP_ZONE))
    repository.refresh()
    fail = true

    val result = repository.refresh(force = true)

    assertTrue(result is FinanceRefreshResult.Failed)
    assertEquals(now, (result as FinanceRefreshResult.Failed).cachedAt)
    assertEquals("Conta", (repository.observe().first() as FinanceRepositoryState.Cached).dashboard.accounts.single().name)
  }

  @Test
  fun `JSON antigo sem autoria e essencialidade continua legivel com defaults nulos`() = runTest {
    val now = Instant.parse("2026-10-13T12:00:00Z")
    val cache = FinanceFakeCache()
    cache.upsert(RemoteCacheEntity("finance-dashboard-2026-10", """{"accounts":[],"transactions":[$oldTransaction],"categories":[],"items":[],"lastConnectorRun":null}""", now))
    val repository = RoomFinanceRepository(cache, { _, _ -> error("Sem rede") }, Clock.fixed(now, APP_ZONE))
    val cached = repository.observe().first() as FinanceRepositoryState.Cached

    assertEquals(now, cached.fetchedAt)
    assertEquals("t", cached.dashboard.transactions.single().id)
    assertEquals("remote", cached.dashboard.transactions.single().categoryId)
    assertNull(cached.dashboard.transactions.single().categorySource)
    assertNull(cached.dashboard.transactions.single().essential)
    val result = repository.refresh()
    assertTrue(result is FinanceRefreshResult.Failed)
    assertEquals(now, (result as FinanceRefreshResult.Failed).cachedAt)
  }

  @Test
  fun `GET persiste origem e essential false no cache e releitura sem rede`() = runTest {
    val now = Instant.parse("2026-10-13T12:00:00Z")
    val cache = FinanceFakeCache()
    val updated = oldTransaction.dropLast(1) + ",\"category_source\":\"manual\",\"essential\":false}"
    val repository = RoomFinanceRepository(cache, { table, _ ->
      SelectResult.Success(if (table == "transactions") "[$updated]" else "[]")
    }, Clock.fixed(now, APP_ZONE))
    assertTrue(repository.refresh() is FinanceRefreshResult.Refreshed)
    val reopened = RoomFinanceRepository(cache, { _, _ -> error("Sem rede") }, Clock.fixed(now, APP_ZONE))
    val row = (reopened.observe().first() as FinanceRepositoryState.Cached).dashboard.transactions.single()
    assertEquals("manual", row.categorySource)
    assertEquals(false, row.essential)
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun `GET iniciado antes do aceite conserva override enviado e cache bruto remoto`() = runTest {
    val now = Instant.parse("2026-10-13T12:00:00Z")
    val started = CompletableDeferred<Unit>()
    val release = CompletableDeferred<Unit>()
    val cache = FinanceFakeCache()
    val repository = RoomFinanceRepository(cache, { table, _ ->
      if (table == "transactions") { started.complete(Unit); release.await() }
      SelectResult.Success(if (table == "transactions") "[$oldTransaction]" else "[]")
    }, Clock.fixed(now, APP_ZONE))
    val refresh = async { repository.refresh() }
    runCurrent()
    assertTrue(started.isCompleted)
    val choices = listOf(TransactionCategoryOverrideWithSync(
      TransactionCategoryOverrideEntity("t", "local", "transferencia", "Transferência", false, 42, now), "SYNCED", null,
    ))
    release.complete(Unit)
    assertTrue(refresh.await() is FinanceRefreshResult.Refreshed)

    val raw = repository.observe().first() as FinanceRepositoryState.Cached
    val projected = projectCategoryOverrides(raw, choices).state as FinanceRepositoryState.Cached
    assertEquals("local", projected.dashboard.transactions.single().categoryId)
    assertEquals("remote", raw.dashboard.transactions.single().categoryId)
    assertEquals(now, projected.fetchedAt)
    assertTrue(cache.get("finance-dashboard-2026-10")!!.json.contains("remote"))
    assertTrue(!cache.get("finance-dashboard-2026-10")!!.json.contains("local"))
  }

  private val oldTransaction = """{"id":"t","account_id":"a","occurred_at":"2026-10-01T03:00:00+00:00","amount_cents":-100,"description":"Compra","merchant":null,"category_id":"remote","pluggy_category":"Food","pending":false}"""

  @Test
  fun partialFailureKeepsLastCompleteSnapshot() = runTest {
    val cache = FinanceFakeCache()
    var fail = false
    val repository = RoomFinanceRepository(cache, { table, _ ->
      if (fail && table == "categories") SelectResult.Unavailable(IllegalStateException("offline"))
      else SelectResult.Success(if (table == "accounts") """[{"id":"a","name":"Conta","type":"checking","balance_cents":null,"credit_limit_cents":null,"due_day":null}]""" else "[]")
    }, Clock.fixed(Instant.parse("2026-10-13T12:00:00Z"), APP_ZONE))
    repository.refresh()
    fail = true

    val result = repository.refresh(force = true)

    assertTrue(result is FinanceRefreshResult.Failed)
    assertEquals(Instant.parse("2026-10-13T12:00:00Z"), (result as FinanceRefreshResult.Failed).cachedAt)
    assertEquals("Conta", (repository.observe().first() as FinanceRepositoryState.Cached).dashboard.accounts.single().name)
  }

  @Test
  fun newMonthDoesNotShowPreviousMonthCache() = runTest {
    val clock = FinanceClock(Instant.parse("2026-10-31T23:00:00Z"))
    val cache = FinanceFakeCache()
    val repository = RoomFinanceRepository(cache, { table, _ ->
      SelectResult.Success(if (table == "accounts") """[{"id":"a","name":"Conta","type":"checking","balance_cents":null,"credit_limit_cents":null,"due_day":null}]""" else "[]")
    }, clock)
    repository.refresh()
    clock.now = Instant.parse("2026-11-01T03:00:00Z")

    assertEquals(FinanceRepositoryState.Empty, repository.observe().first())
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun activeObserverMovesToNewMonth() = runTest {
    val clock = FinanceClock(Instant.parse("2026-11-01T02:59:59Z"))
    val repository = RoomFinanceRepository(FinanceFakeCache(), { table, _ ->
      SelectResult.Success(if (table == "accounts") """[{"id":"a","name":"Conta","type":"checking","balance_cents":null,"credit_limit_cents":null,"due_day":null}]""" else "[]")
    }, clock)
    repository.refresh()
    val states = mutableListOf<FinanceRepositoryState>()
    backgroundScope.launch { repository.observe().collect { states += it } }
    runCurrent()
    clock.now = Instant.parse("2026-11-01T03:00:00Z")

    advanceTimeBy(1_000)
    runCurrent()

    assertTrue(states.first() is FinanceRepositoryState.Cached)
    assertEquals(FinanceRepositoryState.Empty, states.last())
  }
}

private class FinanceFakeCache : RemoteCacheDao {
  private val rows = MutableStateFlow<Map<String, RemoteCacheEntity>>(emptyMap())
  override suspend fun upsert(entity: RemoteCacheEntity) { rows.value = rows.value + (entity.key to entity) }
  override suspend fun get(key: String): RemoteCacheEntity? = rows.value[key]
  override fun observe(key: String): Flow<RemoteCacheEntity?> = rows.map { it[key] }
  override suspend fun delete(key: String) { rows.value = rows.value - key }
}

private class FinanceClock(var now: Instant) : Clock() {
  override fun getZone(): ZoneId = APP_ZONE
  override fun withZone(zone: ZoneId): Clock = this
  override fun instant(): Instant = now
}
