package com.saker.bresys.core.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

private class LogWriteDao : ReminderLogDao() {
  val rows = linkedMapOf<String, ReminderLogEntity>()
  var afterSelect: (ReminderLogEntity) -> Unit = {}

  override suspend fun clearFutureLocalExpectations(reminderId: String, from: Instant) {
    openSlotsFrom(reminderId, from).filter { it.localAlarmExpected }.forEach {
      rows[it.id] = it.copy(localAlarmExpected = false)
    }
  }

  override suspend fun expectLocalAlarm(id: String) {
    rows[id]?.let { rows[id] = it.copy(localAlarmExpected = true) }
  }

  override suspend fun insertIgnoring(entity: ReminderLogEntity): Long {
    if (entity.id in rows || rows.values.any {
      it.reminderId == entity.reminderId && it.scheduledAt == entity.scheduledAt
    }) return -1L
    rows[entity.id] = entity
    return rows.size.toLong()
  }

  override suspend fun slot(reminderId: String, scheduledAt: Instant): ReminderLogEntity? =
    rows.values.firstOrNull { it.reminderId == reminderId && it.scheduledAt == scheduledAt }

  override suspend fun markFired(reminderId: String, scheduledAt: Instant, firedAt: Instant, updatedAt: Instant): Int {
    val row = slot(reminderId, scheduledAt)?.takeIf { it.actedAt == null && it.localAlarmExpected } ?: return 0
    rows[row.id] = row.copy(firedAt = firedAt, outcome = ReminderOutcome.FIRED.wire, updatedAt = updatedAt)
    return 1
  }

  override suspend fun lastOpenFired(reminderId: String): ReminderLogEntity? {
    val row = rows.values.filter {
      it.localAlarmExpected && it.reminderId == reminderId && it.firedAt != null && it.actedAt == null && it.outcome == "fired"
    }.maxByOrNull { it.scheduledAt }
    // Simula outro receiver entre o SELECT e o UPDATE, sem mudar o predicado da query.
    if (row != null) afterSelect(row)
    return row
  }

  override suspend fun markActed(id: String, actedAt: Instant, eventId: String, updatedAt: Instant): Int {
    val row = rows[id]?.takeIf { it.actedAt == null && it.localAlarmExpected } ?: return 0
    rows[id] = row.copy(actedAt = actedAt, eventId = eventId, outcome = ReminderOutcome.ACTED.wire, updatedAt = updatedAt)
    return 1
  }

  override suspend fun openSlotsFrom(reminderId: String, from: Instant): List<ReminderLogEntity> =
    rows.values.filter {
      it.localAlarmExpected && it.reminderId == reminderId && it.scheduledAt >= from &&
        it.firedAt == null && it.actedAt == null && it.outcome == null
    }

  override suspend fun deleteSlots(ids: List<String>) { ids.forEach { rows.remove(it) } }

  override suspend fun staleMissed(now: Instant): List<ReminderLogEntity> = rows.values.filter {
    it.localAlarmExpected && it.scheduledAt < now && it.firedAt == null && it.actedAt == null && it.outcome == null
  }

  override suspend fun staleIgnored(): List<ReminderLogEntity> = rows.values.filter { row ->
    row.localAlarmExpected && row.firedAt != null && row.actedAt == null && (row.outcome == null || row.outcome == "fired") &&
      rows.values.any { later ->
        later.localAlarmExpected && later.reminderId == row.reminderId && later.scheduledAt > row.scheduledAt && later.firedAt != null
      }
  }

  override suspend fun setOutcome(ids: List<String>, outcome: String, updatedAt: Instant) {
    ids.forEach { id -> rows[id]?.takeIf { it.localAlarmExpected }?.let { rows[id] = it.copy(outcome = outcome, updatedAt = updatedAt) } }
  }

  override suspend fun recentOutcomes(reminderId: String, limit: Int): List<OutcomeRow> =
    rows.values.filter { it.localAlarmExpected && it.reminderId == reminderId && it.outcome != null }
      .sortedByDescending { it.scheduledAt }.take(limit)
      .map { OutcomeRow(it.outcome!!, it.scheduledAt) }

  override fun observeRecent(reminderId: String?, since: Instant): Flow<List<ReminderLogEntity>> =
    flowOf(rows.values.filter { (reminderId == null || it.reminderId == reminderId) && it.scheduledAt >= since }
      .sortedByDescending { it.scheduledAt })
}

