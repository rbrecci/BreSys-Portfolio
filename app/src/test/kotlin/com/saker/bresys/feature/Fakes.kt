package com.saker.bresys.feature

import com.saker.bresys.core.data.EventRepository
import com.saker.bresys.core.data.Item
import com.saker.bresys.core.data.ItemRepository
import com.saker.bresys.core.data.Reminder
import com.saker.bresys.core.data.ReminderLog
import com.saker.bresys.core.data.ReminderLogRepository
import com.saker.bresys.core.data.ProjectRepository
import com.saker.bresys.core.data.ProjectRepositoryState
import com.saker.bresys.core.data.ProjectRefreshResult
import com.saker.bresys.core.data.ReminderRepository
import com.saker.bresys.core.data.SyncEntry
import com.saker.bresys.core.data.SyncOperation
import com.saker.bresys.core.data.SyncQueue
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.events.TimelineFilter
import com.saker.bresys.core.notify.EscalationLevel
import com.saker.bresys.core.notify.Notifier
import com.saker.bresys.core.notify.ReminderScheduler
import com.saker.bresys.core.voice.Transcriber
import com.saker.bresys.core.voice.Transcription
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/**
 * Dubles em memoria das interfaces de `core`. O filtro da timeline e aplicado de
 * verdade aqui, senao o teste do ViewModel passaria com qualquer filtro montado.
 */
class FakeEventRepository(initial: List<Event> = emptyList(), private val zone: ZoneId = ZoneId.of("America/Sao_Paulo")) :
  EventRepository {

  val events = MutableStateFlow(initial)
  var lastFilter: TimelineFilter? = null
    private set

  override fun observeTimeline(filter: TimelineFilter, limit: Int): Flow<List<Event>> {
    lastFilter = filter
    return events.map { list -> list.filter { it.matches(filter) }.sortedByDescending { it.occurredAt }.take(limit) }
  }

  override fun observeDay(date: LocalDate): Flow<List<Event>> =
    events.map { list -> list.filter { it.occurredAt.atZone(zone).toLocalDate() == date } }

  override fun observeDailyTotal(type: EventType, date: LocalDate): Flow<Double> =
    events.map { list ->
      list
        .filter {
          it.type == type &&
            it.status == EventStatus.CONFIRMED &&
            it.occurredAt.atZone(zone).toLocalDate() == date
        }
        .sumOf { it.quantity ?: 0.0 }
    }

  override fun observeTagsInUse(): Flow<List<String>> = events.map { list -> list.flatMap { it.tags }.distinct() }

  override suspend fun record(event: Event): String {
    val winner = event.dedupeKey?.let { key -> events.value.firstOrNull { it.dedupeKey == key } }
    if (winner != null) return winner.id
    events.value = events.value + event
    return event.id
  }

  override suspend fun update(event: Event) {
    events.value = events.value.map { if (it.id == event.id) event else it }
  }

  override suspend fun confirm(id: String) = setStatus(id, EventStatus.CONFIRMED)

  override suspend fun dismiss(id: String) = setStatus(id, EventStatus.DISMISSED)

  override suspend fun delete(id: String) {
    events.value = events.value.filterNot { it.id == id }
  }

  override suspend fun byId(id: String): Event? = events.value.firstOrNull { it.id == id }

  override suspend fun lastOccurrenceAt(type: EventType): Instant? =
    events.value
      .filter { it.type == type && it.status == EventStatus.CONFIRMED }
      .maxOfOrNull { it.occurredAt }

  override suspend fun lastOccurrenceAt(type: EventType, reminderId: String): Instant? =
    events.value
      .filter { it.type == type && it.status == EventStatus.CONFIRMED && it.metadata["reminder_id"] == reminderId }
      .maxOfOrNull { it.occurredAt }

  private fun setStatus(id: String, status: EventStatus) {
    events.value = events.value.map { if (it.id == id) it.copy(status = status) else it }
  }

  private fun Event.matches(filter: TimelineFilter): Boolean {
    if (filter.types.isNotEmpty() && type !in filter.types) return false
    if (filter.sources.isNotEmpty() && source !in filter.sources) return false
    if (filter.statuses.isNotEmpty() && status !in filter.statuses) return false
    if (filter.from != null && occurredAt.isBefore(filter.from)) return false
    if (filter.to != null && occurredAt.isAfter(filter.to)) return false
    if (filter.tag != null && filter.tag !in tags) return false
    val query = filter.query
    if (query != null) {
      val haystack = listOfNotNull(title, rawText).joinToString(" ").lowercase()
      if (!haystack.contains(query.lowercase())) return false
    }
    return true
  }
}

