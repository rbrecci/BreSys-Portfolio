package com.saker.bresys.core.data

import com.saker.bresys.feature.FakeSyncQueue
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * Devolve a projecao que a contagem le e guarda as linhas que o teste do registro
 * precisa. `lastOpenFired` repete o filtro da consulta real, inclusive o `outcome`
 * em `fired`, e `markActed` repete o `acted_at is null`, que e o que faz o segundo
 * toque devolver zero linha.
 */
internal class FakeReminderLogDao(
  private val outcomes: List<OutcomeRow> = emptyList(),
  slots: List<ReminderLogEntity> = emptyList(),
) : ReminderLogDao() {
  var slots: List<ReminderLogEntity> = slots
    private set
  var deleteCalls = 0
  var discardCalls = 0

  override suspend fun insertIgnoring(entity: ReminderLogEntity): Long {
    if (slots.any { it.id == entity.id || (it.reminderId == entity.reminderId && it.scheduledAt == entity.scheduledAt) }) return -1L
    slots = slots + entity
    return slots.size.toLong()
  }

  override suspend fun slot(reminderId: String, scheduledAt: Instant): ReminderLogEntity? =
    slots.firstOrNull { it.reminderId == reminderId && it.scheduledAt == scheduledAt }

  override suspend fun markFired(reminderId: String, scheduledAt: Instant, firedAt: Instant, updatedAt: Instant): Int = 0

  override suspend fun lastOpenFired(reminderId: String): ReminderLogEntity? =
    slots
      .filter {
        it.localAlarmExpected && it.reminderId == reminderId &&
          it.firedAt != null &&
          it.actedAt == null &&
          it.outcome == ReminderOutcome.FIRED.wire
      }
      .maxByOrNull { it.scheduledAt }

  override suspend fun markActed(id: String, actedAt: Instant, eventId: String, updatedAt: Instant): Int {
    val target = slots.firstOrNull { it.id == id && it.actedAt == null && it.localAlarmExpected } ?: return 0
    slots = slots.map {
      if (it.id == target.id) {
        it.copy(actedAt = actedAt, eventId = eventId, outcome = ReminderOutcome.ACTED.wire, updatedAt = updatedAt)
      } else {
        it
      }
    }
    return 1
  }

  override suspend fun openSlotsFrom(reminderId: String, from: Instant): List<ReminderLogEntity> =
    slots.filter {
      it.localAlarmExpected && it.reminderId == reminderId &&
        !it.scheduledAt.isBefore(from) &&
        it.firedAt == null &&
        it.actedAt == null &&
        it.outcome == null
    }

  override suspend fun deleteSlots(ids: List<String>) {
    deleteCalls++
    slots = slots.filterNot { it.id in ids }
  }

  override suspend fun discardOpenSlotsFrom(reminderId: String, from: Instant): List<ReminderLogEntity> {
    discardCalls++
    return super.discardOpenSlotsFrom(reminderId, from)
  }

  // Predicado do plano: local_alarm_expected = 1 nos caminhos operacionais.
  override suspend fun lastOpenLocalFired(reminderId: String): ReminderLogEntity? =
    slots.filter {
      it.localAlarmExpected && it.reminderId == reminderId && it.firedAt != null &&
        it.actedAt == null && it.outcome == ReminderOutcome.FIRED.wire
    }.maxByOrNull { it.scheduledAt }

  override suspend fun recentLocalOutcomes(reminderId: String, limit: Int): List<OutcomeRow> =
    (outcomes + slots.filter { it.localAlarmExpected && it.reminderId == reminderId && it.outcome != null }
      .map { OutcomeRow(checkNotNull(it.outcome), it.scheduledAt) })
      .sortedByDescending { it.scheduledAt }.take(limit)

  override suspend fun clearFutureLocalExpectations(reminderId: String, from: Instant) {
    slots = slots.map {
      if (it.localAlarmExpected && it.reminderId == reminderId && !it.scheduledAt.isBefore(from) &&
        it.firedAt == null && it.actedAt == null && it.outcome == null
      ) it.copy(localAlarmExpected = false) else it
    }
  }

  override suspend fun expectLocalAlarm(id: String) {
    slots = slots.map { if (it.id == id) it.copy(localAlarmExpected = true) else it }
  }

  override suspend fun staleMissed(now: Instant): List<ReminderLogEntity> = emptyList()

  override suspend fun staleIgnored(): List<ReminderLogEntity> = emptyList()

  override suspend fun setOutcome(ids: List<String>, outcome: String, updatedAt: Instant) = Unit

  /** Mesma ordem da consulta real: do slot mais recente para o mais antigo. */
  override suspend fun recentOutcomes(reminderId: String, limit: Int): List<OutcomeRow> =
    (outcomes + slots.filter { it.localAlarmExpected && it.reminderId == reminderId && it.outcome != null }
      .map { OutcomeRow(checkNotNull(it.outcome), it.scheduledAt) })
      .sortedByDescending { it.scheduledAt }.take(limit)

  override fun observeRecent(reminderId: String?, since: Instant): Flow<List<ReminderLogEntity>> =
    flowOf(emptyList())
}

