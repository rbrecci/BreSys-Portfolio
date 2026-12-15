package com.saker.bresys.core.data

import com.saker.bresys.core.remote.RestorePageResult
import com.saker.bresys.core.remote.RestoreRow
import com.saker.bresys.core.remote.RestoreTable
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class RoomRestoreWriterTest {
  private val now = RestoreFixtures.now
  private val owner = RestoreFixtures.owner
  private val clock = Clock.fixed(now, ZoneOffset.UTC)
  private val dao = WriterRestoreDao()
  private val queueDao = FakeSyncQueueDao()
  private val queue = RoomSyncQueue(queueDao, clock)
  private var transactions = 0
  private var beforeTransaction: suspend () -> Unit = {}
  private val writer = RoomRestoreWriter(dao, queueDao, RestoreMergePolicy(), clock, ::inTransaction)

  private suspend fun inTransaction(block: suspend () -> Unit) {
    beforeTransaction()
    transactions++
    val events = dao.events.toMap()
    val reminders = dao.reminders.toMap()
    val logs = dao.logs.toMap()
    val items = dao.items.toMap()
    val rules = dao.rules.toMap()
    val issues = dao.issues.toMap()
    val state = dao.currentState
    val entries = queueDao.rows.toList()
    dao.insideTransaction = true
    try {
      block()
    } catch (error: Throwable) {
      dao.events.clear(); dao.events.putAll(events)
      dao.reminders.clear(); dao.reminders.putAll(reminders)
      dao.logs.clear(); dao.logs.putAll(logs)
      dao.items.clear(); dao.items.putAll(items)
      dao.rules.clear(); dao.rules.putAll(rules)
      dao.issues.clear(); dao.issues.putAll(issues)
      dao.currentState = state
      queueDao.rows.clear(); queueDao.rows.addAll(entries)
      throw error
    } finally {
      dao.insideTransaction = false
    }
  }

  private fun page(vararg rows: RestoreRow) = RestorePageResult.Page(rows.toList(), rows.lastOrNull()?.id)

  private fun begin(table: RestoreTable, cursor: String? = null) {
    dao.currentState = RestoreStateEntity(
      ownerId = owner, phase = table.wire, lastId = cursor, startedAt = now.minusSeconds(60),
      lastAttemptAt = now, lastSuccessAt = now.minusSeconds(86400),
    )
  }

  private fun forbidEnqueue() {
    queueDao.beforeWrite = { error("Restauração não pode enfileirar uma única escrita") }
  }

  @Test
  fun `replay conserva entidades fila identidade e checkpoint`() = runTest {
    begin(RestoreTable.EVENTS)
    forbidEnqueue()
    val row = RestoreFixtures.event()
    val page = page(RestoreFixtures.remote(row))

    writer.applyPage(RestoreTable.EVENTS, page, owner)
    val afterFirst = dao.currentState
    writer.applyPage(RestoreTable.EVENTS, page, owner)

    assertEquals(mapOf(row.id to row), dao.events)
    assertTrue(queueDao.rows.isEmpty())
    assertEquals(row.id, dao.currentState?.lastId)
    assertEquals(afterFirst, dao.currentState)
    assertEquals(2, transactions)
    assertTrue(dao.issues.isEmpty())
  }

  @Test
  fun `falha na segunda linha desfaz entidade fila pendencia e checkpoint da primeira`() = runTest {
    begin(RestoreTable.EVENTS, "previous")
    val original = RestoreFixtures.event("a", now.minusSeconds(60))
    dao.events[original.id] = original
    val issue = RestoreIssueEntity("events", original.id, "other", "Colisão anterior", now.minusSeconds(120))
    dao.issues[issue.entity to issue.remoteId] = issue
    queueDao.insert(RestoreFixtures.entry(1, original).toEntity())
    val entries = queueDao.rows.toList()
    val initialState = dao.currentState
    val failure = IOException("Falha na segunda linha")
    dao.failOnWrite = 2
    dao.writeFailure = failure
    forbidEnqueue()

    val thrown = runCatching {
      writer.applyPage(RestoreTable.EVENTS, page(
        RestoreFixtures.remote(original.copy(title = "Remoto", updatedAt = now)),
        RestoreFixtures.remote(RestoreFixtures.event("b")),
      ), owner)
    }.exceptionOrNull()

    assertSame(failure, thrown)
    assertEquals(2, dao.writes)
    assertEquals(mapOf(original.id to original), dao.events)
    assertEquals(entries, queueDao.rows)
    assertEquals(mapOf((issue.entity to issue.remoteId) to issue), dao.issues)
    assertEquals(initialState, dao.currentState)
    assertEquals(1, transactions)
  }

  @Test
  fun `edicao offline entre HTTP e transacao participa da comparacao e nao e superada`() = runTest {
    begin(RestoreTable.EVENTS)
    val old = RestoreFixtures.event(at = now.minusSeconds(60))
    val received = RestoreFixtures.remote(old.copy(title = "HTTP", updatedAt = now))
    dao.events[old.id] = old
    queueDao.insert(RestoreFixtures.entry(1, old).toEntity())
    val edited = old.copy(title = "Offline durante HTTP", updatedAt = now.plusSeconds(60))
    beforeTransaction = {
      dao.events[edited.id] = edited
      queueDao.insert(RestoreFixtures.entry(2, edited).toEntity())
      beforeTransaction = {}
      forbidEnqueue()
    }

    writer.applyPage(RestoreTable.EVENTS, page(received), owner)

    assertEquals(edited, dao.events[old.id])
    assertEquals(SyncState.SUPERSEDED.name, queueDao.rows[0].state)
    assertEquals(SyncState.PENDING.name, queueDao.rows[1].state)
    assertEquals(edited.toSyncPayload(), queue.pending().single().payload)
    assertEquals(old.id, dao.currentState?.lastId)
    assertEquals(1, transactions)
    assertTrue(dao.issues.isEmpty())
  }

  @Test
  fun `mais de 200 entradas da identidade sao neutralizadas sem tocar DELETE SYNCED ou outra identidade`() = runTest {
    begin(RestoreTable.EVENTS)
    val old = RestoreFixtures.event(at = now.minusSeconds(60))
    dao.events[old.id] = old
    repeat(205) { index ->
      queueDao.insert(RestoreFixtures.entry(index.toLong() + 1, old,
        state = if (index % 2 == 0) SyncState.PENDING else SyncState.CONFLICT).toEntity())
    }
    val protected = listOf(
      RestoreFixtures.entry(206, old, state = SyncState.SYNCED),
      RestoreFixtures.entry(207, old, operation = SyncOperation.DELETE),
      RestoreFixtures.entry(208, old.copy(id = "other")),
      RestoreFixtures.entry(209, old).copy(entity = "reminders"),
      RestoreFixtures.entry(210, old, state = SyncState.SUPERSEDED),
    )
    protected.forEach { queueDao.insert(it.toEntity()) }
    val beforeProtected = queueDao.rows.drop(205)
    val winner = old.copy(title = "Vencedor remoto", updatedAt = now)
    forbidEnqueue()

    writer.applyPage(RestoreTable.EVENTS, page(RestoreFixtures.remote(winner)), owner)

    assertEquals(winner, dao.events[old.id])
    assertEquals(210, queueDao.rows.size)
    assertTrue(queueDao.rows.take(205).all { it.state == "SUPERSEDED" && !it.lastError.isNullOrBlank() })
    assertEquals(beforeProtected, queueDao.rows.drop(205))
    assertTrue(queueDao.rows.take(205).all { it.attempts == 2 })
  }

  @Test
  fun `pai ausente inclusive apagado com DELETE SYNCED conserva tombstone e cria pendencia`() = runTest {
    begin(RestoreTable.REMINDER_LOGS)
    val log = RestoreFixtures.log()
    val tombstone = RestoreFixtures.entry(1, RestoreFixtures.event(), SyncState.SYNCED, SyncOperation.DELETE)
      .copy(entity = "reminders", entityId = log.reminderId, payload = "{}")
    queueDao.insert(tombstone.toEntity())
    val entries = queueDao.rows.toList()
    forbidEnqueue()

    writer.applyPage(RestoreTable.REMINDER_LOGS, page(RestoreFixtures.remote(log)), owner)

    assertTrue(dao.logs.isEmpty())
    assertTrue(dao.reminders.isEmpty())
    assertEquals(entries, queueDao.rows)
    assertEquals(log.id, dao.currentState?.lastId)
    val issue = dao.issues.getValue("reminder_logs" to log.id)
    assertTrue(issue.reason.isNotBlank())
    assertEquals(now, issue.seenAt)
  }

  @Test
  fun `evento referenciado ausente nao e zerado para inserir log`() = runTest {
    begin(RestoreTable.REMINDER_LOGS)
    val reminder = RestoreFixtures.reminder()
    dao.reminders[reminder.id] = reminder
    val log = RestoreFixtures.log().copy(eventId = "missing")
    forbidEnqueue()

    writer.applyPage(RestoreTable.REMINDER_LOGS, page(RestoreFixtures.remote(log)), owner)

    assertTrue(dao.logs.isEmpty())
    assertTrue(dao.issues.getValue("reminder_logs" to log.id).reason.isNotBlank())
    assertTrue(queueDao.rows.isEmpty())
    assertEquals(log.id, dao.currentState?.lastId)
  }

  @Test
  fun `SUPERSEDED nao volta por reenfileirar conflitos e nao e contabilizado como enviado`() = runTest {
    begin(RestoreTable.EVENTS)
    val old = RestoreFixtures.event(at = now.minusSeconds(60))
    dao.events[old.id] = old
    queueDao.insert(RestoreFixtures.entry(1, old, SyncState.CONFLICT).toEntity())
    queueDao.insert(RestoreFixtures.entry(2, old.copy(id = "other"), SyncState.CONFLICT).toEntity())
    forbidEnqueue()

    writer.applyPage(RestoreTable.EVENTS, page(RestoreFixtures.remote(old.copy(updatedAt = now))), owner)
    val superseded = queueDao.rows.first()
    assertEquals("SUPERSEDED", superseded.state)
    assertEquals(1, queue.requeueConflicts())

    assertEquals(superseded, queueDao.rows.first())
    assertEquals(listOf("other"), queue.pending().map { it.entityId })
    assertEquals(1, queue.observePendingCount().first())
    assertEquals(0, queue.observeConflictCount().first())
    assertTrue(queueDao.synced.isEmpty())
  }

  @Test
  fun `tres tabelas importam sem um unico enqueue e log novo nao promete alarme local`() = runTest {
    val reminder = RestoreFixtures.reminder()
    val event = RestoreFixtures.event().copy(status = "pending")
    val log = RestoreFixtures.log().copy(eventId = event.id, outcome = "acted", actedAt = now)
    forbidEnqueue()

    begin(RestoreTable.REMINDERS)
    writer.applyPage(RestoreTable.REMINDERS, page(RestoreFixtures.remote(reminder)), owner)
    begin(RestoreTable.EVENTS)
    writer.applyPage(RestoreTable.EVENTS, page(RestoreFixtures.remote(event)), owner)
    begin(RestoreTable.REMINDER_LOGS)
    writer.applyPage(RestoreTable.REMINDER_LOGS, page(RestoreFixtures.remote(log)), owner)

    assertEquals(mapOf(reminder.id to reminder), dao.reminders)
    assertEquals(mapOf(event.id to event), dao.events)
    assertEquals(mapOf(log.id to log.copy(localAlarmExpected = false)), dao.logs)
    assertTrue(queueDao.rows.isEmpty())
    assertTrue(dao.issues.isEmpty())
    assertEquals(3, transactions)
  }

  @Test
  fun `update de log preserva identidade e expectativa local existente`() = runTest {
    begin(RestoreTable.REMINDER_LOGS)
    val reminder = RestoreFixtures.reminder()
    dao.reminders[reminder.id] = reminder
    val local = RestoreFixtures.log(at = now.minusSeconds(60)).copy(localAlarmExpected = true)
    dao.logs[local.id] = local
    val remote = local.copy(outcome = "fired", firedAt = now, updatedAt = now)
    forbidEnqueue()

    writer.applyPage(RestoreTable.REMINDER_LOGS, page(RestoreFixtures.remote(remote)), owner)

    assertEquals(mapOf(local.id to remote), dao.logs)
    assertTrue(dao.logs.getValue(local.id).localAlarmExpected)
    assertTrue(queueDao.rows.isEmpty())
  }

  @Test
  fun `legacy igual hidrata versao sem alterar conteudo nem fila`() = runTest {
    begin(RestoreTable.REMINDERS)
    val local = RestoreFixtures.reminder(at = null)
    dao.reminders[local.id] = local
    val remote = local.copy(updatedAt = now)
    forbidEnqueue()

    writer.applyPage(RestoreTable.REMINDERS, page(RestoreFixtures.remote(remote)), owner)

    assertEquals(mapOf(local.id to remote), dao.reminders)
    assertTrue(queueDao.rows.isEmpty())
    assertTrue(dao.issues.isEmpty())
  }

  @Test
  fun `eventos distintos com dedupe nula coexistem sem perder identidade`() = runTest {
    begin(RestoreTable.EVENTS)
    val first = RestoreFixtures.event("a")
    val second = RestoreFixtures.event("b")
    dao.events[first.id] = first
    forbidEnqueue()

    writer.applyPage(RestoreTable.EVENTS, page(RestoreFixtures.remote(second)), owner)

    assertEquals(mapOf(first.id to first, second.id to second), dao.events)
    assertTrue(dao.issues.isEmpty())
    assertTrue(queueDao.rows.isEmpty())
  }

  @Test
  fun `persistencia normaliza instantes para millis UTC sem confirmar status`() = runTest {
    begin(RestoreTable.EVENTS)
    val row = RestoreFixtures.event().copy(status = "pending")
    val remote = RestoreFixtures.remote(row).copy(
      occurredAt = "2026-10-17T09:00:00.123456-03:00",
      createdAt = "2026-10-17T09:00:00.234567-03:00",
      updatedAt = "2026-10-17T09:00:00.345678-03:00",
    )
    forbidEnqueue()

    writer.applyPage(RestoreTable.EVENTS, page(remote), owner)

    assertEquals(row.copy(
      occurredAt = now.plusMillis(123), createdAt = now.plusMillis(234), updatedAt = now.plusMillis(345),
    ), dao.events[row.id])
    assertTrue(queueDao.rows.isEmpty())
  }

  @Test
  fun `dedupe colidida vira pendencia duravel e linha independente continua com cursor remoto`() = runTest {
    begin(RestoreTable.EVENTS)
    val local = RestoreFixtures.event("local").copy(dedupeKey = "same")
    dao.events[local.id] = local
    val collision = local.copy(id = "remote")
    val independent = RestoreFixtures.event("z")
    forbidEnqueue()

    writer.applyPage(RestoreTable.EVENTS, page(RestoreFixtures.remote(collision), RestoreFixtures.remote(independent)), owner)

    assertEquals(mapOf(local.id to local, independent.id to independent), dao.events)
    val issue = dao.issues.getValue("events" to collision.id)
    assertEquals(local.id, issue.localId)
    assertTrue(issue.reason.isNotBlank())
    assertEquals(now, issue.seenAt)
    assertEquals(independent.id, dao.currentState?.lastId)
    assertTrue(queueDao.rows.isEmpty())
  }

  @Test
  fun `slot colidido nao substitui PK nem proveniencia`() = runTest {
    begin(RestoreTable.REMINDER_LOGS)
    val reminder = RestoreFixtures.reminder()
    dao.reminders[reminder.id] = reminder
    val local = RestoreFixtures.log("local")
    dao.logs[local.id] = local
    val remote = local.copy(id = "remote")
    forbidEnqueue()

    writer.applyPage(RestoreTable.REMINDER_LOGS, page(RestoreFixtures.remote(remote)), owner)

    assertEquals(mapOf(local.id to local), dao.logs)
    assertEquals(local.id, dao.issues.getValue("reminder_logs" to remote.id).localId)
    assertTrue(queueDao.rows.isEmpty())
  }

  @Test
  fun `linha conciliada remove so sua pendencia e linha invalida ainda avanca cursor remoto`() = runTest {
    begin(RestoreTable.EVENTS)
    val row = RestoreFixtures.event("a")
    val prior = RestoreIssueEntity("events", row.id, null, "Falha anterior", now.minusSeconds(60))
    val keep = prior.copy(remoteId = "unseen")
    dao.issues[prior.entity to prior.remoteId] = prior
    dao.issues[keep.entity to keep.remoteId] = keep
    forbidEnqueue()

    writer.applyPage(RestoreTable.EVENTS, page(RestoreFixtures.remote(row), RestoreRow.Invalid("z", "Contrato inválido")), owner)

    assertEquals(mapOf(row.id to row), dao.events)
    assertFalse(dao.issues.containsKey("events" to row.id))
    assertEquals(keep, dao.issues[keep.entity to keep.remoteId])
    assertTrue(dao.issues.getValue("events" to "z").reason.isNotBlank())
    assertEquals("z", dao.currentState?.lastId)
    assertEquals(now.minusSeconds(86400), dao.currentState?.lastSuccessAt)
  }

  @Test
  fun `exclusao local SYNCED impede ressuscitar evento e conserva fila`() = runTest {
    begin(RestoreTable.EVENTS)
    val row = RestoreFixtures.event()
    queueDao.insert(RestoreFixtures.entry(1, row, SyncState.SYNCED, SyncOperation.DELETE).toEntity())
    val entries = queueDao.rows.toList()
    forbidEnqueue()

    writer.applyPage(RestoreTable.EVENTS, page(RestoreFixtures.remote(row)), owner)

    assertTrue(dao.events.isEmpty())
    assertEquals(entries, queueDao.rows)
    assertEquals(row.id, dao.currentState?.lastId)
    assertTrue(dao.issues.isEmpty())
  }

  @Test
  fun `item arquivado entra arquivado e o replay nao o ressuscita`() = runTest {
    begin(RestoreTable.ITEMS)
    forbidEnqueue()
    val archived = RestoreFixtures.item().copy(kind = "tipo_futuro", archivedAt = now)
    val page = page(RestoreFixtures.remote(archived))

    writer.applyPage(RestoreTable.ITEMS, page, owner)
    writer.applyPage(RestoreTable.ITEMS, page, owner)

    assertEquals(mapOf(archived.id to archived), dao.items)
    assertTrue(queueDao.rows.isEmpty())
    assertTrue(dao.issues.isEmpty())
  }

  @Test
  fun `item vivo no remoto mais antigo nao desarquiva o local`() = runTest {
    begin(RestoreTable.ITEMS)
    val remote = RestoreFixtures.item(at = now.minusSeconds(10))
    val local = remote.copy(archivedAt = now, updatedAt = now)
    dao.items[local.id] = local
    queueDao.insert(SyncEntry(1, "items", local.id, SyncOperation.UPDATE, local.toSyncPayload(), SyncState.PENDING, 0, null, now).toEntity())
    forbidEnqueue()

    writer.applyPage(RestoreTable.ITEMS, page(RestoreFixtures.remote(remote)), owner)

    assertEquals(mapOf(local.id to local), dao.items)
  }

  @Test
  fun `item arquivado no servidor atualiza o local vivo mais antigo`() = runTest {
    begin(RestoreTable.ITEMS)
    forbidEnqueue()
    val local = RestoreFixtures.item(at = now.minusSeconds(10))
    dao.items[local.id] = local
    val remote = local.copy(archivedAt = now, updatedAt = now)

    writer.applyPage(RestoreTable.ITEMS, page(RestoreFixtures.remote(remote)), owner)

    assertEquals(mapOf(remote.id to remote), dao.items)
  }

  @Test
  fun `item com data invalida vira pendencia com motivo e nao impede o vizinho`() = runTest {
    begin(RestoreTable.ITEMS)
    forbidEnqueue()
    val good = RestoreFixtures.item("item-2")

    writer.applyPage(RestoreTable.ITEMS, page(
      RestoreRow.Invalid("item-1", "Campos da linha incompatíveis com o contrato de restauração"),
      RestoreFixtures.remote(good),
    ), owner)

    assertEquals(mapOf(good.id to good), dao.items)
    val issue = dao.issues.getValue("items" to "item-1")
    assertEquals("Campos da linha incompatíveis com o contrato de restauração", issue.reason)
  }

  @Test
  fun `regra restaurada grava sem entrada de envio e o replay nao enfileira`() = runTest {
    begin(RestoreTable.RULES)
    forbidEnqueue()
    val rule = RestoreFixtures.rule()
    val page = page(RestoreFixtures.remote(rule))

    writer.applyPage(RestoreTable.RULES, page, owner)
    writer.applyPage(RestoreTable.RULES, page, owner)

    assertEquals(mapOf(rule.id to rule), dao.rules)
    assertNull(dao.rules.getValue(rule.id).queueEntryId)
    assertTrue(queueDao.rows.isEmpty())
    assertTrue(dao.issues.isEmpty())
  }

  @Test
  fun `regra local pendente mais nova vence o remoto mais antigo e a fila fica`() = runTest {
    begin(RestoreTable.RULES)
    val remote = RestoreFixtures.rule(at = now.minusSeconds(10)).copy(action = mapOf("set_category" to "lazer"))
    val local = RestoreFixtures.rule(queueEntryId = 1)
    dao.rules[local.id] = local
    queueDao.insert(SyncEntry(1, "rules", local.id, SyncOperation.INSERT, RestoreFixtures.RULE_QUEUE_PAYLOAD, SyncState.PENDING, 0, null, now).toEntity())
    val entries = queueDao.rows.toList()
    forbidEnqueue()

    writer.applyPage(RestoreTable.RULES, page(RestoreFixtures.remote(remote)), owner)

    assertEquals(mapOf(local.id to local), dao.rules)
    assertEquals(entries, queueDao.rows)
    assertTrue(dao.issues.isEmpty())
  }

  @Test
  fun `regra desabilitada no servidor atualiza o local vivo mais antigo e zera o vinculo com a fila`() = runTest {
    begin(RestoreTable.RULES)
    forbidEnqueue()
    val local = RestoreFixtures.rule(at = now.minusSeconds(10), queueEntryId = 9)
    dao.rules[local.id] = local
    val remote = local.copy(enabled = false, updatedAt = now, queueEntryId = null)

    writer.applyPage(RestoreTable.RULES, page(RestoreFixtures.remote(remote)), owner)

    assertEquals(mapOf(remote.id to remote), dao.rules)
  }

  @Test
  fun `regra com match invalido vira pendencia com motivo e nao impede a vizinha`() = runTest {
    begin(RestoreTable.RULES)
    forbidEnqueue()
    val good = RestoreFixtures.rule("rule-2")

    writer.applyPage(RestoreTable.RULES, page(
      RestoreRow.Invalid("rule-1", "Campos da linha incompatíveis com o contrato de restauração"),
      RestoreFixtures.remote(good),
    ), owner)

    assertEquals(mapOf(good.id to good), dao.rules)
    val issue = dao.issues.getValue("rules" to "rule-1")
    assertEquals("Campos da linha incompatíveis com o contrato de restauração", issue.reason)
  }

  @Test
  fun `checkpoint e dono vinculados nao sao misturados com outro usuario`() = runTest {
    begin(RestoreTable.EVENTS, "previous")
    val state = dao.currentState
    forbidEnqueue()

    val thrown = runCatching {
      writer.applyPage(RestoreTable.EVENTS, page(RestoreFixtures.remote(RestoreFixtures.event())), "another-owner")
    }.exceptionOrNull()

    assertTrue(thrown is IllegalStateException || thrown is IllegalArgumentException)
    assertEquals(state, dao.currentState)
    assertTrue(dao.events.isEmpty())
    assertTrue(queueDao.rows.isEmpty())
  }
}