/** Em memoria. `archive` marca `archivedAt` e `save` grava o item como veio, entao salvar com `archivedAt` nulo desarquiva, como no Room. */
class FakeItemRepository(initial: List<Item> = emptyList(), private val now: Instant = Instant.EPOCH) :
  ItemRepository {

  val items = MutableStateFlow(initial)
  private var nextId = 1

  override fun observeByKind(kind: String): Flow<List<Item>> =
    items.map { list -> list.filter { it.kind == kind && it.archivedAt == null } }

  override fun observeDated(): Flow<List<Item>> =
    items.map { list -> list.filter { it.archivedAt == null && it.dueOn != null } }

  override suspend fun save(item: Item): String {
    val id = item.id.ifBlank { "item-${nextId++}" }
    val saved = item.copy(id = id)
    items.value =
      if (items.value.any { it.id == id }) items.value.map { if (it.id == id) saved else it } else items.value + saved
    return id
  }

  override suspend fun archive(id: String) {
    items.value = items.value.map { if (it.id == id && it.archivedAt == null) it.copy(archivedAt = now) else it }
  }

  override suspend fun delete(id: String) {
    items.value = items.value.filterNot { it.id == id }
  }

  fun byId(id: String): Item? = items.value.firstOrNull { it.id == id }
}

class FakeReminderRepository(initial: List<Reminder> = emptyList()) : ReminderRepository {
  val reminders = MutableStateFlow(initial)

  override fun observeAll(): Flow<List<Reminder>> = reminders

  override fun observeEnabled(): Flow<List<Reminder>> = reminders.map { list -> list.filter { it.enabled } }

  override suspend fun byId(id: String): Reminder? = reminders.value.firstOrNull { it.id == id }

  override suspend fun upsert(reminder: Reminder): String {
    val existing = reminders.value.any { it.id == reminder.id }
    reminders.value =
      if (existing) reminders.value.map { if (it.id == reminder.id) reminder else it }
      else reminders.value + reminder
    return reminder.id
  }

  override suspend fun setEnabled(id: String, enabled: Boolean) {
    reminders.value = reminders.value.map { if (it.id == id) it.copy(enabled = enabled) else it }
  }

  override suspend fun delete(id: String) {
    reminders.value = reminders.value.filterNot { it.id == id }
  }
}

class FakeReminderLogRepository(initial: List<ReminderLog> = emptyList()) : ReminderLogRepository {
  val logs = MutableStateFlow(initial)

  override suspend fun planSlot(reminderId: String, scheduledAt: Instant): String {
    val id = "slot-${logs.value.size}"
    logs.value = logs.value + ReminderLog(id = id, reminderId = reminderId, scheduledAt = scheduledAt)
    return id
  }

  override suspend fun markFired(reminderId: String, scheduledAt: Instant, firedAt: Instant) {
    logs.value =
      logs.value.map {
        if (it.reminderId == reminderId && it.scheduledAt == scheduledAt) it.copy(firedAt = firedAt) else it
      }
  }

  override suspend fun markActed(reminderId: String, actedAt: Instant, eventId: String): Boolean {
    val target =
      logs.value.lastOrNull { it.reminderId == reminderId && it.firedAt != null && it.actedAt == null }
        ?: return false
    logs.value = logs.value.map { if (it.id == target.id) it.copy(actedAt = actedAt, eventId = eventId) else it }
    return true
  }

  override suspend fun discardOpenSlotsFrom(reminderId: String, from: Instant) {
    logs.value = logs.value.filterNot {
      it.reminderId == reminderId && !it.scheduledAt.isBefore(from) && it.firedAt == null && it.actedAt == null
    }
  }

  override suspend fun closeStaleSlots(now: Instant) = Unit

  override suspend fun clearFutureLocalExpectations(reminderId: String, from: Instant) {
    logs.value = logs.value.map {
      if (it.localAlarmExpected && it.reminderId == reminderId && !it.scheduledAt.isBefore(from) &&
        it.firedAt == null && it.actedAt == null && it.outcome == null
      ) it.copy(localAlarmExpected = false) else it
    }
  }

