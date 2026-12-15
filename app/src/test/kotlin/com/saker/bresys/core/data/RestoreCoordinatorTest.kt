package com.saker.bresys.core.data

import com.saker.bresys.core.remote.RemoteSource
import com.saker.bresys.core.remote.RestorePageResult
import com.saker.bresys.core.remote.RestoreRow
import com.saker.bresys.core.remote.RestoreTable
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RestoreCoordinatorTest {
  private val now = Instant.parse("2026-10-17T15:00:00Z")
  private val owner = "owner"

  private fun page(id: String) = RestorePageResult.Page(listOf(RestoreRow.Invalid(id, "Contrato inválido")), id)
  private fun emptyPage() = RestorePageResult.Page(emptyList(), null)

  private inner class Fixture(phase: String = RestorePhase.PENDING, cursor: String? = null) {
    val dao = CoordinatorStateDao(RestoreStateEntity(phase = phase, lastId = cursor,
      ownerId = if (phase == RestorePhase.PENDING) null else owner))
    val mutex = Mutex()
    val clock = CoordinatorClock(now)
    val source = CoordinatorSource()
    val applied = mutableListOf<Pair<RestoreTable, String?>>()
    val rows = linkedSetOf<String>()
    val queue = CoordinatorQueue()
    var beforeCommit: suspend () -> Unit = {}
    var afterCommit: suspend () -> Unit = {}
    var onFinalize: suspend () -> Unit = {}
    var finalizations = 0
    var currentOwner = owner

    suspend fun apply(table: RestoreTable, page: RestorePageResult.Page, ownerId: String) {
      check(ownerId == owner)
      // A fronteira fake publica linhas e checkpoint juntos, como applyPage do escritor.
      beforeCommit()
      rows += page.rows.map { it.id }
      dao.saveState(dao.current.copy(lastId = page.lastRemoteId ?: dao.current.lastId))
      applied += table to page.lastRemoteId
      afterCommit()
    }

    fun coordinator() = RestoreCoordinator(
      source = source, applyPage = ::apply, dao = dao, ownerId = { currentOwner },
      clock = clock, mutex = mutex,
      finalizeScheduling = { finalizations++; onFinalize() },
    )
  }

  @Test
  fun networkLossKeepsCommittedCursorAndPhaseForRetry() = runTest {
    val f = Fixture()
    f.source.read = { _, cursor -> if (cursor == null) page("r1") else RestorePageResult.Unavailable(IOException("Sem rede")) }

    assertEquals(RestoreCycleResult.RETRY, f.coordinator().run())

    assertEquals(RestorePhase.REMINDERS, f.dao.current.phase)
    assertEquals("r1", f.dao.current.lastId)
    assertEquals(owner, f.dao.current.ownerId)
    assertEquals(now, f.dao.current.lastAttemptAt)
    assertFalse(f.dao.current.lastError.isNullOrBlank())
    assertEquals(setOf("r1"), f.rows)
    assertEquals(0, f.finalizations)
  }

  @Test
  fun deathBeforeCheckpointRepeatsTheUncommittedPage() = runTest {
    val f = Fixture(RestorePhase.REMINDERS, "r0")
    f.source.read = { _, _ -> page("r1") }
    f.beforeCommit = { throw CoordinatorDeath() }

    expectDeath { f.coordinator().run() }
    assertEquals("r0", f.dao.current.lastId)
    assertEquals(RestorePhase.REMINDERS, f.dao.current.phase)
    assertTrue(f.rows.isEmpty())
    assertTrue(f.applied.isEmpty())

    f.beforeCommit = {}
    f.source.read = { _, cursor -> if (cursor == "r0") page("r1") else emptyPage() }
    assertEquals(RestoreCycleResult.SUCCESS, f.coordinator().run())
    assertEquals(listOf("r0", "r0"), f.source.calls.take(2).map { it.second })
    assertEquals(setOf("r1"), f.rows)
  }

  @Test
  fun deathAfterCheckpointResumesAfterTheCommittedPage() = runTest {
    val f = Fixture(RestorePhase.REMINDERS, "r0")
    f.source.read = { _, _ -> page("r1") }
    f.afterCommit = { throw CoordinatorDeath() }

    expectDeath { f.coordinator().run() }
    assertEquals("r1", f.dao.current.lastId)
    assertEquals(setOf("r1"), f.rows)

    f.afterCommit = {}
    f.source.read = { _, _ -> emptyPage() }
    assertEquals(RestoreCycleResult.SUCCESS, f.coordinator().run())
    assertEquals("r1", f.source.calls[1].second)
    assertEquals(1, f.applied.count { it.second == "r1" })
  }

  @Test
  fun offlineInsertDoesNotReclassifyPendingOrConsumeItsQueue() = runTest {
    val f = Fixture()
    f.rows += "offline"
    val entry = f.queue.add("offline", "payload offline")
    f.source.isConfigured = false

    assertEquals(RestoreCycleResult.NOT_CONFIGURED, f.coordinator().run())
    assertEquals(RestorePhase.PENDING, f.dao.current.phase)
    assertEquals(setOf("offline"), f.rows)
    assertEquals(listOf(entry), f.queue.entries)
    assertEquals(0, f.dao.baseReads)

    f.source.isConfigured = true
    assertEquals(RestoreCycleResult.SUCCESS, f.coordinator().run())
    assertEquals(setOf("offline"), f.rows)
    assertEquals(listOf(entry), f.queue.entries)
    assertEquals(0, f.dao.baseReads)
  }

  @Test
  fun elevenPagesStopAtTenAndTheSecondExecutionFinishes() = runTest {
    val f = Fixture()
    f.source.read = { table, cursor ->
      val number = cursor?.removePrefix("r")?.toInt() ?: 0
      if (table == RestoreTable.REMINDERS && number < 11) page("r${(number + 1).toString().padStart(2, '0')}") else emptyPage()
    }

    assertEquals(RestoreCycleResult.RETRY, f.coordinator().run())
    assertEquals(10, f.source.calls.size)
    assertEquals("r10", f.dao.current.lastId)
    assertEquals(RestorePhase.REMINDERS, f.dao.current.phase)
    assertEquals(0, f.finalizations)

    assertEquals(RestoreCycleResult.SUCCESS, f.coordinator().run())
    assertEquals("r10", f.source.calls[10].second)
    assertEquals(11, f.rows.size)
    assertEquals(RestorePhase.COMPLETE, f.dao.current.phase)
    assertEquals(1, f.finalizations)
  }

  @Test
  fun twoMinuteBudgetIsCheckedBetweenPages() = runTest {
    val f = Fixture()
    f.source.read = { _, _ -> f.clock.time = now.plusSeconds(120); page("r1") }

    assertEquals(RestoreCycleResult.RETRY, f.coordinator().run())
    assertEquals(1, f.source.calls.size)
    assertEquals("r1", f.dao.current.lastId)
    assertEquals(0, f.finalizations)
  }

  @Test
  fun simultaneousRequestsShareOneCycleAndOneFinalization() = runTest {
    val f = Fixture()
    val entered = CompletableDeferred<Unit>()
    val release = CompletableDeferred<Unit>()
    f.source.read = { _, _ -> entered.complete(Unit); release.await(); emptyPage() }
    val coordinator = f.coordinator()
    val first = async { coordinator.run(manual = true) }
    entered.await()
    val second = async { coordinator.run(manual = true) }
    runCurrent()
    assertEquals(1, f.source.calls.size)
    assertFalse(second.isCompleted)

    release.complete(Unit)
    assertEquals(RestoreCycleResult.SUCCESS, first.await())
    assertEquals(RestoreCycleResult.SUCCESS, second.await())
    assertEquals(5, f.source.calls.size)
    assertEquals(1, f.finalizations)
  }

  @Test
  fun cancellationPropagatesUnchangedAndDoesNotAdvanceCheckpoint() = runTest {
    val f = Fixture(RestorePhase.EVENTS, "e0")
    val cancelled = CancellationException("Cancelado")
    f.source.read = { _, _ -> throw cancelled }

    try {
      f.coordinator().run()
      fail("Cancelamento foi consumido")
    } catch (actual: CancellationException) {
      assertSame(cancelled, actual)
    }
    assertEquals(RestorePhase.EVENTS, f.dao.current.phase)
    assertEquals("e0", f.dao.current.lastId)
    assertTrue(f.applied.isEmpty())
    assertFalse(f.mutex.isLocked)
    assertEquals(0, f.finalizations)
  }

  @Test
  fun cancellationBeforeWriterCommitDoesNotAdvanceCheckpoint() = runTest {
    val f = Fixture(RestorePhase.EVENTS, "e0")
    val cancelled = CancellationException("Cancelado antes do commit")
    f.source.read = { _, _ -> page("e1") }
    f.beforeCommit = { throw cancelled }

    try {
      f.coordinator().run()
      fail("Cancelamento foi consumido")
    } catch (actual: CancellationException) {
      assertSame(cancelled, actual)
    }
    assertEquals("e0", f.dao.current.lastId)
    assertEquals(RestorePhase.EVENTS, f.dao.current.phase)
    assertTrue(f.rows.isEmpty())
    assertFalse(f.mutex.isLocked)
  }

  @Test
  fun periodicUploadWaitsBeforeReadingTheQueueAndNeverPushesSupersededPayload() = runTest {
    assertUploadWaitsForRestore()
  }

  @Test
  fun manualUploadWaitsBeforeReadingTheQueueAndNeverPushesSupersededPayload() = runTest {
    assertUploadWaitsForRestore()
  }

  private suspend fun assertUploadWaitsForRestore() = kotlinx.coroutines.coroutineScope {
    val f = Fixture()
    f.queue.add("old", "payload superado")
    val current = f.queue.add("current", "payload atual")
    val entered = CompletableDeferred<Unit>()
    val release = CompletableDeferred<Unit>()
    val committing = CompletableDeferred<Unit>()
    val commitRelease = CompletableDeferred<Unit>()
    f.source.read = { table, cursor ->
      assertTrue(f.mutex.isLocked)
      entered.complete(Unit)
      release.await()
      if (table == RestoreTable.REMINDERS && cursor == null) page("r1") else emptyPage()
    }
    f.beforeCommit = {
      committing.complete(Unit)
      commitRelease.await()
      f.queue.entries.replaceAll { if (it.entityId == "old") it.copy(state = SyncState.SUPERSEDED) else it }
    }
    val restore = async { f.coordinator().run() }
    entered.await()
    val sent = mutableListOf<SyncEntry>()
    val sink = object : RemoteSink {
      override val isConfigured = true
      override suspend fun push(entries: List<SyncEntry>): PushOutcome {
        assertTrue(f.mutex.isLocked)
        sent += entries
        return PushOutcome(accepted = entries.map { it.id })
      }
    }
    f.queue.beforeRead = { assertTrue(f.mutex.isLocked) }
    val upload = async { upload(f, sink) }
    kotlinx.coroutines.yield()
    assertEquals(0, f.queue.reads)
    assertTrue(sent.isEmpty())
    assertFalse(upload.isCompleted)

    release.complete(Unit)
    committing.await()
    kotlinx.coroutines.yield()
    assertEquals(0, f.queue.reads)
    assertFalse(upload.isCompleted)
    commitRelease.complete(Unit)
    assertEquals(RestoreCycleResult.SUCCESS, restore.await())
    assertEquals(SyncCycleResult.SUCCESS, upload.await())
    assertEquals(listOf(current), sent)
    assertEquals(SyncState.SUPERSEDED, f.queue.entries.first().state)
  }

  @Test
  fun alreadyCapturedUploadFinishesBeforeRestoreCanSupersedeIt() = runTest {
    val f = Fixture()
    val entry = f.queue.add("old", "payload capturado")
    val captured = CompletableDeferred<Unit>()
    val release = CompletableDeferred<Unit>()
    val applyingResult = CompletableDeferred<Unit>()
    val resultRelease = CompletableDeferred<Unit>()
    f.queue.beforeMarkSynced = { applyingResult.complete(Unit); resultRelease.await() }
    var sent = emptyList<SyncEntry>()
    val sink = object : RemoteSink {
      override val isConfigured = true
      override suspend fun push(entries: List<SyncEntry>): PushOutcome {
        captured.complete(Unit)
        release.await()
        sent = entries
        return PushOutcome(accepted = entries.map { it.id })
      }
    }
    val upload = async { upload(f, sink) }
    captured.await()
    val restore = async { f.coordinator().run() }
    runCurrent()
    assertTrue(f.source.calls.isEmpty())
    assertTrue(f.applied.isEmpty())
    assertFalse(restore.isCompleted)

    release.complete(Unit)
    applyingResult.await()
    runCurrent()
    assertTrue(f.source.calls.isEmpty())
    assertFalse(restore.isCompleted)
    resultRelease.complete(Unit)
    assertEquals(SyncCycleResult.SUCCESS, upload.await())
    assertEquals(RestoreCycleResult.SUCCESS, restore.await())
    assertEquals(listOf(entry), sent)
  }

  private suspend fun upload(f: Fixture, sink: RemoteSink) = runSyncCycle(
    f.mutex, f.queue, sink, f.clock, {}, {}, {},
  )

  @Test
  fun unconfiguredSourceKeepsPendingAndExposesConfigurationStateWithoutFailure() = runTest {
    val f = Fixture()
    f.source.isConfigured = false

    assertEquals(RestoreCycleResult.NOT_CONFIGURED, f.coordinator().run())

    assertEquals(RestorePhase.PENDING, f.dao.current.phase)
    assertEquals("Restauração não configurada", f.dao.current.lastError)
    assertNull(f.dao.current.lastSuccessAt)
    assertTrue(f.source.calls.isEmpty())
    assertEquals(0, f.finalizations)
  }

  @Test
  fun unconfiguredRestoreDoesNotBlockTheUploadCycle() = runTest {
    val f = Fixture()
    f.source.isConfigured = false
    val entry = f.queue.add("offline", "payload offline")
    assertEquals(RestoreCycleResult.NOT_CONFIGURED, f.coordinator().run())
    val sink = object : RemoteSink {
      override val isConfigured = true
      override suspend fun push(entries: List<SyncEntry>): PushOutcome {
        assertEquals(listOf(entry), entries)
        return PushOutcome(accepted = entries.map { it.id })
      }
    }

    assertEquals(SyncCycleResult.SUCCESS, upload(f, sink))
    assertEquals(SyncState.SYNCED, f.queue.entries.single().state)
    assertEquals(RestorePhase.PENDING, f.dao.current.phase)
  }

  @Test
  fun unauthorizedAfterReaderRefreshStopsWithoutRetryLoop() = runTest {
    val f = Fixture(RestorePhase.EVENTS, "e0")
    f.source.read = { _, _ -> RestorePageResult.Unauthorized }

    assertEquals(RestoreCycleResult.FAILURE, f.coordinator().run())

    assertEquals(1, f.source.calls.size)
    assertEquals(RestorePhase.FAILED, f.dao.current.phase)
    assertEquals(RestorePhase.EVENTS, f.dao.current.resumePhase)
    assertEquals("e0", f.dao.current.resumeId)
    assertFalse(f.dao.current.lastError.isNullOrBlank())
    assertEquals(0, f.finalizations)
  }

  @Test
  fun differentOwnerStopsBeforeReadingOrApplyingWithExplicitError() = runTest {
    val f = Fixture(RestorePhase.EVENTS, "e0")
    f.currentOwner = "other-owner"

    assertEquals(RestoreCycleResult.FAILURE, f.coordinator().run())

    assertEquals(RestorePhase.FAILED, f.dao.current.phase)
    assertTrue(f.dao.current.lastError.orEmpty().contains("dono", ignoreCase = true))
    assertEquals(owner, f.dao.current.ownerId)
    assertEquals("e0", f.dao.current.resumeId)
    assertTrue(f.source.calls.isEmpty())
    assertTrue(f.applied.isEmpty())
  }

  @Test
  fun rejectedContractPreservesResumePointAndRequiresManualRetry() = runTest {
    val f = Fixture(RestorePhase.EVENTS, "e0")
    f.source.read = { _, _ -> RestorePageResult.Rejected(400, "Coluna ausente") }
    assertEquals(RestoreCycleResult.FAILURE, f.coordinator().run())
    assertEquals(RestorePhase.EVENTS, f.dao.current.resumePhase)
    assertEquals("e0", f.dao.current.resumeId)
    assertFalse(f.dao.current.lastError.isNullOrBlank())

    f.source.read = { _, _ -> emptyPage() }
    assertEquals(RestoreCycleResult.SUCCESS, f.coordinator().run(manual = true))
    assertEquals(RestoreTable.EVENTS to "e0", f.source.calls[1])
    assertEquals(RestorePhase.COMPLETE, f.dao.current.phase)
  }

  @Test
  fun unresolvedIssuesProducePartialAndPreserveLastSuccessAfterScheduling() = runTest {
    val f = Fixture()
    val previousSuccess = now.minusSeconds(86_400)
    f.dao.current = f.dao.current.copy(lastSuccessAt = previousSuccess)
    f.dao.issues += RestoreIssueEntity("events", "bad", reason = "Colisão", seenAt = now)
    f.onFinalize = {
      assertEquals(RestorePhase.SCHEDULING, f.dao.current.phase)
      assertEquals(previousSuccess, f.dao.current.lastSuccessAt)
    }

    assertEquals(RestoreCycleResult.SUCCESS, f.coordinator().run())

    assertEquals(RestorePhase.PARTIAL, f.dao.current.phase)
    assertEquals(previousSuccess, f.dao.current.lastSuccessAt)
    assertEquals(1, f.dao.issues.size)
    assertEquals(1, f.finalizations)
  }

  @Test
  fun emptyRemoteCompletesWithZeroRowsAndRequiredTableOrder() = runTest {
    val f = Fixture()

    assertEquals(RestoreCycleResult.SUCCESS, f.coordinator().run())

    assertEquals(listOf(RestoreTable.REMINDERS, RestoreTable.EVENTS, RestoreTable.REMINDER_LOGS, RestoreTable.ITEMS,
      RestoreTable.RULES), f.source.calls.map { it.first })
    assertTrue(f.source.calls.all { it.second == null })
    assertTrue(f.rows.isEmpty())
    assertEquals(RestorePhase.COMPLETE, f.dao.current.phase)
    assertEquals(now, f.dao.current.lastSuccessAt)
    assertEquals(1, f.finalizations)
  }

  @Test
  fun lastTablePersistsSchedulingAndWaitsForFinalizationBeforeComplete() = runTest {
    val f = Fixture(RestorePhase.RULES, "rule-last")
    val entered = CompletableDeferred<Unit>()
    val release = CompletableDeferred<Unit>()
    f.onFinalize = {
      assertEquals(RestorePhase.SCHEDULING, f.dao.current.phase)
      assertNull(f.dao.current.lastSuccessAt)
      entered.complete(Unit)
      release.await()
    }
    val work = async { f.coordinator().run() }
    entered.await()
    assertEquals(RestorePhase.SCHEDULING, f.dao.current.phase)
    assertFalse(work.isCompleted)
    release.complete(Unit)

    assertEquals(RestoreCycleResult.SUCCESS, work.await())
    assertEquals(RestorePhase.COMPLETE, f.dao.current.phase)
    assertEquals(now, f.dao.current.lastSuccessAt)
  }

  @Test
  fun deathDuringSchedulingReplaysFinalizationWithoutReadingTablesAgain() = runTest {
    val f = Fixture(RestorePhase.RULES)
    f.onFinalize = { throw CoordinatorDeath() }

    expectDeath { f.coordinator().run() }
    assertEquals(RestorePhase.SCHEDULING, f.dao.current.phase)
    assertNull(f.dao.current.lastSuccessAt)
    val calls = f.source.calls.toList()

    f.onFinalize = {}
    assertEquals(RestoreCycleResult.SUCCESS, f.coordinator().run())
    assertEquals(calls, f.source.calls)
    assertEquals(2, f.finalizations)
    assertEquals(RestorePhase.COMPLETE, f.dao.current.phase)
  }

  @Test
  fun deathAfterFinalizationBeforeFinalMarkRepeatsSchedulingSafely() = runTest {
    val f = Fixture(RestorePhase.SCHEDULING)
    f.dao.beforeSave = { if (it.phase == RestorePhase.COMPLETE) throw CoordinatorDeath() }

    expectDeath { f.coordinator().run() }
    assertEquals(RestorePhase.SCHEDULING, f.dao.current.phase)
    assertNull(f.dao.current.lastSuccessAt)
    assertEquals(1, f.finalizations)
    assertTrue(f.source.calls.isEmpty())

    f.dao.beforeSave = {}
    assertEquals(RestoreCycleResult.SUCCESS, f.coordinator().run())
    assertEquals(2, f.finalizations)
    assertEquals(RestorePhase.COMPLETE, f.dao.current.phase)
    assertTrue(f.source.calls.isEmpty())
  }

  @Test
  fun eachTableIsExhaustedBeforeReadingTheNextAndItsCursorStartsEmpty() = runTest {
    val f = Fixture()
    f.source.read = { table, cursor -> if (cursor == null) page("${table.wire}-1") else emptyPage() }

    assertEquals(RestoreCycleResult.SUCCESS, f.coordinator().run())

    assertEquals(listOf(
      RestoreTable.REMINDERS to null, RestoreTable.REMINDERS to "reminders-1",
      RestoreTable.EVENTS to null, RestoreTable.EVENTS to "events-1",
      RestoreTable.REMINDER_LOGS to null, RestoreTable.REMINDER_LOGS to "reminder_logs-1",
      RestoreTable.ITEMS to null, RestoreTable.ITEMS to "items-1",
      RestoreTable.RULES to null, RestoreTable.RULES to "rules-1",
    ), f.source.calls)
    assertEquals(setOf("reminders-1", "events-1", "reminder_logs-1", "items-1", "rules-1"), f.rows)
    assertEquals(1, f.finalizations)
  }

  @Test
  fun manualRequestAfterCompletionStartsFullScanAndKeepsOldIssuesUntilReconciled() = runTest {
    val f = Fixture(RestorePhase.COMPLETE, "old-cursor")
    val issue = RestoreIssueEntity("events", "bad", reason = "Colisão", seenAt = now)
    f.dao.issues += issue
    f.source.read = { _, _ -> assertEquals(listOf(issue), f.dao.issues); emptyPage() }

    assertEquals(RestoreCycleResult.SUCCESS, f.coordinator().run(manual = true))
    assertEquals(RestoreTable.REMINDERS to null, f.source.calls.first())
    assertEquals(RestorePhase.PARTIAL, f.dao.current.phase)
  }

  private suspend fun expectDeath(block: suspend () -> Unit) {
    try {
      block()
      fail("A morte simulada foi consumida")
    } catch (_: CoordinatorDeath) {
      Unit
    }
  }
}

