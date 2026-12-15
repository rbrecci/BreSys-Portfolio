package com.saker.bresys.core.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

internal const val REMINDER_LOGS_ENTITY = "reminder_logs"

/** Teto de linhas lidas para contar a sequencia de ignorados. */
private const val OUTCOME_WINDOW = 200

class RoomReminderLogRepository(
  private val dao: ReminderLogDao,
  private val queue: SyncQueue,
  private val clock: Clock,
  private val inTransaction: suspend (suspend () -> Unit) -> Unit,
) : ReminderLogRepository {

  override suspend fun planSlot(reminderId: String, scheduledAt: Instant): String {
    var id = UUID.randomUUID().toString()
    inTransaction {
      val entity = ReminderLogEntity(
        id = id,
        reminderId = reminderId,
        scheduledAt = scheduledAt,
        firedAt = null,
        actedAt = null,
        outcome = null,
        eventId = null,
        updatedAt = clock.instant(),
      )
      if (dao.insertIgnoring(entity) == -1L) {
        val existing = checkNotNull(dao.slot(reminderId, scheduledAt))
        id = existing.id
        if (!existing.localAlarmExpected) dao.expectLocalAlarm(id)
      } else {
        enqueue(SyncOperation.INSERT, entity)
      }
    }
    return id
  }

  override suspend fun markFired(reminderId: String, scheduledAt: Instant, firedAt: Instant) = inTransaction {
    if (dao.markFired(reminderId, scheduledAt, firedAt, clock.instant()) != 0) {
      dao.slot(reminderId, scheduledAt)?.let { enqueue(SyncOperation.UPDATE, it) }
    }
  }

  override suspend fun markActed(reminderId: String, actedAt: Instant, eventId: String): Boolean {
    var claimed = false
    inTransaction {
      val slot = dao.lastOpenLocalFired(reminderId) ?: return@inTransaction
      val updatedAt = clock.instant()
      if (dao.markActed(slot.id, actedAt, eventId, updatedAt) == 0) return@inTransaction
      enqueue(
        SyncOperation.UPDATE,
        slot.copy(actedAt = actedAt, eventId = eventId, outcome = ReminderOutcome.ACTED.wire, updatedAt = updatedAt),
      )
      claimed = true
    }
    return claimed
  }

  override suspend fun discardOpenSlotsFrom(reminderId: String, from: Instant) = inTransaction {
    dao.discardOpenSlotsFrom(reminderId, from).forEach { enqueue(SyncOperation.DELETE, it) }
  }

  override suspend fun clearFutureLocalExpectations(reminderId: String, from: Instant) = inTransaction {
    dao.clearFutureLocalExpectations(reminderId, from)
  }

  override suspend fun closeStaleSlots(now: Instant) = inTransaction {
    dao.closeStaleSlots(now, clock.instant()).forEach { enqueue(SyncOperation.UPDATE, it) }
  }

  /**
   * Conta de tras para frente e para no primeiro `ACTED` ou no primeiro slot
   * anterior a `registeredAt`. So o botao da notificacao produz `ACTED`, e lembrete
   * pausado nao tem notificacao, entao sem o corte por registro a pausa nunca seria
   * levantada e o lembrete morria em silencio.
   *
   * O slot continua gravado como `ignored`: ele deixa de contar para a pausa, mas o
   * historico que separa "nao disparou" de "disparou e voce ignorou" fica honesto.
   *
   * `MISSED` nao zera a contagem: o lembrete que nem vibrou nao e prova de que o
   * usuario voltou a responder, e usar ele como corte faria a escalada nunca
   * disparar justamente no aparelho em que o alarme morre.
   */
  override suspend fun consecutiveIgnored(reminderId: String, registeredAt: Instant?): Int {
    var streak = 0
    for (row in dao.recentLocalOutcomes(reminderId, OUTCOME_WINDOW)) {
      if (registeredAt != null && row.scheduledAt.isBefore(registeredAt)) return streak
      when (ReminderOutcome.fromWire(row.outcome)) {
        ReminderOutcome.ACTED -> return streak
        ReminderOutcome.IGNORED -> streak++
        else -> Unit
      }
    }
    return streak
  }

  override fun observeRecent(reminderId: String?, window: Duration): Flow<List<ReminderLog>> =
    dao.observeRecent(reminderId, clock.instant().minus(window))
      .map { rows -> rows.map { it.toDomain() } }

  private suspend fun enqueue(operation: SyncOperation, entity: ReminderLogEntity) =
    queue.enqueue(REMINDER_LOGS_ENTITY, entity.id, operation, entity.toSyncPayload())
}
