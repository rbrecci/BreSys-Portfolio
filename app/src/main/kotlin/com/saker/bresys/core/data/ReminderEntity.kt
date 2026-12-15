package com.saker.bresys.core.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant

/**
 * Espelho local de `reminders`.
 *
 * As quatro ultimas colunas, `step_quantity`, `step_unit`, `daily_target` e
 * `channel_id`, nasceram so aqui e entraram no Postgres pela migracao 0002, com os
 * mesmos nomes em snake_case. Os dois lados estao alinhados desde entao.
 */
@Entity(
  tableName = "reminders",
  indices = [Index(value = ["enabled"])],
)
data class ReminderEntity(
  @PrimaryKey @ColumnInfo(name = "id") val id: String,
  @ColumnInfo(name = "name") val name: String,
  @ColumnInfo(name = "kind") val kind: String,
  @ColumnInfo(name = "enabled") val enabled: Boolean,
  @ColumnInfo(name = "schedule") val schedule: ReminderSchedule,
  @ColumnInfo(name = "vibration_pattern") val vibrationPattern: List<Long>,
  @ColumnInfo(name = "silent_windows") val silentWindows: List<SilentWindow>,
  @ColumnInfo(name = "escalate") val escalate: Boolean,
  @ColumnInfo(name = "skip_after_ignored") val skipAfterIgnored: Int,
  @ColumnInfo(name = "step_quantity") val stepQuantity: Double,
  @ColumnInfo(name = "step_unit") val stepUnit: String,
  @ColumnInfo(name = "daily_target") val dailyTarget: Double?,
  @ColumnInfo(name = "channel_id") val channelId: String,
  @ColumnInfo(name = "updated_at") val updatedAt: Instant? = null,
)

fun ReminderEntity.toDomain(): Reminder = Reminder(
  id = id,
  name = name,
  kind = ReminderKind.fromWire(kind),
  enabled = enabled,
  schedule = schedule,
  vibrationPattern = vibrationPattern,
  silentWindows = silentWindows,
  escalate = escalate,
  skipAfterIgnored = skipAfterIgnored,
  stepQuantity = stepQuantity,
  stepUnit = stepUnit,
  dailyTarget = dailyTarget,
  channelId = channelId,
)

fun Reminder.toEntity(): ReminderEntity = ReminderEntity(
  id = id,
  name = name,
  kind = kind.wire,
  enabled = enabled,
  schedule = schedule,
  vibrationPattern = vibrationPattern,
  silentWindows = silentWindows,
  escalate = escalate,
  skipAfterIgnored = skipAfterIgnored,
  stepQuantity = stepQuantity,
  stepUnit = stepUnit,
  dailyTarget = dailyTarget,
  channelId = channelId,
)

/**
 * Payload do lembrete, com todas as colunas que o Postgres tem desde a migracao
 * 0002. Passo, meta e canal entraram la por esta razao: sem eles o lembrete subia
 * sem o tamanho do copo e sem a meta do dia, e restaurar em aparelho novo
 * devolveria um lembrete que cobra a quantidade errada.
 *
 * `daily_target` nulo viaja como nulo em vez de sumir do JSON, porque campo
 * omitido no PostgREST e campo nao enviado, nao campo apagado. Quem garante isso e
 * o `encodeDefaults` do `dataJson`.
 */
@Serializable
internal data class ReminderPayload(
  val id: String,
  val name: String,
  val kind: String,
  val enabled: Boolean,
  @Serializable(with = ScheduleSerializer::class) val schedule: ReminderSchedule,
  @SerialName("vibration_pattern") val vibrationPattern: List<Long>,
  @SerialName("silent_windows")
  val silentWindows: List<@Serializable(with = SilentWindowSerializer::class) SilentWindow>,
  val escalate: Boolean,
  @SerialName("skip_after_ignored") val skipAfterIgnored: Int,
  @SerialName("step_quantity") val stepQuantity: Double,
  @SerialName("step_unit") val stepUnit: String,
  @SerialName("daily_target") val dailyTarget: Double?,
  @SerialName("channel_id") val channelId: String,
)

internal fun ReminderEntity.toSyncPayload(): String = dataJson.encodeToString(
  ReminderPayload(
    id = id,
    name = name,
    kind = kind,
    enabled = enabled,
    schedule = schedule,
    vibrationPattern = vibrationPattern,
    silentWindows = silentWindows,
    escalate = escalate,
    skipAfterIgnored = skipAfterIgnored,
    stepQuantity = stepQuantity,
    stepUnit = stepUnit,
    dailyTarget = dailyTarget,
    channelId = channelId,
  ),
)