private class CoordinatorDeath : Error("Morte simulada")

private class CoordinatorSource : RemoteSource {
  override var isConfigured = true
  val calls = mutableListOf<Pair<RestoreTable, String?>>()
  var read: suspend (RestoreTable, String?) -> RestorePageResult = { _, _ -> RestorePageResult.Page(emptyList(), null) }
  override suspend fun readPage(table: RestoreTable, afterId: String?, ownerId: String): RestorePageResult {
    check(ownerId == "owner")
    calls += table to afterId
    return read(table, afterId)
  }
}

private class CoordinatorClock(var time: Instant) : Clock() {
  override fun getZone(): ZoneId = ZoneOffset.UTC
  override fun withZone(zone: ZoneId): Clock = Clock.fixed(time, zone)
  override fun instant(): Instant = time
}

private class CoordinatorQueue : SyncQueue {
  val entries = mutableListOf<SyncEntry>()
  var reads = 0
  var beforeRead: () -> Unit = {}
  var beforeMarkSynced: suspend () -> Unit = {}
  fun add(id: String, payload: String): SyncEntry = SyncEntry(
    entries.size.toLong() + 1, "events", id, SyncOperation.UPDATE, payload, SyncState.PENDING,
    0, null, Instant.EPOCH,
  ).also { entries += it }
  override suspend fun pending(limit: Int): List<SyncEntry> {
    beforeRead()
    reads++
    return entries.filter { it.state == SyncState.PENDING }.take(limit)
  }
  override suspend fun enqueue(entity: String, entityId: String, operation: SyncOperation, payload: String) {
    error("Restauração não enfileira escrita")
  }
  override suspend fun markSynced(ids: List<Long>) {
    beforeMarkSynced()
    entries.replaceAll { if (it.id in ids) it.copy(state = SyncState.SYNCED) else it }
  }
  override suspend fun markFailed(id: Long, error: String) = Unit
  override suspend fun markConflict(id: Long, error: String) = Unit
  override suspend fun requeueConflicts(): Int = 0
  override fun observePendingCount(): Flow<Int> = flowOf(entries.count { it.state == SyncState.PENDING })
  override fun observeConflictCount(): Flow<Int> = flowOf(0)
}

