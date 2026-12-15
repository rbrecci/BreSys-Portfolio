package com.saker.bresys.core.data

import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.notify.DefaultNextFireCalculator
import com.saker.bresys.core.notify.EscalationLevel
import com.saker.bresys.core.notify.Notifier
import com.saker.bresys.core.notify.ReminderScheduling
import com.saker.bresys.core.remote.*
import com.saker.bresys.feature.FakeEventRepository
import com.saker.bresys.feature.FakeReminderRepository
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test

class RestoreFlowTest {
  private val now = RestoreFixtures.now
  private val owner = RestoreFixtures.owner
  private val clock = Clock.fixed(now, ZoneOffset.UTC)
  private val next = now.plusSeconds(30 * 60)
  private val reminder = RestoreFixtures.reminder()
  private val event = RestoreFixtures.event().copy(type = "sleep", source = "voice", status = "pending")
  private val log = RestoreFixtures.log().copy(eventId = event.id)
  private val item = RestoreFixtures.item().copy(kind = "tipo_futuro")
  private val rule = RestoreFixtures.rule()

  private inner class Fixture {
    val dao = FlowRestoreDao()
    val queueDao = FakeSyncQueueDao()
    val queue = RoomSyncQueue(queueDao, clock)
    val mutex = Mutex()
    val source = FlowSource(mapOf(
      RestoreTable.REMINDERS to listOf(RestoreFixtures.remote(reminder)),
      RestoreTable.EVENTS to listOf(RestoreFixtures.remote(event)),
      RestoreTable.REMINDER_LOGS to listOf(RestoreFixtures.remote(log)),
      RestoreTable.ITEMS to listOf(RestoreFixtures.remote(item)),
      RestoreTable.RULES to listOf(RestoreFixtures.remote(rule)),
    ))
    val alarms = linkedMapOf<String, Instant>()
    val calls = mutableListOf<String>()
    val importQueueSnapshots = mutableListOf<List<SyncEntryEntity>>()
    var afterRegister: () -> Unit = {}
    var beforeScheduling: () -> Unit = {}
    var enqueues = 0
    val reminders = object : ReminderRepository by FakeReminderRepository() {
      override fun observeAll(): Flow<List<Reminder>> = flowOf(dao.reminders.values.sortedBy { it.name }.map { it.toDomain() })
      override fun observeEnabled(): Flow<List<Reminder>> = flowOf(dao.reminders.values.filter { it.enabled }.sortedBy { it.name }.map { it.toDomain() })
      override suspend fun byId(id: String): Reminder? = dao.reminders[id]?.toDomain()
    }
    val events = object : EventRepository by FakeEventRepository() {
      override suspend fun lastOccurrenceAt(type: EventType): Instant? = dao.events.values
        .filter { it.type == type.wire && it.status == EventStatus.CONFIRMED.wire }.maxOfOrNull { it.occurredAt }
    }
    val logs = RoomReminderLogRepository(dao.logDao, queue, clock) { it() }
    val notifier = object : Notifier {
      override fun ensureChannel(reminder: Reminder) { calls += "channel:${reminder.id}" }
      override fun notifyReminder(reminder: Reminder, scheduledAt: Instant, escalation: EscalationLevel): Unit =
        error("Restauração não deve notificar histórico")
      override fun cancelReminder(reminderId: String): Unit = error("Fora deste percurso")
      override fun channelVibrationEnabled(reminder: Reminder): Boolean = true
    }

    init {
      queueDao.beforeWrite = {
        assertEquals("Importação não pode chamar enqueue", RestorePhase.SCHEDULING, dao.current.value?.phase)
        enqueues++
      }
    }

    fun scheduler() = ReminderScheduling(
      reminders, logs, events, DefaultNextFireCalculator(ZoneOffset.UTC), notifier, clock,
      cancelAlarm = { id -> calls += "cancel:$id"; alarms.remove(id); Unit },
      registerAlarm = { id, at ->
        assertEquals(RestorePhase.SCHEDULING, dao.current.value?.phase)
        assertTrue(dao.logDao.slots.any { it.reminderId == id && it.scheduledAt == at && it.localAlarmExpected })
        calls += "register:$id"
        alarms[id] = at
        afterRegister()
      },
    )

    fun coordinator(
      remote: RemoteSource = source,
      authRejected: () -> Boolean = { false },
      getOwner: suspend () -> String? = { owner },
    ): RestoreCoordinator {
      val scheduler = scheduler()
      return composeRestoreCoordinator(
        source = remote, dao = dao, queueDao = queueDao, ownerId = getOwner, clock = clock, mutex = mutex,
        authRejected = authRejected,
        inTransaction = { block ->
          assertTrue("Escritor deve compartilhar o mutex da subida", mutex.isLocked)
          val before = queueDao.rows.toList()
          block()
          assertEquals("Aplicação da descida não produz eco", before, queueDao.rows)
          importQueueSnapshots += queueDao.rows.toList()
        },
        finalizeScheduling = {
          assertEquals(RestorePhase.SCHEDULING, dao.current.value?.phase)
          assertEquals(setOf(reminder.id), dao.reminders.keys)
          assertEquals(event, dao.events[event.id])
          assertEquals(log.copy(localAlarmExpected = false), dao.logDao.slots.single { it.id == log.id })
          assertEquals(item, dao.items[item.id])
          assertEquals(rule, dao.rules[rule.id])
          beforeScheduling()
          scheduler.restoreSchedules()
        },
      )
    }
  }

