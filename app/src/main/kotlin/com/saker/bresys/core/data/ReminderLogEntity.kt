package com.saker.bresys.core.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant

/**
 * Espelho local de `reminder_logs`. Um slot agendado por linha, gravado antes de
 * o alarme existir, porque e a ausencia de `fired_at` num slot vencido que prova
 * que o sistema matou o alarme.
 *
 * `created_at` do Postgres nao vem para ca: `scheduled_at` ja ordena a tela de
 * saude e nao existe pergunta local que precise saber quando a linha nasceu.
 */
@Entity(
  tableName = "reminder_logs",
  foreignKeys = [
    ForeignKey(
      entity = ReminderEntity::class,
      parentColumns = ["id"],
      childColumns = ["reminder_id"],
      onDelete = ForeignKey.CASCADE,
    ),
  ],
  indices = [
    Index(value = ["reminder_id", "scheduled_at"], unique = true),
    Index(value = ["scheduled_at"]),
  ],
)
data class ReminderLogEntity(
  @PrimaryKey @ColumnInfo(name = "id") val id: String,
  @ColumnInfo(name = "reminder_id") val reminderId: String,
  @ColumnInfo(name = "scheduled_at") val scheduledAt: Instant,
  @ColumnInfo(name = "fired_at") val firedAt: Instant?,
  @ColumnInfo(name = "acted_at") val actedAt: Instant?,
  @ColumnInfo(name = "outcome") val outcome: String?,
  @ColumnInfo(name = "event_id") val eventId: String?,
  @ColumnInfo(name = "updated_at") val updatedAt: Instant? = null,
  @ColumnInfo(name = "local_alarm_expected", defaultValue = "1") val localAlarmExpected: Boolean = true,
)

fun ReminderLogEntity.toDomain(): ReminderLog = ReminderLog(
  id = id,
  reminderId = reminderId,
  scheduledAt = scheduledAt,
  firedAt = firedAt,
  actedAt = actedAt,
  outcome = outcome?.let(ReminderOutcome::fromWire),
  eventId = eventId,
  localAlarmExpected = localAlarmExpected,
)

fun ReminderLog.toEntity(): ReminderLogEntity = ReminderLogEntity(
  id = id,
  reminderId = reminderId,
  scheduledAt = scheduledAt,
  firedAt = firedAt,
  actedAt = actedAt,
  outcome = outcome?.wire,
  eventId = eventId,
  localAlarmExpected = localAlarmExpected,
)

@Serializable
internal data class ReminderLogPayload(
  val id: String,
  @SerialName("reminder_id") val reminderId: String,
  @SerialName("scheduled_at") val scheduledAt: String,
  @SerialName("fired_at") val firedAt: String? = null,
  @SerialName("acted_at") val actedAt: String? = null,
  val outcome: String? = null,
  @SerialName("event_id") val eventId: String? = null,
)

internal fun ReminderLogEntity.toSyncPayload(): String = dataJson.encodeToString(
  ReminderLogPayload(
    id = id,
    reminderId = reminderId,
    scheduledAt = scheduledAt.toString(),
    firedAt = firedAt?.toString(),
    actedAt = actedAt?.toString(),
    outcome = outcome,
    eventId = eventId,
  ),
)