private class CoordinatorStateDao(var current: RestoreStateEntity) : RestoreDao {
  val issues = mutableListOf<RestoreIssueEntity>()
  var baseReads = 0
  var beforeSave: (RestoreStateEntity) -> Unit = {}
  override suspend fun state(): RestoreStateEntity = current
  override suspend fun saveState(state: RestoreStateEntity) { beforeSave(state); current = state }
  override suspend fun insertInitialState(state: RestoreStateEntity): Unit = error("Estado já criado")
  override fun observeState(): Flow<RestoreStateEntity?> = flowOf(current)
  override fun observeIssues(): Flow<List<RestoreIssueEntity>> = flowOf(issues)
  override fun observeIssueCount(): Flow<Int> = flowOf(issues.size)
  override suspend fun baseContents(): RestoreBaseContents {
    baseReads++
    return RestoreBaseContents(events = 1, syncQueue = 1)
  }
  override suspend fun saveIssue(issue: RestoreIssueEntity) { issues += issue }
  override suspend fun removeIssue(entity: String, remoteId: String) {
    issues.removeAll { it.entity == entity && it.remoteId == remoteId }
  }
  override suspend fun eventById(id: String): EventEntity? = error("Escritor injetado")
  override suspend fun eventByDedupe(key: String): EventEntity? = error("Escritor injetado")
  override suspend fun reminderById(id: String): ReminderEntity? = error("Escritor injetado")
  override suspend fun logById(id: String): ReminderLogEntity? = error("Escritor injetado")
  override suspend fun logBySlot(reminderId: String, at: Instant): ReminderLogEntity? = error("Escritor injetado")
  override suspend fun insertEvent(row: EventEntity): Unit = error("Escritor injetado")
  override suspend fun updateEvent(row: EventEntity): Unit = error("Escritor injetado")
  override suspend fun insertReminder(row: ReminderEntity): Unit = error("Escritor injetado")
  override suspend fun updateReminder(row: ReminderEntity): Unit = error("Escritor injetado")
  override suspend fun insertLog(row: ReminderLogEntity): Unit = error("Escritor injetado")
  override suspend fun updateLog(row: ReminderLogEntity): Unit = error("Escritor injetado")
  override suspend fun itemById(id: String): ItemEntity? = error("Escritor injetado")
  override suspend fun insertItem(row: ItemEntity): Unit = error("Escritor injetado")
  override suspend fun updateItem(row: ItemEntity): Unit = error("Escritor injetado")
  override suspend fun ruleById(id: String): RuleEntity? = error("Escritor injetado")
  override suspend fun insertRule(row: RuleEntity): Unit = error("Escritor injetado")
  override suspend fun updateRule(row: RuleEntity): Unit = error("Escritor injetado")
}