class ReminderLogRepositoryTest {

  private val first = Instant.parse("2026-10-06T21:00:00Z")
  private val second = Instant.parse("2026-10-06T21:30:00Z")
  private val third = Instant.parse("2026-10-06T22:00:00Z")

  private fun row(scheduledAt: Instant, outcome: ReminderOutcome) =
    OutcomeRow(outcome = outcome.wire, scheduledAt = scheduledAt)

  private fun repository(vararg rows: OutcomeRow) =
    RoomReminderLogRepository(
      dao = FakeReminderLogDao(rows.toList()),
      queue = FakeSyncQueue(),
      clock = Clock.fixed(first, ZoneOffset.UTC),
      inTransaction = { block -> block() },
    )

  private fun slot(
    id: String,
    scheduledAt: Instant,
    firedAt: Instant? = null,
    outcome: ReminderOutcome? = if (firedAt != null) ReminderOutcome.FIRED else null,
  ) =
    ReminderLogEntity(
      id = id,
      reminderId = "water",
      scheduledAt = scheduledAt,
      firedAt = firedAt,
      actedAt = null,
      outcome = outcome?.wire,
      eventId = null,
    )

  private fun repositoryOf(dao: FakeReminderLogDao) =
    RoomReminderLogRepository(
      dao = dao, queue = FakeSyncQueue(), clock = Clock.fixed(first, ZoneOffset.UTC),
      inTransaction = { block -> block() },
    )

  @Test
  fun `tres ignorados seguidos sem registro nenhum contam tres`() = runTest {
    val repository = repository(
      row(first, ReminderOutcome.IGNORED),
      row(second, ReminderOutcome.IGNORED),
      row(third, ReminderOutcome.IGNORED),
    )

    assertEquals(3, repository.consecutiveIgnored("water"))
  }

  @Test
  fun `registro de agua posterior ao primeiro ignorado corta a contagem nele`() = runTest {
    val repository = repository(
      row(first, ReminderOutcome.IGNORED),
      row(second, ReminderOutcome.IGNORED),
      row(third, ReminderOutcome.IGNORED),
    )

    val registeredAt = Instant.parse("2026-10-06T21:15:00Z")

    assertEquals(2, repository.consecutiveIgnored("water", registeredAt))
  }

  @Test
  fun `registro posterior a todos os slots zera a contagem`() = runTest {
    val repository = repository(
      row(first, ReminderOutcome.IGNORED),
      row(second, ReminderOutcome.IGNORED),
      row(third, ReminderOutcome.IGNORED),
    )

    val registeredAt = Instant.parse("2026-10-06T22:30:00Z")

    assertEquals(0, repository.consecutiveIgnored("water", registeredAt))
  }

  @Test
  fun `acted continua parando a contagem sem nenhum registro informado`() = runTest {
    val repository = repository(
      row(first, ReminderOutcome.IGNORED),
      row(second, ReminderOutcome.ACTED),
      row(third, ReminderOutcome.IGNORED),
    )

    assertEquals(1, repository.consecutiveIgnored("water"))
  }

  @Test
  fun `o primeiro registro reivindica o slot e o segundo seguido nao`() = runTest {
    val dao = FakeReminderLogDao(emptyList(), listOf(slot("slot-1", first, firedAt = first)))
    val repository = repositoryOf(dao)

    assertTrue(repository.markActed("water", second, "event-1"))
    assertFalse(repository.markActed("water", second, "event-2"))
  }

  @Test
  fun `segundo toque nao reivindica o slot anterior que ja foi ignorado`() = runTest {
    val dao = FakeReminderLogDao(
      emptyList(),
      listOf(
        slot("anterior", first, firedAt = first, outcome = ReminderOutcome.IGNORED),
        slot("atual", second, firedAt = second, outcome = ReminderOutcome.FIRED),
      ),
    )
    val repository = repositoryOf(dao)

    assertTrue(repository.markActed("water", third, "event-1"))
    assertFalse(repository.markActed("water", third, "event-2"))
  }

  @Test
  fun `registro sem nenhum slot em aberto nao reivindica nada`() = runTest {
    val repository = repositoryOf(FakeReminderLogDao(emptyList()))

    assertFalse(repository.markActed("water", second, "event-1"))
  }