  @Test
  fun emptyBaseRestoresFiveTablesInOrderWithoutEchoThenSchedules() = runTest {
    val f = Fixture()
    assertEquals(RestoreBaseContents(), f.dao.baseContents())
    assertEquals(RestorePhase.PENDING, f.dao.current.value?.phase)
    f.beforeScheduling = {
      assertEquals(0, f.enqueues)
      assertTrue(f.queueDao.rows.isEmpty())
      assertEquals(5, f.importQueueSnapshots.size)
      assertNull(f.dao.current.value?.lastSuccessAt)
    }

    assertEquals(RestoreCycleResult.SUCCESS, f.coordinator().run())

    assertEquals(listOf(
      RestoreTable.REMINDERS to null, RestoreTable.REMINDERS to reminder.id,
      RestoreTable.EVENTS to null, RestoreTable.EVENTS to event.id,
      RestoreTable.REMINDER_LOGS to null, RestoreTable.REMINDER_LOGS to log.id,
      RestoreTable.ITEMS to null, RestoreTable.ITEMS to item.id,
      RestoreTable.RULES to null, RestoreTable.RULES to rule.id,
    ), f.source.calls)
    assertEquals(RestorePhase.COMPLETE, f.dao.current.value?.phase)
    assertEquals(now, f.dao.current.value?.lastSuccessAt)
    assertEquals(owner, f.dao.current.value?.ownerId)
    assertEquals(mapOf(reminder.id to next), f.alarms)
    assertEquals(listOf("channel:water", "cancel:water", "register:water"), f.calls)
    assertEquals(1, f.enqueues)
    assertEquals("reminder_logs", f.queueDao.rows.single().entity)
    assertEquals("INSERT", f.queueDao.rows.single().operation)
    assertEquals(f.dao.logDao.slots.single { it.scheduledAt == next }.id, f.queueDao.rows.single().entityId)
    assertEquals(0, f.dao.logDao.discardCalls)
    assertEquals(0, f.dao.logDao.deleteCalls)
  }