class LogWriteTransactionTest {
  private val now = Instant.parse("2026-10-17T12:00:00Z")
  private val clock = Clock.fixed(now, ZoneOffset.UTC)
  private val dao = LogWriteDao()
  private val queueDao = FakeSyncQueueDao()
  private val queue = RoomSyncQueue(queueDao, clock)
  private val repository = RoomReminderLogRepository(dao, queue, clock, ::inTransaction)

  private suspend fun inTransaction(block: suspend () -> Unit) {
    val oldRows = dao.rows.toMap()
    val oldQueue = queueDao.rows.toList()
    try {
      block()
    } catch (error: Throwable) {
      dao.rows.clear()
      dao.rows.putAll(oldRows)
      queueDao.rows.clear()
      queueDao.rows.addAll(oldQueue)
      throw error
    }
  }

  private fun slot(
    id: String = "slot-1",
    at: Instant = now.minusSeconds(600),
    firedAt: Instant? = null,
    outcome: String? = if (firedAt != null) "fired" else null,
    reminderId: String = "water",
  ) = ReminderLogEntity(
    id = id,
    reminderId = reminderId,
    scheduledAt = at,
    firedAt = firedAt,
    actedAt = null,
    outcome = outcome,
    eventId = null,
    updatedAt = now.minusSeconds(3600),
  )

  private suspend fun seed(vararg rows: ReminderLogEntity) { rows.forEach { dao.insertIgnoring(it) } }

  private fun assertEntry(row: ReminderLogEntity, operation: SyncOperation, index: Int = queueDao.rows.lastIndex) {
    val entry = queueDao.rows[index]
    assertEquals("reminder_logs", entry.entity)
    assertEquals(row.id, entry.entityId)
    assertEquals(operation.name, entry.operation)
    assertEquals(row.toSyncPayload(), entry.payload)
    val payload = Json.parseToJsonElement(entry.payload).jsonObject
    assertFalse(payload.containsKey("updated_at"))
    assertFalse(payload.containsKey("local_alarm_expected"))
  }

  private suspend fun failsWithoutPartialWrite(failOn: Int = 1, write: suspend () -> Unit) {
    queue.enqueue("events", "preservado", SyncOperation.INSERT, "{}")
    val oldRows = dao.rows.toMap()
    val oldQueue = queueDao.rows.toList()
    val failure = IOException("Falha de enqueue de log")
    var attempts = 0
    queueDao.beforeWrite = { if (++attempts == failOn) throw failure }

    val thrown = runCatching { write() }.exceptionOrNull()

    assertEquals(failOn, attempts)
    assertEquals("Nenhum log pode ficar parcialmente alterado", oldRows, dao.rows)
    assertEquals("Enqueues anteriores da mesma operação também precisam de rollback", oldQueue, queueDao.rows)
    assertSame(failure, thrown)
  }

  @Test
  fun `planSlot carimba o slot novo preserva identidade e enfileira INSERT`() = runTest {
    val id = repository.planSlot("water", now.plusSeconds(60))

    val saved = dao.rows.getValue(id)
    assertTrue(id.isNotBlank())
    assertEquals(now, saved.updatedAt)
    assertEquals("water", saved.reminderId)
    assertEquals(now.plusSeconds(60), saved.scheduledAt)
    assertTrue(saved.localAlarmExpected)
    assertEquals(null, saved.firedAt)
    assertEquals(null, saved.actedAt)
    assertEquals(null, saved.outcome)
    assertEquals(null, saved.eventId)
    assertEquals(1, dao.rows.size)
    assertEquals(1, queueDao.rows.size)
    assertEntry(saved, SyncOperation.INSERT)
  }

  @Test
  fun `planSlot repetido conserva id versao e fila sem novo enqueue`() = runTest {
    val original = slot()
    seed(original)
    queueDao.beforeWrite = { error("Slot repetido não pode enfileirar") }

    assertEquals(original.id, repository.planSlot(original.reminderId, original.scheduledAt))
    assertEquals(listOf(original), dao.rows.values.toList())
    assertTrue(queueDao.rows.isEmpty())
  }

  @Test
  fun `markFired usa relogio de escrita diferente do instante do disparo`() = runTest {
    val original = slot()
    seed(original)
    val firedAt = now.minusSeconds(45)

    repository.markFired(original.reminderId, original.scheduledAt, firedAt)

    val saved = dao.rows.getValue(original.id)
    assertEquals(original.copy(firedAt = firedAt, outcome = "fired", updatedAt = now), saved)
    assertEquals(1, queueDao.rows.size)
    assertEntry(saved, SyncOperation.UPDATE)
  }

