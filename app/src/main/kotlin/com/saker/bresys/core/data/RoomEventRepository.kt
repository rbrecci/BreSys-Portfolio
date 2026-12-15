package com.saker.bresys.core.data

import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.events.TimelineFilter
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.Clock
import java.time.Instant
import java.time.LocalDate

/** Nome da entidade na fila, igual ao nome da tabela no Postgres. */
internal const val EVENTS_ENTITY = "events"

class RoomEventRepository(
  private val dao: EventDao,
  private val queue: SyncQueue,
  private val clock: Clock,
  private val inTransaction: suspend (suspend () -> Unit) -> Unit,
) : EventRepository {

  override fun observeTimeline(filter: TimelineFilter, limit: Int): Flow<List<Event>> =
    dao.observeTimeline(
      ignoreTypes = filter.types.isEmpty(),
      types = filter.types.map { it.wire },
      ignoreSources = filter.sources.isEmpty(),
      sources = filter.sources.map { it.wire },
      ignoreStatuses = filter.statuses.isEmpty(),
      statuses = filter.statuses.map { it.wire },
      from = filter.from,
      to = filter.to,
      queryLike = filter.query?.takeIf { it.isNotBlank() }?.let { "%$it%" },
      tagLike = filter.tag?.let { tagPattern(it) },
      limit = limit,
    ).map { rows -> rows.map { it.toDomain() } }

  override fun observeDay(date: LocalDate): Flow<List<Event>> {
    val (from, to) = dayRange(date)
    return dao.observeRange(from, to).map { rows -> rows.map { it.toDomain() } }
  }

  override fun observeDailyTotal(type: EventType, date: LocalDate): Flow<Double> {
    val (from, to) = dayRange(date)
    return dao.observeTotal(type.wire, from, to)
  }

  override fun observeTagsInUse(): Flow<List<String>> =
    dao.observeTagRows().map { rows -> rows.flatMap { it.tags }.distinct().sorted() }

  /**
   * Retorna o id que venceu: o do evento recem gravado, ou o da linha que ja
   * ocupava a `dedupe_key`. Quem chama precisa dessa distincao para apontar o
   * `event_id` do log de lembrete para o evento certo.
   */
  override suspend fun record(event: Event): String {
    val entity = event.toEntity()
    var id = entity.id
    inTransaction {
      if (dao.insertIgnoring(entity) == -1L) {
        val winner = event.dedupeKey?.let { dao.byDedupeKey(it) } ?: dao.byId(entity.id)
        id = winner?.id ?: entity.id
      } else {
        enqueue(SyncOperation.INSERT, entity)
      }
    }
    return id
  }

  override suspend fun update(event: Event) = inTransaction {
    dao.byId(event.id)?.requireEditable()
    // O `updated_at` e o do relogio local porque offline nao existe outro, e o
    // trigger do Postgres sobrescreve com o dele na hora do sync.
    val entity = event.toEntity().copy(updatedAt = clock.instant())
    entity.requireEditable()
    dao.update(entity)
    enqueue(SyncOperation.UPDATE, entity)
  }

  override suspend fun confirm(id: String) = setStatus(id, EventStatus.CONFIRMED)

  override suspend fun dismiss(id: String) = setStatus(id, EventStatus.DISMISSED)

  override suspend fun delete(id: String) = inTransaction {
    val entity = dao.byId(id) ?: return@inTransaction
    entity.requireEditable()
    dao.delete(id)
    enqueue(SyncOperation.DELETE, entity)
  }

  override suspend fun byId(id: String): Event? = dao.byId(id)?.toDomain()

  override suspend fun lastOccurrenceAt(type: EventType): Instant? = dao.lastOccurrenceAt(type.wire)

  override suspend fun lastOccurrenceAt(type: EventType, reminderId: String): Instant? =
    dao.occurrencesOf(type.wire).firstOrNull { it.metadata[REMINDER_ID_KEY] == reminderId }?.occurredAt

  private suspend fun setStatus(id: String, status: EventStatus) = inTransaction {
    val entity = dao.byId(id) ?: return@inTransaction
    entity.requireEditable()
    dao.setStatus(id, status.wire, clock.instant())
    dao.byId(id)?.let { enqueue(SyncOperation.UPDATE, it) }
  }

  private fun EventEntity.requireEditable() {
    check(source != "pluggy" && source != "github") { "Eventos de conector são somente para leitura" }
  }

  private suspend fun enqueue(operation: SyncOperation, entity: EventEntity) =
    queue.enqueue(EVENTS_ENTITY, entity.id, operation, entity.toSyncPayload())

  /**
   * O dia local vira faixa de `Instant` aqui, e nao em SQL, porque o SQLite nao
   * tem base de fuso e erraria o limite do dia em qualquer mudanca de horario.
   */
  private fun dayRange(date: LocalDate): Pair<Instant, Instant> {
    val zone = clock.zone
    return date.atStartOfDay(zone).toInstant() to date.plusDays(1).atStartOfDay(zone).toInstant()
  }
}

/** `tags` mora como array JSON, entao a tag casa com as aspas em volta. */
internal fun tagPattern(tag: String): String = "%\"" + tag + "\"%"
