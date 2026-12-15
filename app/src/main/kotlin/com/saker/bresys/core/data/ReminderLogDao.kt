package com.saker.bresys.core.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow
import java.time.Instant

/**
 * Projecao da contagem de ignorados. O `scheduled_at` vem junto porque o corte da
 * contagem e temporal, e nao so o desfecho de cada slot.
 */
data class OutcomeRow(
  @ColumnInfo(name = "outcome") val outcome: String,
  @ColumnInfo(name = "scheduled_at") val scheduledAt: Instant,
)

@Dao
abstract class ReminderLogDao {
  open suspend fun lastOpenLocalFired(reminderId: String): ReminderLogEntity? =
    lastOpenFired(reminderId)

  open suspend fun recentLocalOutcomes(reminderId: String, limit: Int): List<OutcomeRow> =
    recentOutcomes(reminderId, limit)

  @Query(
    "update reminder_logs set local_alarm_expected = 0 " +
      "where reminder_id = :reminderId and scheduled_at >= :from and local_alarm_expected = 1 " +
      "and fired_at is null and acted_at is null and outcome is null",
  )
  abstract suspend fun clearFutureLocalExpectations(reminderId: String, from: Instant)

  @Query("update reminder_logs set local_alarm_expected = 1 where id = :id")
  abstract suspend fun expectLocalAlarm(id: String)

  /** Retorna -1 quando o slot do par lembrete e horario ja existia. */
  @Insert(onConflict = OnConflictStrategy.IGNORE)
  abstract suspend fun insertIgnoring(entity: ReminderLogEntity): Long

  @Query("select * from reminder_logs where reminder_id = :reminderId and scheduled_at = :scheduledAt limit 1")
  abstract suspend fun slot(reminderId: String, scheduledAt: Instant): ReminderLogEntity?

  @Query(
    "update reminder_logs set fired_at = :firedAt, outcome = 'fired', updated_at = :updatedAt " +
      "where reminder_id = :reminderId and scheduled_at = :scheduledAt and acted_at is null " +
      "and local_alarm_expected = 1",
  )
  abstract suspend fun markFired(reminderId: String, scheduledAt: Instant, firedAt: Instant, updatedAt: Instant): Int

  /**
   * O registro chega sem dizer de qual slot veio, entao a acao e atribuida ao
   * ultimo slot que vibrou e ficou em aberto. E o unico que o usuario podia estar
   * olhando quando tocou no botao.
   *
   * O `outcome = 'fired'` e o que exclui o slot anterior ja fechado como `ignored`:
   * `closeStaleSlots` so muda o desfecho e deixa o `fired_at`, entao sem esse filtro
   * o segundo toque cairia no slot ignorado e gravaria um segundo copo.
   */
  @Query(
    "select * from reminder_logs " +
      "where reminder_id = :reminderId and fired_at is not null and acted_at is null " +
      "and outcome = 'fired' and local_alarm_expected = 1 " +
      "order by scheduled_at desc limit 1",
  )
  abstract suspend fun lastOpenFired(reminderId: String): ReminderLogEntity?

  /**
   * O `acted_at is null` nao e redundante com a consulta acima: ele e o que torna a
   * reivindicacao atomica. Dois toques rapidos no botao chegam em dois receivers, e
   * so um `update` encontra a linha em aberto. O retorno e a contagem de linhas.
   */
  @Query(
    "update reminder_logs set acted_at = :actedAt, event_id = :eventId, outcome = 'acted', updated_at = :updatedAt " +
      "where id = :id and acted_at is null and local_alarm_expected = 1",
  )
  abstract suspend fun markActed(id: String, actedAt: Instant, eventId: String, updatedAt: Instant): Int

  /** Slot de `from` para frente que nunca vibrou, ou seja o que foi so promessa. */
  @Query(
    "select * from reminder_logs " +
      "where reminder_id = :reminderId and scheduled_at >= :from " +
      "and fired_at is null and acted_at is null and outcome is null and local_alarm_expected = 1",
  )
  abstract suspend fun openSlotsFrom(reminderId: String, from: Instant): List<ReminderLogEntity>

  @Query("delete from reminder_logs where id in (:ids)")
  abstract suspend fun deleteSlots(ids: List<String>)

  /** Devolve os slots apagados para a fila de sync saber o que remover la tambem. */
  @Transaction
  open suspend fun discardOpenSlotsFrom(reminderId: String, from: Instant): List<ReminderLogEntity> {
    val slots = openSlotsFrom(reminderId, from)
    if (slots.isNotEmpty()) deleteSlots(slots.map { it.id })
    return slots
  }

  /** Venceu e nunca vibrou: assinatura do sistema matando o alarme. */
  @Query(
    "select * from reminder_logs " +
      "where scheduled_at < :now and fired_at is null and acted_at is null and outcome is null " +
      "and local_alarm_expected = 1",
  )
  abstract suspend fun staleMissed(now: Instant): List<ReminderLogEntity>

  /**
   * Vibrou, nao houve registro, e um slot posterior ja vibrou. O slot posterior e
   * o que fecha o anterior: enquanto ele nao dispara, ainda da tempo de agir.
   */
  @Query(
    """
    select * from reminder_logs
    where fired_at is not null
      and local_alarm_expected = 1
      and acted_at is null
      and (outcome is null or outcome = 'fired')
      and exists (
        select 1 from reminder_logs later
        where later.reminder_id = reminder_logs.reminder_id
          and later.scheduled_at > reminder_logs.scheduled_at
          and later.fired_at is not null
          and later.local_alarm_expected = 1
      )
    """,
  )
  abstract suspend fun staleIgnored(): List<ReminderLogEntity>

  @Query("update reminder_logs set outcome = :outcome, updated_at = :updatedAt where id in (:ids) and local_alarm_expected = 1")
  abstract suspend fun setOutcome(ids: List<String>, outcome: String, updatedAt: Instant)

  /** Retorna os slots fechados, ja com o desfecho novo, para a fila de sync. */
  @Transaction
  open suspend fun closeStaleSlots(now: Instant, updatedAt: Instant): List<ReminderLogEntity> {
    val missed = staleMissed(now)
    val ignored = staleIgnored()
    if (missed.isNotEmpty()) setOutcome(missed.map { it.id }, ReminderOutcome.MISSED.wire, updatedAt)
    if (ignored.isNotEmpty()) setOutcome(ignored.map { it.id }, ReminderOutcome.IGNORED.wire, updatedAt)
    return missed.map { it.copy(outcome = ReminderOutcome.MISSED.wire, updatedAt = updatedAt) } +
      ignored.map { it.copy(outcome = ReminderOutcome.IGNORED.wire, updatedAt = updatedAt) }
  }

  @Query(
    "select outcome, scheduled_at from reminder_logs " +
      "where reminder_id = :reminderId and outcome is not null and local_alarm_expected = 1 " +
      "order by scheduled_at desc limit :limit",
  )
  abstract suspend fun recentOutcomes(reminderId: String, limit: Int): List<OutcomeRow>

  @Query(
    "select * from reminder_logs " +
      "where (:reminderId is null or reminder_id = :reminderId) and scheduled_at >= :since " +
      "order by scheduled_at desc",
  )
  abstract fun observeRecent(reminderId: String?, since: Instant): Flow<List<ReminderLogEntity>>
}