  @Test
  fun offlineQueueSurvivesImportAndOnlySchedulingAddsItsOwnSlot() = runTest {
    val f = Fixture()
    val offline = RestoreFixtures.event("offline").copy(title = "Registro offline")
    f.dao.events[offline.id] = offline
    val onEnqueue = f.queueDao.beforeWrite
    f.queueDao.beforeWrite = {}
    f.queueDao.insert(RestoreFixtures.entry(1, offline).toEntity())
    f.queueDao.insert(RestoreFixtures.entry(2, offline.copy(id = "deleted"), SyncState.SYNCED, SyncOperation.DELETE).toEntity())
    f.queueDao.beforeWrite = onEnqueue
    val queued = f.queueDao.rows.toList()
    f.enqueues = 0
    f.beforeScheduling = {
      assertEquals(queued, f.queueDao.rows)
      assertEquals(0, f.enqueues)
    }

    assertEquals(RestoreCycleResult.SUCCESS, f.coordinator().run())

    assertEquals(offline, f.dao.events[offline.id])
    assertEquals(queued, f.queueDao.rows.take(queued.size))
    assertTrue(f.importQueueSnapshots.all { it == queued })
    assertEquals(queued.size + 1, f.queueDao.rows.size)
    assertEquals(1, f.enqueues)
  }

  @Test
  fun first401RenewsExactlyOnceAndCompletesRealReadWriteSchedulePath() = runTest {
    val f = Fixture()
    val responses = ArrayDeque(listOf(
      SelectResult.Unauthorized,
      SelectResult.Success(dataJson.encodeToString(listOf(RestoreFixtures.remote(reminder)))), SelectResult.Success("[]"),
      SelectResult.Success(dataJson.encodeToString(listOf(RestoreFixtures.remote(event)))), SelectResult.Success("[]"),
      SelectResult.Success(dataJson.encodeToString(listOf(RestoreFixtures.remote(log)))), SelectResult.Success("[]"),
      SelectResult.Success(dataJson.encodeToString(listOf(RestoreFixtures.remote(item)))), SelectResult.Success("[]"),
      SelectResult.Success(dataJson.encodeToString(listOf(RestoreFixtures.remote(rule)))), SelectResult.Success("[]"),
    ))
    val requests = mutableListOf<Pair<String, String>>()
    val client = object : PostgrestClient {
      override suspend fun select(table: String, query: String, accessToken: String): SelectResult {
        requests += table to accessToken
        return responses.removeFirst()
      }
      override suspend fun upsert(table: String, body: String, accessToken: String): RemoteResult = error("Fonte não escreve")
      override suspend fun delete(table: String, id: String, accessToken: String): RemoteResult = error("Fonte não apaga")
      override suspend fun patchTransactionCategory(id: String, userId: String, body: String, accessToken: String): RemoteResult =
        error("Fonte não altera finanças")
    }
    var refreshes = 0
    val auth = object : AuthApi {
      override suspend fun signIn(email: String, password: String): AuthResult = error("Sessão já existe")
      override suspend fun refresh(refreshToken: String): AuthResult {
        assertEquals("refresh-old", refreshToken)
        refreshes++
        return AuthResult.Granted("access-new", "refresh-new", 3600, owner)
      }
    }
    val store = object : SessionStore {
      var value: StoredSession? = StoredSession("access-old", "refresh-old", now.plusSeconds(3600), owner)
      override suspend fun read(): StoredSession? = value
      override suspend fun write(session: StoredSession) { value = session }
      override suspend fun clear() { value = null }
    }
    val session = SupabaseSession(SupabaseCredentials("https://example.invalid", "anon", "test@example.invalid", "fixture"), auth, store, clock)
    val source = SupabaseRemoteSource(session, SupabaseRemoteReader(session, client))

    assertEquals(RestoreCycleResult.SUCCESS, f.coordinator(source, { session.credentialsRejected }) {
      restoreOwnerId(session)
    }.run())

    assertEquals(1, refreshes)
    assertEquals("refresh-new", store.value?.refreshToken)
    assertEquals(listOf("reminders", "reminders", "reminders", "events", "events", "reminder_logs", "reminder_logs", "items", "items", "rules", "rules"), requests.map { it.first })
    assertEquals("access-old", requests.first().second)
    assertTrue(requests.drop(1).all { it.second == "access-new" })
    assertTrue(responses.isEmpty())
    assertEquals(event, f.dao.events[event.id])
    assertEquals(RestorePhase.COMPLETE, f.dao.current.value?.phase)
    assertEquals(mapOf(reminder.id to next), f.alarms)
    assertEquals(1, f.enqueues)
  }