  override suspend fun consecutiveIgnored(reminderId: String, registeredAt: Instant?): Int =
    logs.value
      .filter { it.reminderId == reminderId && it.firedAt != null }
      .takeLastWhile {
        it.actedAt == null && (registeredAt == null || !it.scheduledAt.isBefore(registeredAt))
      }
      .size

  override fun observeRecent(reminderId: String?, window: Duration): Flow<List<ReminderLog>> =
    logs.map { list -> list.filter { reminderId == null || it.reminderId == reminderId } }
}

class FakeProjectRepository(initial: ProjectRepositoryState = ProjectRepositoryState.Empty) : ProjectRepository {
  val state = MutableStateFlow(initial)
  var refreshGate: CompletableDeferred<Unit>? = null
  var automaticRefreshes = 0
    private set
  var manualRefreshes = 0
    private set
  var refreshFailure: Exception? = null
  var refreshResult: ProjectRefreshResult = ProjectRefreshResult.Refreshed(Instant.EPOCH)

  override fun observe(): Flow<ProjectRepositoryState> = state

  override suspend fun refresh(force: Boolean): ProjectRefreshResult {
    if (force) manualRefreshes += 1 else automaticRefreshes += 1
    refreshGate?.await()
    refreshFailure?.let { throw it }
    return refreshResult
  }
}

class FakeSyncQueue(pending: Int = 0, conflicts: Int = 0) : SyncQueue {
  val pendingCount = MutableStateFlow(pending)
  val conflictCount = MutableStateFlow(conflicts)

  override suspend fun enqueue(entity: String, entityId: String, operation: SyncOperation, payload: String) {
    pendingCount.value = pendingCount.value + 1
  }

  override suspend fun pending(limit: Int): List<SyncEntry> = emptyList()

  override suspend fun markSynced(ids: List<Long>) = Unit

  override suspend fun markFailed(id: Long, error: String) = Unit

  // Conflito sai da fila de trabalho, igual ao SQL: sem mover a contagem aqui, o duble
  // diria que a entrada continua esperando quando ela ja desistiu.
  override suspend fun markConflict(id: Long, error: String) {
    pendingCount.value = (pendingCount.value - 1).coerceAtLeast(0)
    conflictCount.value = conflictCount.value + 1
  }

  override suspend fun requeueConflicts(): Int {
    val voltaram = conflictCount.value
    pendingCount.value = pendingCount.value + voltaram
    conflictCount.value = 0
    return voltaram
  }

  override fun observePendingCount(): Flow<Int> = pendingCount

  override fun observeConflictCount(): Flow<Int> = conflictCount
}

/**
 * Transcritor de mentira. `gate` existe para o teste poder segurar a escuta aberta
 * e provar o cancelamento: sem ela a transcricao termina dentro da propria chamada
 * e nao sobra nada para cancelar.
 */
class FakeTranscriber(
  var result: Result<Transcription> = Result.success(Transcription("")),
  var available: Boolean = true,
  var gate: CompletableDeferred<Unit>? = null,
) : Transcriber {

  var calls = 0
    private set

  override suspend fun transcribe(): Result<Transcription> {
    calls += 1
    gate?.await()
    return result
  }

  override val isOffline: Boolean = true

  override val isAvailable: Boolean
    get() = available
}

class RecordingNotifier : Notifier {
  val channelsEnsured = mutableListOf<Reminder>()
  val cancelled = mutableListOf<String>()

  override fun ensureChannel(reminder: Reminder) {
    channelsEnsured += reminder
  }

  override fun notifyReminder(reminder: Reminder, scheduledAt: Instant, escalation: EscalationLevel) = Unit

  override fun cancelReminder(reminderId: String) {
    cancelled += reminderId
  }

  override fun channelVibrationEnabled(reminder: Reminder): Boolean = true
}

class RecordingScheduler : ReminderScheduler {
  val scheduled = mutableListOf<Reminder>()
  val cancelled = mutableListOf<String>()

  override suspend fun schedule(reminder: Reminder, from: Instant) {
    scheduled += reminder
  }

  override suspend fun cancel(reminderId: String) {
    cancelled += reminderId
  }

  override suspend fun rescheduleAll() = Unit

  override suspend fun restoreSchedules() = Unit
}
