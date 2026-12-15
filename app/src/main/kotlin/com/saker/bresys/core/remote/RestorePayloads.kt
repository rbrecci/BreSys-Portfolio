package com.saker.bresys.core.remote

import com.saker.bresys.core.data.ItemRepeat
import com.saker.bresys.core.data.ReminderSchedule
import com.saker.bresys.core.data.ReminderKind
import com.saker.bresys.core.data.ReminderOutcome
import com.saker.bresys.core.data.ScheduleSerializer
import com.saker.bresys.core.data.SilentWindow
import com.saker.bresys.core.data.SilentWindowSerializer
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import java.time.LocalDate
import java.time.OffsetDateTime
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

sealed interface RestoreRow {
  val id: String

  data class Invalid(override val id: String, val reason: String) : RestoreRow
}

@Serializable
data class RestoreEventPayload(
  override val id: String,
  @SerialName("user_id") val ownerId: String,
  @SerialName("occurred_at") val occurredAt: String,
  val type: String,
  val source: String,
  val title: String?,
  @SerialName("amount_cents") val amountCents: Long?,
  val quantity: Double?,
  val unit: String?,
  val tags: List<String>,
  @SerialName("raw_text") val rawText: String?,
  val confidence: Double?,
  val status: String,
  @SerialName("external_id") val externalId: String?,
  @SerialName("dedupe_key") val dedupeKey: String?,
  val metadata: Map<String, String>,
  @SerialName("created_at") val createdAt: String,
  @SerialName("updated_at") val updatedAt: String,
) : RestoreRow

@Serializable
data class RestoreReminderPayload(
  override val id: String,
  @SerialName("user_id") val ownerId: String,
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
  @SerialName("updated_at") val updatedAt: String,
) : RestoreRow

@Serializable
data class RestoreLogPayload(
  override val id: String,
  @SerialName("user_id") val ownerId: String,
  @SerialName("reminder_id") val reminderId: String,
  @SerialName("scheduled_at") val scheduledAt: String,
  @SerialName("fired_at") val firedAt: String?,
  @SerialName("acted_at") val actedAt: String?,
  val outcome: String?,
  @SerialName("event_id") val eventId: String?,
  @SerialName("updated_at") val updatedAt: String,
) : RestoreRow

@Serializable
data class RestoreItemPayload(
  override val id: String,
  @SerialName("user_id") val ownerId: String,
  val kind: String,
  val title: String,
  val data: Map<String, String>,
  @SerialName("due_on") val dueOn: String?,
  val repeat: String,
  @SerialName("repeat_every") val repeatEvery: Int?,
  @SerialName("notify_days_before") val notifyDaysBefore: Int?,
  @SerialName("project_slug") val projectSlug: String?,
  @SerialName("archived_at") val archivedAt: String?,
  @SerialName("created_at") val createdAt: String,
  @SerialName("updated_at") val updatedAt: String,
) : RestoreRow

@Serializable
data class RestoreRulePayload(
  override val id: String,
  @SerialName("user_id") val ownerId: String,
  val name: String,
  val enabled: Boolean,
  val priority: Int,
  val match: Map<String, String>,
  val action: Map<String, String>,
  @SerialName("created_at") val createdAt: String,
  @SerialName("updated_at") val updatedAt: String,
) : RestoreRow

internal fun RestoreRow.contractIssue(ownerId: String): String? {
  if (this is RestoreRow.Invalid) return reason
  val rowOwner = when (this) {
    is RestoreEventPayload -> this.ownerId
    is RestoreReminderPayload -> this.ownerId
    is RestoreLogPayload -> this.ownerId
    is RestoreItemPayload -> this.ownerId
    is RestoreRulePayload -> this.ownerId
    is RestoreRow.Invalid -> return reason
  }
  if (rowOwner != ownerId) return "Dono da linha difere do dono da restauração"
  return try {
    require(id.isNotEmpty())
    when (this) {
      is RestoreEventPayload -> {
        require(EventType.entries.any { it.wire == type })
        require(EventSource.entries.any { it.wire == source })
        require(EventStatus.entries.any { it.wire == status })
        OffsetDateTime.parse(occurredAt).toInstant().toEpochMilli()
        OffsetDateTime.parse(createdAt).toInstant().toEpochMilli()
        OffsetDateTime.parse(updatedAt).toInstant().toEpochMilli()
      }
      is RestoreReminderPayload -> {
        require(ReminderKind.entries.any { it.wire == kind })
        OffsetDateTime.parse(updatedAt).toInstant().toEpochMilli()
      }
      is RestoreLogPayload -> {
        require(reminderId.isNotEmpty())
        require(outcome == null || ReminderOutcome.entries.any { it.wire == outcome })
        OffsetDateTime.parse(scheduledAt).toInstant().toEpochMilli()
        firedAt?.let { OffsetDateTime.parse(it).toInstant().toEpochMilli() }
        actedAt?.let { OffsetDateTime.parse(it).toInstant().toEpochMilli() }
        OffsetDateTime.parse(updatedAt).toInstant().toEpochMilli()
      }
      // O kind e texto livre: tipo que esta versao nao conhece e restaurado do mesmo jeito.
      is RestoreItemPayload -> {
        require(ItemRepeat.entries.any { it.wire == repeat })
        dueOn?.let { LocalDate.parse(it) }
        OffsetDateTime.parse(createdAt).toInstant().toEpochMilli()
        archivedAt?.let { OffsetDateTime.parse(it).toInstant().toEpochMilli() }
        OffsetDateTime.parse(updatedAt).toInstant().toEpochMilli()
      }
      is RestoreRulePayload -> {
        OffsetDateTime.parse(createdAt).toInstant().toEpochMilli()
        OffsetDateTime.parse(updatedAt).toInstant().toEpochMilli()
      }
      is RestoreRow.Invalid -> Unit
    }
    null
  } catch (_: IllegalArgumentException) {
    "Campos da linha incompatíveis com o contrato de restauração"
  } catch (_: java.time.DateTimeException) {
    "Horário inválido na linha de restauração"
  } catch (_: ArithmeticException) {
    "Horário fora do intervalo de persistência local"
  }
}