  private fun sessionWithoutToken(signIn: AuthResult): SupabaseSession {
    val auth = object : AuthApi {
      override suspend fun signIn(email: String, password: String): AuthResult = signIn
      override suspend fun refresh(refreshToken: String): AuthResult = error("Sem sessão guardada")
    }
    val store = object : SessionStore {
      override suspend fun read(): StoredSession? = null
      override suspend fun write(session: StoredSession) = Unit
      override suspend fun clear() = Unit
    }
    return SupabaseSession(SupabaseCredentials("https://example.invalid", "anon", "test@example.invalid", "fixture"), auth, store, clock)
  }

  private fun sourceThatMustNotRead(session: SupabaseSession): SupabaseRemoteSource {
    val client = object : PostgrestClient {
      override suspend fun select(table: String, query: String, accessToken: String): SelectResult = error("Sem sessão não há leitura")
      override suspend fun upsert(table: String, body: String, accessToken: String): RemoteResult = error("Fonte não escreve")
      override suspend fun delete(table: String, id: String, accessToken: String): RemoteResult = error("Fonte não apaga")
      override suspend fun patchTransactionCategory(id: String, userId: String, body: String, accessToken: String): RemoteResult =
        error("Fonte não altera finanças")
    }
    return SupabaseRemoteSource(session, SupabaseRemoteReader(session, client))
  }

  @Test
  fun rejectedLoginStopsInsteadOfRetryingAndKeepsTheCursor() = runTest {
    val f = Fixture()
    val session = sessionWithoutToken(AuthResult.Rejected(400, "invalid_credentials"))

    val result = f.coordinator(sourceThatMustNotRead(session), { session.credentialsRejected }) { restoreOwnerId(session) }.run()

    assertEquals(RestoreCycleResult.FAILURE, result)
    assertEquals(RestorePhase.FAILED, f.dao.current.value?.phase)
    assertNull(f.dao.current.value?.lastId)
    assertFalse(f.dao.current.value?.lastError.orEmpty().contains("invalid_credentials"))
    assertTrue(f.source.calls.isEmpty())
  }

  @Test
  fun unavailableLoginKeepsRetrying() = runTest {
    val f = Fixture()
    val session = sessionWithoutToken(AuthResult.Unavailable(IOException("Sem rede")))

    val result = f.coordinator(sourceThatMustNotRead(session), { session.credentialsRejected }) { restoreOwnerId(session) }.run()

    assertEquals(RestoreCycleResult.RETRY, result)
    assertEquals(RestorePhase.PENDING, f.dao.current.value?.phase)
    assertFalse(session.credentialsRejected)
  }

  private fun sessionWith401ThenRenewal(refresh: AuthResult, signIn: AuthResult): Pair<SupabaseSession, SupabaseRemoteSource> {
    val auth = object : AuthApi {
      override suspend fun signIn(email: String, password: String): AuthResult = signIn
      override suspend fun refresh(refreshToken: String): AuthResult = refresh
    }
    val store = object : SessionStore {
      var value: StoredSession? = StoredSession("access-old", "refresh-old", now.plusSeconds(3600), owner)
      override suspend fun read(): StoredSession? = value
      override suspend fun write(session: StoredSession) { value = session }
      override suspend fun clear() { value = null }
    }
    val session = SupabaseSession(SupabaseCredentials("https://example.invalid", "anon", "test@example.invalid", "fixture"), auth, store, clock)
    val client = object : PostgrestClient {
      var calls = 0
      override suspend fun select(table: String, query: String, accessToken: String): SelectResult {
        check(++calls == 1) { "Depois do 401 a renovação falhou, não há segunda leitura" }
        return SelectResult.Unauthorized
      }
      override suspend fun upsert(table: String, body: String, accessToken: String): RemoteResult = error("Fonte não escreve")
      override suspend fun delete(table: String, id: String, accessToken: String): RemoteResult = error("Fonte não apaga")
      override suspend fun patchTransactionCategory(id: String, userId: String, body: String, accessToken: String): RemoteResult =
        error("Fonte não altera finanças")
    }
    return session to SupabaseRemoteSource(session, SupabaseRemoteReader(session, client))
  }

