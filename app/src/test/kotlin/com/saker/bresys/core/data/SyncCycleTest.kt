package com.saker.bresys.core.data

import com.saker.bresys.feature.FakeSyncQueue
import java.io.IOException
import java.time.Clock
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SyncCycleTest {
  private val now = Instant.parse("2026-10-15T12:00:00Z")
  private val clock = Clock.fixed(now, APP_ZONE)

  @Test
  fun `segundo ciclo espera A marcar e so entao le B sem inverter envios`() = runTest {
    val queue = CycleQueue(listOf(entry(1)))
    val sendingA = CompletableDeferred<Unit>()
    val finishA = CompletableDeferred<Unit>()
    val sink = CycleSink { entries ->
      if (entries.single().id == 1L) {
        sendingA.complete(Unit)
        finishA.await()
      }
      PushOutcome(accepted = entries.map { it.id })
    }
    val mutex = Mutex()
    val first = async { cycle(mutex, queue, sink) }
    runCurrent()
    assertTrue(sendingA.isCompleted)
    val second = async { cycle(mutex, queue, sink) }
    runCurrent()
    assertEquals(1, queue.reads)
    assertEquals(listOf(listOf(1L)), sink.sent)

    queue.rows = listOf(entry(2))
    finishA.complete(Unit)
    runCurrent()

    assertEquals(SyncCycleResult.SUCCESS, first.await())
    assertEquals(SyncCycleResult.SUCCESS, second.await())
    assertEquals(listOf(listOf(1L), listOf(2L)), sink.sent)
    assertEquals(listOf(1L, 2L), queue.synced)
    assertEquals(listOf(2L), queue.rows.map { it.id })
    assertEquals(SyncState.SYNCED, queue.rows.single().state)
  }

  @Test
  fun `mutex cobre marcacao e nao apenas envio`() = runTest {
    val queue = CycleQueue(listOf(entry(1)))
    val marking = CompletableDeferred<Unit>()
    val release = CompletableDeferred<Unit>()
    queue.beforeMark = { marking.complete(Unit); release.await() }
    val sink = CycleSink { PushOutcome(accepted = it.map { row -> row.id }) }
    val mutex = Mutex()
    val first = async { cycle(mutex, queue, sink) }
    runCurrent()
    assertTrue(marking.isCompleted)
    val second = async { cycle(mutex, queue, sink) }
    runCurrent()
    assertEquals(1, queue.reads)
    release.complete(Unit)
    first.await()
    second.await()
    assertEquals(2, queue.reads)
    assertEquals(listOf(listOf(1L)), sink.sent)
  }

  @Test
  fun `cancelar A libera mutex e nao marca aceite nem falha de rede`() = runTest {
    val gate = CompletableDeferred<Unit>()
    val queue = CycleQueue(listOf(entry(1)))
    var sends = 0
    val sink = CycleSink {
      sends++
      if (sends == 1) gate.await()
      PushOutcome(accepted = it.map { row -> row.id })
    }
    val mutex = Mutex()
    val first = async { cycle(mutex, queue, sink) }
    runCurrent()
    val second = async { cycle(mutex, queue, sink) }
    runCurrent()
    assertEquals(1, sends)
    first.cancelAndJoin()
    assertEquals(SyncCycleResult.SUCCESS, second.await())
    assertEquals(listOf(1L), queue.synced)
    assertTrue(queue.failures.isEmpty())
    assertFalse(mutex.isLocked)
  }

  @Test
  fun `interrupcao preserva aceite conflito e falha somente nos ids capturados restantes`() = runTest {
    val queue = CycleQueue(listOf(entry(1), entry(2), entry(3)))
    val status = CycleStatus()
    val sink = CycleSink {
      queue.rows = queue.rows + entry(4)
      PushOutcome(listOf(1), listOf(ConflictedEntry(2, "400: recusada")), IOException("offline"))
    }

    assertEquals(SyncCycleResult.INCOMPLETE, cycle(Mutex(), queue, sink, status))

    assertEquals(listOf(1L), queue.synced)
    assertEquals(listOf(2L to "400: recusada"), queue.conflicts)
    assertEquals(listOf(3L to "offline"), queue.failures)
    assertEquals(listOf("offline"), status.failures)
    assertEquals(0, status.clears)
    assertTrue(status.successes.isEmpty())
    assertEquals(listOf("synced", "conflict", "failed"), queue.marks)
  }

  @Test
  fun `sem configuracao nao le fila nao envia nem altera carimbos`() = runTest {
    val queue = CycleQueue(listOf(entry(1)))
    val status = CycleStatus()
    val sink = CycleSink(configured = false) { error("Não deve enviar") }

    assertEquals(SyncCycleResult.SUCCESS, cycle(Mutex(), queue, sink, status))
    assertEquals(0, queue.reads)
    assertTrue(sink.sent.isEmpty())
    assertTrue(queue.marks.isEmpty())
    assertEquals(0, status.clears)
    assertTrue(status.failures.isEmpty())
    assertTrue(status.successes.isEmpty())
  }

  @Test
  fun `fila vazia nao envia nem altera carimbo`() = runTest {
    val queue = CycleQueue(emptyList())
    val status = CycleStatus()
    val sink = CycleSink { error("Não deve enviar") }

    assertEquals(SyncCycleResult.SUCCESS, cycle(Mutex(), queue, sink, status))
    assertEquals(1, queue.reads)
    assertTrue(sink.sent.isEmpty())
    assertTrue(status.successes.isEmpty())
    assertEquals(0, status.clears)
  }

  @Test
  fun `lote resolvido limpa falha e registra sucesso mas parcial sem parada pede outra tentativa`() = runTest {
    val complete = CycleStatus()
    assertEquals(SyncCycleResult.SUCCESS, cycle(Mutex(), CycleQueue(listOf(entry(1))),
      CycleSink { PushOutcome(accepted = listOf(1)) }, complete))
    assertEquals(1, complete.clears)
    assertEquals(listOf(now), complete.successes)

    val partial = CycleStatus()
    val queue = CycleQueue(listOf(entry(1), entry(2)))
    assertEquals(SyncCycleResult.INCOMPLETE, cycle(Mutex(), queue,
      CycleSink { PushOutcome(accepted = listOf(1)) }, partial))
    assertEquals(1, partial.clears)
    assertTrue(partial.successes.isEmpty())
    assertTrue(queue.failures.isEmpty())
    assertEquals(SyncState.PENDING, queue.rows.single { it.id == 2L }.state)
  }

  private suspend fun cycle(mutex: Mutex, queue: SyncQueue, sink: RemoteSink, status: CycleStatus = CycleStatus()) =
    runSyncCycle(mutex, queue, sink, clock, { status.failures += it }, { status.clears++ }, { status.successes += it })

  private fun entry(id: Long) = SyncEntry(id, "transactions", "t", SyncOperation.UPDATE, "{}",
    SyncState.PENDING, 0, null, now)
}

