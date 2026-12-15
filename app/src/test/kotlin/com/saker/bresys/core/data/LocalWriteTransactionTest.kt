package com.saker.bresys.core.data

import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.remote.RestorePageResult
import com.saker.bresys.core.remote.RestoreTable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

private class LocalEventDao : EventDao {
  val rows = linkedMapOf<String, EventEntity>()

  override suspend fun insertIgnoring(entity: EventEntity): Long {
    if (entity.id in rows || (entity.dedupeKey != null && rows.values.any { it.dedupeKey == entity.dedupeKey })) return -1L
    rows[entity.id] = entity
    return rows.size.toLong()
  }

  override suspend fun byDedupeKey(dedupeKey: String): EventEntity? =
    rows.values.firstOrNull { it.dedupeKey == dedupeKey }

  override suspend fun byId(id: String): EventEntity? = rows[id]

  override suspend fun update(entity: EventEntity) {
    if (entity.id in rows) rows[entity.id] = entity
  }

  override suspend fun setStatus(id: String, status: String, updatedAt: Instant) {
    rows[id]?.let { rows[id] = it.copy(status = status, updatedAt = updatedAt) }
  }

  override suspend fun delete(id: String) { rows.remove(id) }

  override fun observeTimeline(
    ignoreTypes: Boolean, types: List<String>, ignoreSources: Boolean, sources: List<String>,
    ignoreStatuses: Boolean, statuses: List<String>, from: Instant?, to: Instant?,
    queryLike: String?, tagLike: String?, limit: Int,
  ): Flow<List<EventEntity>> = error("Consulta fora deste teste")

  override fun observeRange(from: Instant, to: Instant): Flow<List<EventEntity>> = error("Consulta fora deste teste")
  override fun observeTotal(type: String, from: Instant, to: Instant): Flow<Double> = error("Consulta fora deste teste")
  override suspend fun lastOccurrenceAt(type: String): Instant? = error("Consulta fora deste teste")
  override suspend fun occurrencesOf(type: String): List<OccurrenceRow> = error("Consulta fora deste teste")
  override fun observeTagRows(): Flow<List<TagsRow>> = error("Consulta fora deste teste")
}

private class LocalReminderDao : ReminderDao {
  val rows = linkedMapOf<String, ReminderEntity>()

  override suspend fun upsert(entity: ReminderEntity) { rows[entity.id] = entity }
  override suspend fun byId(id: String): ReminderEntity? = rows[id]
  override fun observeAll(): Flow<List<ReminderEntity>> = flowOf(rows.values.sortedBy { it.name })
  override fun observeEnabled(): Flow<List<ReminderEntity>> = flowOf(rows.values.filter { it.enabled }.sortedBy { it.name })
  override suspend fun setEnabled(id: String, enabled: Boolean, updatedAt: Instant) {
    rows[id]?.let { rows[id] = it.copy(enabled = enabled, updatedAt = updatedAt) }
  }
  override suspend fun delete(id: String) { rows.remove(id) }
}

class LocalWriteTransactionTest {
  private val now = Instant.parse("2026-10-17T12:00:00Z")
  private val clock = Clock.fixed(now, ZoneOffset.UTC)
  private val events = LocalEventDao()
  private val reminders = LocalReminderDao()
  private val queueDao = FakeSyncQueueDao()
  private val queue = RoomSyncQueue(queueDao, clock)
  private val eventRepository = RoomEventRepository(events, queue, clock, ::inTransaction)
  private val reminderRepository = RoomReminderRepository(reminders, queue, Clock.systemUTC(), ::inTransaction)

  private suspend fun inTransaction(block: suspend () -> Unit) {
    val oldEvents = events.rows.toMap()
    val oldReminders = reminders.rows.toMap()
    val oldQueue = queueDao.rows.toList()
    try {
      block()
    } catch (error: Throwable) {
      events.rows.clear()
      events.rows.putAll(oldEvents)
      reminders.rows.clear()
      reminders.rows.putAll(oldReminders)
      queueDao.rows.clear()
      queueDao.rows.addAll(oldQueue)
      throw error
    }
  }