  @Test
  fun `markActed carimba reivindicacao e segundo toque nao muda versao nem fila`() = runTest {
    val original = slot(firedAt = now.minusSeconds(60))
    seed(original)
    val actedAt = now.minusSeconds(15)

    assertTrue(repository.markActed("water", actedAt, "event-1"))
    assertFalse(repository.markActed("water", now.plusSeconds(30), "event-2"))

    val saved = dao.rows.getValue(original.id)
    assertEquals(original.copy(actedAt = actedAt, eventId = "event-1", outcome = "acted", updatedAt = now), saved)
    assertEquals(1, queueDao.rows.size)
    assertEntry(saved, SyncOperation.UPDATE)
    assertEquals("event-1", Json.parseToJsonElement(queueDao.rows.single().payload).jsonObject["event_id"]?.jsonPrimitive?.content)
  }

  @Test
  fun `reivindicacao perdida entre SELECT e UPDATE nao sobrescreve vencedor nem enfileira`() = runTest {
    val original = slot(firedAt = now.minusSeconds(60))
    seed(original)
    val winner = original.copy(
      actedAt = now.minusSeconds(10), eventId = "event-vencedor", outcome = "acted", updatedAt = now.minusSeconds(10),
    )
    dao.afterSelect = { selected -> dao.rows[selected.id] = winner }

    assertFalse(repository.markActed("water", now, "event-perdedor"))
    assertEquals(winner, dao.rows.getValue(original.id))
    assertTrue(queueDao.rows.isEmpty())
  }

  @Test
  fun `slot ignorado e lembrete diferente nao podem receber segundo toque`() = runTest {
    val ignored = slot("ignored", firedAt = now.minusSeconds(60), outcome = "ignored")
    val another = slot("other", firedAt = now.minusSeconds(30), reminderId = "other")
    seed(ignored, another)

    assertFalse(repository.markActed("water", now, "event-1"))
    assertEquals(listOf(ignored, another), dao.rows.values.toList())
    assertTrue(queueDao.rows.isEmpty())
  }

  @Test
  fun `disparo tardio nao muda log ja reivindicado nem cria payload`() = runTest {
    val original = slot(firedAt = now.minusSeconds(60)).copy(
      actedAt = now.minusSeconds(10), eventId = "event-1", outcome = "acted",
    )
    seed(original)

    repository.markFired("water", original.scheduledAt, now)

    assertEquals(original, dao.rows.getValue(original.id))
    assertTrue(queueDao.rows.isEmpty())
  }

  @Test
  fun `descarte remove so slots abertos desde o limite e preserva ids nos DELETEs`() = runTest {
    val boundary = now.plusSeconds(60)
    val deleted = listOf(slot("a", boundary), slot("b", boundary.plusSeconds(60)))
    val kept = listOf(
      slot("before", boundary.minusSeconds(1)),
      slot("fired", boundary.plusSeconds(120), firedAt = boundary.plusSeconds(120)),
      slot("acted", boundary.plusSeconds(180)).copy(actedAt = now, outcome = "acted", eventId = "event-1"),
      slot("closed", boundary.plusSeconds(240), outcome = "missed"),
      slot("other", boundary, reminderId = "other"),
    )
    seed(*(deleted + kept).toTypedArray())

    repository.discardOpenSlotsFrom("water", boundary)

    assertEquals(kept.associateBy { it.id }, dao.rows)
    assertEquals(2, queueDao.rows.size)
    deleted.forEachIndexed { index, row -> assertEntry(row, SyncOperation.DELETE, index) }
  }

  @Test
  fun `fechamento missed carimba so slots vencidos abertos e nao usa horario agendado`() = runTest {
    val expired = slot()
    val kept = listOf(
      slot("boundary", now),
      slot("future", now.plusSeconds(60)),
      slot("closed", now.minusSeconds(60), outcome = "missed"),
      slot("acted", now.minusSeconds(120)).copy(actedAt = now.minusSeconds(30), outcome = "acted"),
    )
    seed(expired, *kept.toTypedArray())

    repository.closeStaleSlots(now.minusSeconds(1))

    val saved = dao.rows.getValue(expired.id)
    assertEquals(expired.copy(outcome = "missed", updatedAt = now), saved)
    kept.forEach { assertEquals(it, dao.rows[it.id]) }
    assertEquals(1, queueDao.rows.size)
    assertEntry(saved, SyncOperation.UPDATE)
  }