private class CycleStatus {
  val failures = mutableListOf<String>()
  val successes = mutableListOf<Instant>()
  var clears = 0
}

private class CycleQueue(var rows: List<SyncEntry>) : SyncQueue by FakeSyncQueue() {
  var reads = 0
  var beforeMark: suspend () -> Unit = {}
  val synced = mutableListOf<Long>()
  val conflicts = mutableListOf<Pair<Long, String>>()
  val failures = mutableListOf<Pair<Long, String>>()
  val marks = mutableListOf<String>()
  override suspend fun pending(limit: Int): List<SyncEntry> {
    reads++
    return rows.filter { it.state == SyncState.PENDING }.take(limit)
  }
  override suspend fun markSynced(ids: List<Long>) {
    beforeMark()
    marks += "synced"
    synced += ids
    rows = rows.map { if (it.id in ids) it.copy(state = SyncState.SYNCED) else it }
  }
  override suspend fun markConflict(id: Long, error: String) {
    marks += "conflict"
    conflicts += id to error
    rows = rows.map { if (it.id == id) it.copy(state = SyncState.CONFLICT, lastError = error) else it }
  }
  override suspend fun markFailed(id: Long, error: String) {
    marks += "failed"
    failures += id to error
  }
}

private class CycleSink(
  private val configured: Boolean = true,
  private val send: suspend (List<SyncEntry>) -> PushOutcome,
) : RemoteSink {
  val sent = mutableListOf<List<Long>>()
  override val isConfigured: Boolean get() = configured
  override suspend fun push(entries: List<SyncEntry>): PushOutcome {
    sent += entries.map { it.id }
    return send(entries)
  }
}