  private fun event(id: String = "event-1", dedupeKey: String? = "dedupe-1") = Event(
    id = id,
    occurredAt = now.minusSeconds(3600),
    type = EventType.NOTE,
    source = EventSource.MANUAL,
    title = "Antes",
    status = EventStatus.PENDING,
    dedupeKey = dedupeKey,
  )

  private fun reminder(id: String = "water") = Reminder(
    id = id,
    name = "Beber água",
    kind = ReminderKind.WATER,
    schedule = ReminderSchedule(everyMinutes = 90),
    stepQuantity = 500.0,
    stepUnit = "ml",
    dailyTarget = 2500.0,
    channelId = "water_v7",
  )

  private suspend fun failsWithoutPartialWrite(write: suspend () -> Unit) {
    queue.enqueue("events", "preservado", SyncOperation.INSERT, "{}")
    val oldEvents = events.rows.toMap()
    val oldReminders = reminders.rows.toMap()
    val oldQueue = queueDao.rows.toList()
    val failure = IOException("Falha de enqueue")
    var attempts = 0
    queueDao.beforeWrite = { attempts++; throw failure }

    val thrown = runCatching { write() }.exceptionOrNull()

    assertEquals(1, attempts)
    assertEquals("Evento não pode ficar parcialmente gravado", oldEvents, events.rows)
    assertEquals("Lembrete não pode ficar parcialmente gravado", oldReminders, reminders.rows)
    assertEquals(oldQueue, queueDao.rows)
    assertSame("A falha deve chegar ao chamador", failure, thrown)
  }

  @Test
  fun `falha de enqueue desfaz insercao de evento`() = runTest {
    failsWithoutPartialWrite { eventRepository.record(event()) }
  }

  @Test
  fun `falha de enqueue desfaz atualizacao de evento e seu carimbo`() = runTest {
    events.insertIgnoring(event().toEntity())
    failsWithoutPartialWrite { eventRepository.update(event().copy(title = "Depois")) }
  }

  @Test
  fun `falha de enqueue desfaz confirmacao`() = runTest {
    events.insertIgnoring(event().toEntity())
    failsWithoutPartialWrite { eventRepository.confirm("event-1") }
  }

  @Test
  fun `falha de enqueue desfaz dispensa`() = runTest {
    events.insertIgnoring(event().toEntity())
    failsWithoutPartialWrite { eventRepository.dismiss("event-1") }
  }

  @Test
  fun `falha de enqueue desfaz delete de evento`() = runTest {
    events.insertIgnoring(event().toEntity())
    failsWithoutPartialWrite { eventRepository.delete("event-1") }
  }

  @Test
  fun `insercao atualizacao confirmacao dispensa e delete geram payload da versao persistida`() = runTest {
    val original = event()
    assertEquals(original.id, eventRepository.record(original))
    assertEquals(original.toEntity(), events.rows[original.id])
    assertEquals(original.toEntity().toSyncPayload(), queueDao.rows.last().payload)

    eventRepository.update(original.copy(title = "Depois"))
    assertEquals("Depois", events.rows[original.id]?.title)
    assertEquals(now, events.rows[original.id]?.updatedAt)
    assertEquals(events.rows.getValue(original.id).toSyncPayload(), queueDao.rows.last().payload)

    eventRepository.confirm(original.id)
    assertEquals("confirmed", events.rows[original.id]?.status)
    assertEquals(now, events.rows[original.id]?.updatedAt)
    assertEquals(events.rows.getValue(original.id).toSyncPayload(), queueDao.rows.last().payload)

    eventRepository.dismiss(original.id)
    assertEquals("dismissed", events.rows[original.id]?.status)
    assertEquals(now, events.rows[original.id]?.updatedAt)
    val deleted = events.rows.getValue(original.id)
    assertEquals(deleted.toSyncPayload(), queueDao.rows.last().payload)

    eventRepository.delete(original.id)
    assertFalse(events.rows.containsKey(original.id))
    assertEquals(deleted.toSyncPayload(), queueDao.rows.last().payload)
    assertEquals(listOf("INSERT", "UPDATE", "UPDATE", "UPDATE", "DELETE"), queueDao.rows.map { it.operation })
    assertTrue(queueDao.rows.all { it.entity == "events" && it.entityId == original.id })
  }