  @Test
  fun renewalLostToNetworkAfter401RetriesInsteadOfFailing() = runTest {
    val f = Fixture()
    val (session, source) = sessionWith401ThenRenewal(
      refresh = AuthResult.Unavailable(IOException("Sem rede")), signIn = AuthResult.Unavailable(IOException("Sem rede")),
    )

    val result = f.coordinator(source, { session.credentialsRejected }) { restoreOwnerId(session) }.run()

    assertEquals(RestoreCycleResult.RETRY, result)
    assertEquals(RestorePhase.REMINDERS, f.dao.current.value?.phase)
    assertFalse(f.dao.current.value?.lastError.isNullOrBlank())
  }

  @Test
  fun renewalRefusedAfter401StillFails() = runTest {
    val f = Fixture()
    val (session, source) = sessionWith401ThenRenewal(
      refresh = AuthResult.Rejected(400, "refresh queimado"), signIn = AuthResult.Rejected(400, "invalid_credentials"),
    )

    val result = f.coordinator(source, { session.credentialsRejected }) { restoreOwnerId(session) }.run()

    assertEquals(RestoreCycleResult.FAILURE, result)
    assertEquals(RestorePhase.FAILED, f.dao.current.value?.phase)
  }

  @Test
  fun sessionStorageErrorBeforeFirstReadCanBeResumedManually() = runTest {
    val f = Fixture()
    var broken = true
    val getOwner: suspend () -> String? = { if (broken) throw IOException("Armazenamento da sessão indisponível") else owner }

    assertEquals(RestoreCycleResult.FAILURE, f.coordinator(getOwner = getOwner).run())
    broken = false

    assertEquals(RestoreCycleResult.SUCCESS, f.coordinator(getOwner = getOwner).run(manual = true))

    assertEquals(RestoreTable.REMINDERS, f.source.calls.first().first)
    assertEquals(RestorePhase.COMPLETE, f.dao.current.value?.phase)
  }

  @Test
  fun manualRestoreAfterRejectedLoginStartsFromTheFirstTable() = runTest {
    val f = Fixture()
    assertEquals(RestoreCycleResult.FAILURE, f.coordinator(authRejected = { true }, getOwner = { null }).run())

    assertEquals(RestoreCycleResult.SUCCESS, f.coordinator().run(manual = true))

    assertEquals(RestorePhase.COMPLETE, f.dao.current.value?.phase)
    assertEquals(RestoreTable.REMINDERS, f.source.calls.first().first)
    assertEquals(event, f.dao.events[event.id])
  }

  @Test
  fun deathBeforeSchedulingKeepsPendingAndNewCompositionResumesWithoutReadingAgain() = runTest {
    val f = Fixture()
    f.beforeScheduling = { throw FlowDeath() }
    assertTrue(runCatching { f.coordinator().run() }.exceptionOrNull() is FlowDeath)
    assertEquals(RestorePhase.SCHEDULING, f.dao.current.value?.phase)
    assertNull(f.dao.current.value?.lastSuccessAt)
    assertTrue(f.alarms.isEmpty())
    assertEquals(0, f.enqueues)
    val reads = f.source.calls.toList()
    f.beforeScheduling = {}

    assertEquals(RestoreCycleResult.SUCCESS, f.coordinator().run())

    assertEquals(reads, f.source.calls)
    assertEquals(RestorePhase.COMPLETE, f.dao.current.value?.phase)
    assertEquals(now, f.dao.current.value?.lastSuccessAt)
    assertEquals(mapOf(reminder.id to next), f.alarms)
    assertEquals(2, f.dao.logDao.slots.size)
  }

