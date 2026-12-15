package com.saker.bresys.core.data

import java.time.Clock
import java.time.Instant
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class SyncCycleResult { SUCCESS, INCOMPLETE }

internal suspend fun runSyncCycle(
  mutex: Mutex,
  queue: SyncQueue,
  sink: RemoteSink,
  clock: Clock,
  recordFailure: suspend (String) -> Unit,
  clearFailure: suspend () -> Unit,
  recordSuccess: suspend (Instant) -> Unit,
): SyncCycleResult = mutex.withLock {
  if (!sink.isConfigured) return@withLock SyncCycleResult.SUCCESS
  val entries = queue.pending()
  if (entries.isEmpty()) return@withLock SyncCycleResult.SUCCESS

  val outcome = sink.push(entries)
  queue.markSynced(outcome.accepted)
  outcome.conflicted.forEach { queue.markConflict(it.id, it.reason) }

  val stopped = outcome.stoppedBy
  if (stopped != null) {
    val message = stopped.message ?: stopped::class.java.simpleName
    recordFailure(message)
    val resolved = outcome.accepted.toSet() + outcome.conflicted.map { it.id }
    entries.filterNot { it.id in resolved }.forEach { queue.markFailed(it.id, message) }
    return@withLock SyncCycleResult.INCOMPLETE
  }

  clearFailure()
  if (outcome.accepted.size + outcome.conflicted.size == entries.size) {
    recordSuccess(clock.instant())
    SyncCycleResult.SUCCESS
  } else {
    SyncCycleResult.INCOMPLETE
  }
}