  @Test
  fun `dedupe com outro id conserva vencedor sem mutacao nem novo enqueue`() = runTest {
    val original = event().toEntity()
    events.insertIgnoring(original)
    queueDao.beforeWrite = { error("Dedupe não pode enfileirar") }

    assertEquals(original.id, eventRepository.record(event("outro-id").copy(title = "Não substituir")))
    assertEquals(listOf(original), events.rows.values.toList())
    assertTrue(queueDao.rows.isEmpty())
  }

  @Test
  fun `repetir id sem dedupe conserva linha e nao enfileira`() = runTest {
    val original = event(dedupeKey = null).toEntity()
    events.insertIgnoring(original)

    assertEquals(original.id, eventRepository.record(original.toDomain().copy(title = "Não substituir")))
    assertEquals(listOf(original), events.rows.values.toList())
    assertTrue(queueDao.rows.isEmpty())
  }

  @Test
  fun `dedupe nula permite duas identidades independentes`() = runTest {
    eventRepository.record(event("a", dedupeKey = null))
    eventRepository.record(event("b", dedupeKey = null))

    assertEquals(setOf("a", "b"), events.rows.keys)
    assertEquals(listOf("a", "b"), queueDao.rows.map { it.entityId })
  }

  @Test
  fun `falha de enqueue desfaz lembrete novo inclusive id gerado`() = runTest {
    failsWithoutPartialWrite { reminderRepository.upsert(reminder(id = "")) }
  }

  @Test
  fun `falha de enqueue desfaz edicao de lembrete sem perder versao antiga`() = runTest {
    reminders.upsert(reminder().toEntity().copy(updatedAt = now.minusSeconds(3600)))
    failsWithoutPartialWrite { reminderRepository.upsert(reminder().copy(name = "Depois")) }
  }

  @Test
  fun `falha de enqueue desfaz enabled e seu carimbo`() = runTest {
    reminders.upsert(reminder().toEntity().copy(updatedAt = now.minusSeconds(3600)))
    failsWithoutPartialWrite { reminderRepository.setEnabled("water", false) }
  }

  @Test
  fun `falha de enqueue desfaz delete de lembrete`() = runTest {
    reminders.upsert(reminder().toEntity().copy(updatedAt = now.minusSeconds(3600)))
    failsWithoutPartialWrite { reminderRepository.delete("water") }
  }

  @Test
  fun `upsert novo e edicao carimbam lembrete sem enviar updated_at`() = runTest {
    val beforeInsert = Instant.now().toEpochMilli()
    val id = reminderRepository.upsert(reminder(id = ""))
    val inserted = reminders.rows.getValue(id)
    assertTrue(id.isNotBlank())
    assertVersionBetween(beforeInsert, Instant.now().toEpochMilli(), inserted.updatedAt)
    assertEquals("INSERT", queueDao.rows.last().operation)
    assertEquals(inserted.toSyncPayload(), queueDao.rows.last().payload)
    assertFalse(Json.parseToJsonElement(queueDao.rows.last().payload).jsonObject.containsKey("updated_at"))

    reminders.upsert(inserted.copy(updatedAt = now.minusSeconds(3600)))
    val beforeEdit = Instant.now().toEpochMilli()
    reminderRepository.upsert(reminder(id).copy(name = "Editado"))
    val edited = reminders.rows.getValue(id)

    assertVersionBetween(beforeEdit, Instant.now().toEpochMilli(), edited.updatedAt)
    assertEquals("Editado", edited.name)
    assertEquals("UPDATE", queueDao.rows.last().operation)
    assertEquals(edited.toSyncPayload(), queueDao.rows.last().payload)
    assertEquals(2, queueDao.rows.size)
  }