  @Test
  fun deathAfterAlarmBeforeCompletionReplaysFinalizationWithoutDuplicatingHistoryOrQueue() = runTest {
    val f = Fixture()
    f.dao.beforeSave = { if (it.phase == RestorePhase.COMPLETE) throw FlowDeath() }
    assertTrue(runCatching { f.coordinator().run() }.exceptionOrNull() is FlowDeath)
    assertEquals(RestorePhase.SCHEDULING, f.dao.current.value?.phase)
    assertNull(f.dao.current.value?.lastSuccessAt)
    assertEquals(mapOf(reminder.id to next), f.alarms)
    val slots = f.dao.logDao.slots.toList()
    val queue = f.queueDao.rows.toList()
    val reads = f.source.calls.toList()
    f.dao.beforeSave = {}

    assertEquals(RestoreCycleResult.SUCCESS, f.coordinator().run())

    assertEquals(reads, f.source.calls)
    assertEquals(slots, f.dao.logDao.slots)
    assertEquals(queue, f.queueDao.rows)
    assertEquals(2, f.calls.count { it == "register:water" })
    assertEquals(RestorePhase.COMPLETE, f.dao.current.value?.phase)
  }

  @Test
  fun schedulingFailureIsRecoverableAndDoesNotAdvanceSuccess() = runTest {
    val f = Fixture()
    f.afterRegister = { throw IOException("Alarme indisponível") }

    assertEquals(RestoreCycleResult.RETRY, f.coordinator().run())

    assertEquals(RestorePhase.SCHEDULING, f.dao.current.value?.phase)
    assertNull(f.dao.current.value?.lastSuccessAt)
    assertTrue(f.dao.current.value?.lastError.orEmpty().contains("falta reagendar lembretes"))
    val reads = f.source.calls.toList()
    val queue = f.queueDao.rows.toList()
    f.afterRegister = {}
    assertEquals(RestoreCycleResult.SUCCESS, f.coordinator().run())
    assertEquals(reads, f.source.calls)
    assertEquals(queue, f.queueDao.rows)
    assertEquals(RestorePhase.COMPLETE, f.dao.current.value?.phase)
  }

  @Test
  fun repeatedManualRestoreStartsAllTablesAgainWithoutDuplicatingRowsSlotsOrQueue() = runTest {
    val f = Fixture()
    assertEquals(RestoreCycleResult.SUCCESS, f.coordinator().run())
    val events = f.dao.events.toMap()
    val reminders = f.dao.reminders.toMap()
    val slots = f.dao.logDao.slots.toList()
    val queue = f.queueDao.rows.toList()
    val reads = f.source.calls.toList()

    assertEquals(RestoreCycleResult.SUCCESS, f.coordinator().run(manual = true))

    assertEquals(reads + reads, f.source.calls)
    assertEquals(events, f.dao.events)
    assertEquals(reminders, f.dao.reminders)
    assertEquals(slots, f.dao.logDao.slots)
    assertEquals(queue, f.queueDao.rows)
    assertEquals(1, f.enqueues)
    assertEquals(2, f.calls.count { it == "register:water" })
    assertEquals(10, f.importQueueSnapshots.size)
    assertEquals(RestorePhase.COMPLETE, f.dao.current.value?.phase)
  }
}

private class FlowDeath : Error("Morte simulada antes da marca de conclusão")

private class FlowSource(private val rows: Map<RestoreTable, List<RestoreRow>>) : RemoteSource {
  override val isConfigured = true
  val calls = mutableListOf<Pair<RestoreTable, String?>>()
  override suspend fun readPage(table: RestoreTable, afterId: String?, ownerId: String): RestorePageResult {
    check(ownerId == RestoreFixtures.owner)
    calls += table to afterId
    val page = rows.getValue(table).filter { afterId == null || it.id > afterId }.take(200)
    return RestorePageResult.Page(page, page.lastOrNull()?.id)
  }
}