private class WriterRestoreDao : RestoreDao {
  val events = linkedMapOf<String, EventEntity>()
  val reminders = linkedMapOf<String, ReminderEntity>()
  val logs = linkedMapOf<String, ReminderLogEntity>()
  val items = linkedMapOf<String, ItemEntity>()
  val rules = linkedMapOf<String, RuleEntity>()
  val issues = linkedMapOf<Pair<String, String>, RestoreIssueEntity>()
  var currentState: RestoreStateEntity? = null
  var insideTransaction = false
  var writes = 0
  var failOnWrite: Int? = null
  var writeFailure: Throwable = IOException("Falha de escrita")

  private fun checkTransaction() { check(insideTransaction) { "Estado deve ser relido dentro da transação" } }
  private fun beforeWrite() {
    checkTransaction()
    writes++
    if (writes == failOnWrite) throw writeFailure
  }

  override suspend fun eventById(id: String): EventEntity? { checkTransaction(); return events[id] }
  override suspend fun eventByDedupe(key: String): EventEntity? {
    checkTransaction()
    return events.values.firstOrNull { it.dedupeKey == key }
  }
  override suspend fun reminderById(id: String): ReminderEntity? { checkTransaction(); return reminders[id] }
  override suspend fun logById(id: String): ReminderLogEntity? { checkTransaction(); return logs[id] }
  override suspend fun logBySlot(reminderId: String, at: Instant): ReminderLogEntity? {
    checkTransaction()
    return logs.values.firstOrNull { it.reminderId == reminderId && it.scheduledAt.toEpochMilli() == at.toEpochMilli() }
  }
  override suspend fun insertEvent(row: EventEntity) {
    beforeWrite()
    check(row.id !in events)
    check(row.dedupeKey == null || events.values.none { it.dedupeKey == row.dedupeKey })
    events[row.id] = row
  }
  override suspend fun updateEvent(row: EventEntity) {
    beforeWrite()
    check(row.dedupeKey == null || events.values.none { it.id != row.id && it.dedupeKey == row.dedupeKey })
    if (row.id in events) events[row.id] = row
  }
  override suspend fun insertReminder(row: ReminderEntity) {
    beforeWrite()
    check(row.id !in reminders)
    reminders[row.id] = row
  }
  override suspend fun updateReminder(row: ReminderEntity) {
    beforeWrite()
    if (row.id in reminders) reminders[row.id] = row
  }
  private fun checkLog(row: ReminderLogEntity) {
    check(row.reminderId in reminders)
    check(logs.values.none {
      it.id != row.id && it.reminderId == row.reminderId && it.scheduledAt.toEpochMilli() == row.scheduledAt.toEpochMilli()
    })
  }
  override suspend fun insertLog(row: ReminderLogEntity) {
    beforeWrite()
    check(row.id !in logs)
    checkLog(row)
    logs[row.id] = row
  }
  override suspend fun updateLog(row: ReminderLogEntity) {
    beforeWrite()
    checkLog(row)
    if (row.id in logs) logs[row.id] = row
  }
  override suspend fun itemById(id: String): ItemEntity? { checkTransaction(); return items[id] }
  override suspend fun insertItem(row: ItemEntity) {
    beforeWrite()
    check(row.id !in items)
    items[row.id] = row
  }
  override suspend fun updateItem(row: ItemEntity) {
    beforeWrite()
    if (row.id in items) items[row.id] = row
  }
  override suspend fun ruleById(id: String): RuleEntity? { checkTransaction(); return rules[id] }
  override suspend fun insertRule(row: RuleEntity) {
    beforeWrite()
    check(row.id !in rules)
    rules[row.id] = row
  }
  override suspend fun updateRule(row: RuleEntity) {
    beforeWrite()
    if (row.id in rules) rules[row.id] = row
  }
  override suspend fun state(): RestoreStateEntity? { checkTransaction(); return currentState }
  override suspend fun saveState(state: RestoreStateEntity) { checkTransaction(); currentState = state }
  override suspend fun insertInitialState(state: RestoreStateEntity) {
    checkTransaction()
    if (currentState == null) currentState = state
  }
  override suspend fun saveIssue(issue: RestoreIssueEntity) {
    checkTransaction()
    issues[issue.entity to issue.remoteId] = issue
  }
  override suspend fun removeIssue(entity: String, remoteId: String) {
    checkTransaction()
    issues.remove(entity to remoteId)
  }
  override suspend fun baseContents(): RestoreBaseContents = error("Fora deste teste")
  override fun observeState(): Flow<RestoreStateEntity?> = flowOf(currentState)
  override fun observeIssues(): Flow<List<RestoreIssueEntity>> = flowOf(issues.values.sortedWith(compareBy({ it.entity }, { it.remoteId })))
  override fun observeIssueCount(): Flow<Int> = flowOf(issues.size)
}