  @Test
  fun `enabled carimba entidade existente e preserva configuracao personalizada no payload`() = runTest {
    val original = reminder().toEntity().copy(updatedAt = now.minusSeconds(3600))
    reminders.upsert(original)
    val before = Instant.now().toEpochMilli()

    reminderRepository.setEnabled(original.id, false)

    val saved = reminders.rows.getValue(original.id)
    assertVersionBetween(before, Instant.now().toEpochMilli(), saved.updatedAt)
    assertEquals(original.copy(enabled = false, updatedAt = saved.updatedAt), saved)
    val entry = queueDao.rows.single()
    assertEquals("reminders", entry.entity)
    assertEquals(original.id, entry.entityId)
    assertEquals("UPDATE", entry.operation)
    assertEquals(saved.toSyncPayload(), entry.payload)
    val payload = Json.parseToJsonElement(entry.payload).jsonObject
    assertEquals("false", payload["enabled"]?.jsonPrimitive?.content)
    assertEquals("water_v7", payload["channel_id"]?.jsonPrimitive?.content)
    assertFalse(payload.containsKey("updated_at"))
  }

  @Test
  fun `delete de lembrete enfileira identidade e conteudo existentes`() = runTest {
    val original = reminder().toEntity().copy(updatedAt = now)
    reminders.upsert(original)

    reminderRepository.delete(original.id)

    assertTrue(reminders.rows.isEmpty())
    val entry = queueDao.rows.single()
    assertEquals("reminders", entry.entity)
    assertEquals(original.id, entry.entityId)
    assertEquals("DELETE", entry.operation)
    assertEquals(original.toSyncPayload(), entry.payload)
  }

  @Test
  fun pluggyUpdateIsRefusedWithoutQueueEntry() = runTest {
    assertConnectorMutationRefused(EventSource.PLUGGY) { eventRepository.update(it.copy(title = "Editado")) }
  }

  @Test
  fun githubUpdateIsRefusedWithoutQueueEntry() = runTest {
    assertConnectorMutationRefused(EventSource.GITHUB) { eventRepository.update(it.copy(title = "Editado")) }
  }

  @Test
  fun pluggyConfirmationIsRefusedWithoutQueueEntry() = runTest {
    assertConnectorMutationRefused(EventSource.PLUGGY) { eventRepository.confirm(it.id) }
  }

  @Test
  fun githubConfirmationIsRefusedWithoutQueueEntry() = runTest {
    assertConnectorMutationRefused(EventSource.GITHUB) { eventRepository.confirm(it.id) }
  }

  @Test
  fun pluggyDismissalIsRefusedWithoutQueueEntry() = runTest {
    assertConnectorMutationRefused(EventSource.PLUGGY) { eventRepository.dismiss(it.id) }
  }

  @Test
  fun githubDismissalIsRefusedWithoutQueueEntry() = runTest {
    assertConnectorMutationRefused(EventSource.GITHUB) { eventRepository.dismiss(it.id) }
  }

  @Test
  fun pluggyDeletionIsRefusedWithoutQueueEntry() = runTest {
    assertConnectorMutationRefused(EventSource.PLUGGY) { eventRepository.delete(it.id) }
  }

  @Test
  fun githubDeletionIsRefusedWithoutQueueEntry() = runTest {
    assertConnectorMutationRefused(EventSource.GITHUB) { eventRepository.delete(it.id) }
  }

  @Test
  fun pluggyUpdateCannotBypassGuardByClaimingManualSource() = runTest {
    assertConnectorMutationRefused(EventSource.PLUGGY) {
      eventRepository.update(it.copy(source = EventSource.MANUAL, title = "Origem forjada"))
    }
  }