  @Test
  fun `fechamento ignored carimba anterior quando slot posterior do mesmo lembrete vibrou`() = runTest {
    val expired = slot("old", now.minusSeconds(600), firedAt = now.minusSeconds(590))
    val kept = listOf(
      slot("later", now.minusSeconds(300), firedAt = now.minusSeconds(290)),
      slot("other", now.minusSeconds(900), firedAt = now.minusSeconds(890), reminderId = "other"),
    )
    seed(expired, *kept.toTypedArray())

    repository.closeStaleSlots(now.minusSeconds(1))

    val saved = dao.rows.getValue(expired.id)
    assertEquals(expired.copy(outcome = "ignored", updatedAt = now), saved)
    kept.forEach { assertEquals(it, dao.rows[it.id]) }
    assertEquals(1, queueDao.rows.size)
    assertEntry(saved, SyncOperation.UPDATE)
  }

  @Test
  fun `fechamento devolve payloads dos dois desfechos persistidos e replay nao enfileira`() = runTest {
    val missed = slot("missed")
    val ignored = slot("ignored", now.minusSeconds(500), firedAt = now.minusSeconds(490))
    val later = slot("later", now.minusSeconds(300), firedAt = now.minusSeconds(290))
    seed(missed, ignored, later)

    repository.closeStaleSlots(now)

    val savedMissed = dao.rows.getValue(missed.id)
    val savedIgnored = dao.rows.getValue(ignored.id)
    assertEquals(missed.copy(outcome = "missed", updatedAt = now), savedMissed)
    assertEquals(ignored.copy(outcome = "ignored", updatedAt = now), savedIgnored)
    assertEquals(later, dao.rows.getValue(later.id))
    assertEquals(2, queueDao.rows.size)
    assertEntry(savedMissed, SyncOperation.UPDATE, 0)
    assertEntry(savedIgnored, SyncOperation.UPDATE, 1)
    val before = queueDao.rows.toList()

    repository.closeStaleSlots(now)

    assertEquals(before, queueDao.rows)
  }

  @Test
  fun `falha de enqueue desfaz planSlot`() = runTest {
    failsWithoutPartialWrite { repository.planSlot("water", now.plusSeconds(60)) }
  }

  @Test
  fun `falha de enqueue desfaz markFired e versao`() = runTest {
    val original = slot()
    seed(original)
    failsWithoutPartialWrite { repository.markFired("water", original.scheduledAt, now.minusSeconds(30)) }
  }

  @Test
  fun `falha de enqueue libera novamente reivindicacao de markActed`() = runTest {
    seed(slot(firedAt = now.minusSeconds(60)))
    failsWithoutPartialWrite { repository.markActed("water", now.minusSeconds(10), "event-1") }
  }

  @Test
  fun `falha no segundo DELETE restaura todos os slots descartados e primeiro enqueue`() = runTest {
    seed(slot("a", now), slot("b", now.plusSeconds(60)))
    failsWithoutPartialWrite(failOn = 2) { repository.discardOpenSlotsFrom("water", now) }
  }

  @Test
  fun `falha no segundo missed restaura todos os desfechos versoes e fila`() = runTest {
    seed(slot("a"), slot("b", now.minusSeconds(300)))
    failsWithoutPartialWrite(failOn = 2) { repository.closeStaleSlots(now) }
  }

  @Test
  fun `falha no segundo ignored restaura todos os desfechos versoes e fila`() = runTest {
    seed(
      slot("a", now.minusSeconds(600), firedAt = now.minusSeconds(590)),
      slot("b", now.minusSeconds(300), firedAt = now.minusSeconds(290)),
      slot("c", now.minusSeconds(60), firedAt = now.minusSeconds(50)),
    )
    failsWithoutPartialWrite(failOn = 2) { repository.closeStaleSlots(now) }
  }

  @Test
  fun `campos locais ficam fora do payload mesmo em log importado com versao conhecida`() {
    val imported = slot().copy(localAlarmExpected = false, updatedAt = now)
    val payload = Json.parseToJsonElement(imported.toSyncPayload()).jsonObject

    assertEquals(
      setOf("id", "reminder_id", "scheduled_at", "fired_at", "acted_at", "outcome", "event_id"),
      payload.keys,
    )
    assertEquals(imported.localAlarmExpected, imported.toDomain().localAlarmExpected)
    assertFalse(imported.toDomain().toEntity().localAlarmExpected)
  }
}