internal class FlowRestoreDao : RestoreDao {
  val events = linkedMapOf<String, EventEntity>()
  val reminders = linkedMapOf<String, ReminderEntity>()
  val logDao = FakeReminderLogDao()
  val items = linkedMapOf<String, ItemEntity>()
  val rules = linkedMapOf<String, RuleEntity>()
  val current = MutableStateFlow<RestoreStateEntity?>(RestoreStateEntity(phase = RestorePhase.PENDING))
  val issues = MutableStateFlow<List<RestoreIssueEntity>>(emptyList())
  var beforeSave: (RestoreStateEntity) -> Unit = {}

  override suspend fun eventById(id: String): EventEntity? = events[id]
  override suspend fun eventByDedupe(key: String): EventEntity? = events.values.firstOrNull { it.dedupeKey == key }
  override suspend fun reminderById(id: String): ReminderEntity? = reminders[id]
  override suspend fun logById(id: String): ReminderLogEntity? = logDao.slots.firstOrNull { it.id == id }
  override suspend fun logBySlot(reminderId: String, at: Instant): ReminderLogEntity? = logDao.slot(reminderId, at)
  override suspend fun insertEvent(row: EventEntity) {
    check(row.id !in events)
    check(row.dedupeKey == null || events.values.none { it.dedupeKey == row.dedupeKey })
    events[row.id] = row
  }
  override suspend fun updateEvent(row: EventEntity) { if (row.id in events) events[row.id] = row }
  override suspend fun insertReminder(row: ReminderEntity) { check(row.id !in reminders); reminders[row.id] = row }
  override suspend fun updateReminder(row: ReminderEntity) { if (row.id in reminders) reminders[row.id] = row }
  override suspend fun insertLog(row: ReminderLogEntity) {
    check(row.reminderId in reminders)
    check(row.eventId == null || row.eventId in events)
    check(logDao.insertIgnoring(row) != -1L)
  }
  override suspend fun updateLog(row: ReminderLogEntity): Unit = error("Atualização de log fora desta fixture")
  override suspend fun itemById(id: String): ItemEntity? = items[id]
  override suspend fun insertItem(row: ItemEntity) { check(row.id !in items); items[row.id] = row }
  override suspend fun updateItem(row: ItemEntity) { if (row.id in items) items[row.id] = row }
  override suspend fun ruleById(id: String): RuleEntity? = rules[id]
  override suspend fun insertRule(row: RuleEntity) { check(row.id !in rules); rules[row.id] = row }
  override suspend fun updateRule(row: RuleEntity) { if (row.id in rules) rules[row.id] = row }
  override suspend fun state(): RestoreStateEntity? = current.value
  override fun observeState(): Flow<RestoreStateEntity?> = current
  override suspend fun baseContents() = RestoreBaseContents(
    events = events.size.toLong(), reminders = reminders.size.toLong(), reminderLogs = logDao.slots.size.toLong(),
    items = items.size.toLong(), rules = rules.size.toLong(),
  )
  override suspend fun insertInitialState(state: RestoreStateEntity) { if (current.value == null) current.value = state }
  override suspend fun saveState(state: RestoreStateEntity) { beforeSave(state); current.value = state }
  override suspend fun saveIssue(issue: RestoreIssueEntity) {
    issues.value = issues.value.filterNot { it.entity == issue.entity && it.remoteId == issue.remoteId } + issue
  }
  override fun observeIssues(): Flow<List<RestoreIssueEntity>> = issues.map { it.sortedWith(compareBy({ row -> row.entity }, { row -> row.remoteId })) }
  override fun observeIssueCount(): Flow<Int> = issues.map { it.size }
  override suspend fun removeIssue(entity: String, remoteId: String) {
    issues.value = issues.value.filterNot { it.entity == entity && it.remoteId == remoteId }
  }
}