  @Test
  fun githubUpdateCannotBypassGuardByClaimingManualSource() = runTest {
    assertConnectorMutationRefused(EventSource.GITHUB) {
      eventRepository.update(it.copy(source = EventSource.MANUAL, title = "Origem forjada"))
    }
  }

  private suspend fun assertConnectorMutationRefused(source: EventSource, mutate: suspend (Event) -> Unit) {
    val original = event("connector", dedupeKey = null).copy(
      source = source, type = if (source == EventSource.PLUGGY) EventType.EXPENSE else EventType.COMMIT,
      amountCents = if (source == EventSource.PLUGGY) 1299 else null,
    )
    events.insertIgnoring(original.toEntity())
    queue.enqueue("events", "offline", SyncOperation.INSERT, "{}")
    val oldEvents = events.rows.toMap()
    val oldQueue = queueDao.rows.toList()
    var enqueueAttempts = 0
    queueDao.beforeWrite = { enqueueAttempts++ }

    val failure = runCatching { mutate(original) }.exceptionOrNull()

    assertEquals("Conector deve conservar todos os campos e sua identidade", oldEvents, events.rows)
    assertEquals("Mutação recusada não pode acrescentar nem alterar fila", oldQueue, queueDao.rows)
    assertEquals("Nem tentativa de enqueue é permitida", 0, enqueueAttempts)
    assertTrue("Recusa deve ser explícita ou inofensiva", failure == null || failure is IllegalStateException || failure is IllegalArgumentException)
  }

  @Test
  fun restorePreservesPendingVoiceSleepAndEveryOriginalStatusWithoutEnqueue() = runTest {
    val stateDao = FlowRestoreDao()
    stateDao.saveState(RestoreStateEntity(ownerId = RestoreFixtures.owner, phase = RestorePhase.EVENTS))
    val restoreDao = object : RestoreDao by stateDao {
      override suspend fun eventById(id: String): EventEntity? = events.byId(id)
      override suspend fun eventByDedupe(key: String): EventEntity? = events.byDedupeKey(key)
      override suspend fun insertEvent(row: EventEntity) { check(events.insertIgnoring(row) != -1L) }
      override suspend fun updateEvent(row: EventEntity) { events.update(row) }
    }
    val writer = RoomRestoreWriter(restoreDao, queueDao, RestoreMergePolicy(), clock, ::inTransaction)
    val originals = EventStatus.entries.map { status ->
      event("sleep-${status.wire}", dedupeKey = null).copy(
        source = EventSource.VOICE, type = EventType.SLEEP, status = status,
        title = "Sono", quantity = 7.5, unit = "h",
      ).toEntity()
    }.sortedBy { it.id }
    queueDao.beforeWrite = { error("Restauração não pode confirmar nem enfileirar o sono") }

    writer.applyPage(RestoreTable.EVENTS, RestorePageResult.Page(
      originals.map { RestoreFixtures.remote(it) }, originals.last().id,
    ), RestoreFixtures.owner)

    assertEquals(originals.associateBy { it.id }, events.rows)
    assertEquals(EventStatus.PENDING, eventRepository.byId("sleep-pending")?.status)
    assertEquals(EventStatus.CONFIRMED, eventRepository.byId("sleep-confirmed")?.status)
    assertEquals(EventStatus.DISMISSED, eventRepository.byId("sleep-dismissed")?.status)
    assertEquals(originals.last().id, stateDao.state()?.lastId)
    assertTrue(queueDao.rows.isEmpty())
    assertTrue(stateDao.observeIssues().first().isEmpty())
  }

  private fun assertVersionBetween(from: Long, to: Long, actual: Instant?) {
    assertNotNull("Escrita local precisa de updated_at", actual)
    assertTrue("Carimbo precisa representar esta escrita", actual!!.toEpochMilli() in from..to)
  }
}