  @Test
  fun `descartar apaga o slot futuro em aberto e mantem o que ja vibrou`() = runTest {
    val dao = FakeReminderLogDao(
      emptyList(),
      listOf(slot("passado", first, firedAt = first), slot("futuro", third)),
    )
    val repository = repositoryOf(dao)

    repository.discardOpenSlotsFrom("water", second)

    assertEquals(emptyList<ReminderLogEntity>(), dao.openSlotsFrom("water", second))
    assertEquals("passado", dao.lastOpenFired("water")?.id)
  }

  @Test
  fun `missed nao incrementa a contagem nem interrompe a sequencia`() = runTest {
    val repository = repository(
      row(first, ReminderOutcome.IGNORED),
      row(second, ReminderOutcome.MISSED),
      row(third, ReminderOutcome.IGNORED),
    )

    assertEquals(2, repository.consecutiveIgnored("water"))
  }

  @Test
  fun importedIgnoredAndActedDoNotPauseOrResetLocalStreak() = runTest {
    val dao = FakeReminderLogDao(slots = listOf(
      slot("local-1", first, first, ReminderOutcome.IGNORED),
      slot("local-2", second, second, ReminderOutcome.IGNORED),
      slot("imported-acted", third, third, ReminderOutcome.ACTED).copy(localAlarmExpected = false),
      slot("imported-ignored", third.plusSeconds(60), third, ReminderOutcome.IGNORED).copy(localAlarmExpected = false),
      slot("other-reminder", third.plusSeconds(120), third, ReminderOutcome.ACTED).copy(reminderId = "other"),
    ))
    assertEquals(2, repositoryOf(dao).consecutiveIgnored("water"))
  }

  @Test
  fun importedOpenFiredNeverCapturesAnActionMeantForTheLocalSlot() = runTest {
    val local = slot("local", first, first)
    val imported = slot("imported", second, second).copy(localAlarmExpected = false)
    val dao = FakeReminderLogDao(slots = listOf(local, imported))
    val repository = repositoryOf(dao)

    assertTrue(repository.markActed("water", third, "event"))
    assertEquals("event", dao.slots.single { it.id == "local" }.eventId)
    assertEquals(imported, dao.slots.single { it.id == "imported" })
    assertFalse(repository.markActed("water", third, "second-event"))
  }

  @Test
  fun importedSlotAloneCannotBeClaimedByOldNotification() = runTest {
    val imported = slot("imported", first, first).copy(localAlarmExpected = false)
    val dao = FakeReminderLogDao(slots = listOf(imported))
    assertFalse(repositoryOf(dao).markActed("water", second, "event"))
    assertEquals(listOf(imported), dao.slots)
  }

  @Test
  fun planningCoincidentImportedSlotReusesIdAndAssumesLocalExpectation() = runTest {
    val imported = slot("imported", third).copy(localAlarmExpected = false, updatedAt = first)
    val dao = FakeReminderLogDao(slots = listOf(imported))
    val queue = RestoreLogQueue()
    val repository = RoomReminderLogRepository(dao, queue, Clock.fixed(second, ZoneOffset.UTC)) { it() }

    assertEquals("imported", repository.planSlot("water", third))
    assertEquals("imported", repository.planSlot("water", third))
    assertEquals(1, dao.slots.size)
    assertTrue(dao.slots.single().localAlarmExpected)
    assertNull(dao.slots.single().firedAt)
    assertTrue(queue.operations.none { it == SyncOperation.DELETE })
  }

  @Test
  fun clearingFutureExpectationsPreservesClosedPastAndOtherReminderSlotsWithoutEnqueue() = runTest {
    val history = slot("past", first)
    val dueNow = slot("now", second)
    val future = slot("future", third)
    val fired = slot("fired", third.plusSeconds(60), third)
    val acted = slot("acted", third.plusSeconds(120), third).copy(actedAt = third)
    val closed = slot("closed", third.plusSeconds(180), outcome = ReminderOutcome.MISSED)
    val other = slot("other", third).copy(reminderId = "other")
    val imported = slot("imported", third.plusSeconds(240)).copy(localAlarmExpected = false)
    val original = listOf(history, dueNow, future, fired, acted, closed, other, imported)
    val dao = FakeReminderLogDao(slots = original)
    val queue = RestoreLogQueue()
    val repository = RoomReminderLogRepository(dao, queue, Clock.fixed(second, ZoneOffset.UTC)) { it() }

    repository.clearFutureLocalExpectations("water", second)

    assertEquals(original.map { if (it.id in listOf("now", "future")) it.copy(localAlarmExpected = false) else it }, dao.slots)
    assertEquals(0, dao.deleteCalls)
    assertEquals(0, dao.discardCalls)
    assertTrue(queue.operations.isEmpty())
  }
}

internal class RestoreLogQueue : SyncQueue by FakeSyncQueue() {
  val operations = mutableListOf<SyncOperation>()
  override suspend fun enqueue(entity: String, entityId: String, operation: SyncOperation, payload: String) {
    operations += operation
  }
}
