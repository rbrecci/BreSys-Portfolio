package com.saker.bresys.core.data

import com.saker.bresys.core.remote.RestoreRow
import com.saker.bresys.core.remote.RestoreEventPayload
import com.saker.bresys.core.remote.RestoreItemPayload
import com.saker.bresys.core.remote.RestoreReminderPayload
import com.saker.bresys.core.remote.RestoreLogPayload
import com.saker.bresys.core.remote.RestoreRulePayload
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime

sealed interface RestoreLocalRow {
  data class Event(val value: EventEntity) : RestoreLocalRow
  data class Reminder(val value: ReminderEntity) : RestoreLocalRow
  data class Log(val value: ReminderLogEntity) : RestoreLocalRow
  data class Item(val value: ItemEntity) : RestoreLocalRow
  data class Rule(val value: RuleEntity) : RestoreLocalRow
}

enum class RestoreConflict {
  CONTRACT, DEDUPE_COLLISION, SLOT_COLLISION, MISSING_DEPENDENCY, LEGACY_DIVERGENCE, LOCAL_WITHOUT_PAYLOAD;
}

sealed interface RestoreMergeDecision {
  val supersededQueueIds: List<Long>

  data object Insert : RestoreMergeDecision {
    override val supersededQueueIds: List<Long> = emptyList()
  }

  data class Keep(
    override val supersededQueueIds: List<Long> = emptyList(),
    val issue: RestoreConflict? = null,
  ) : RestoreMergeDecision

  data class Update(override val supersededQueueIds: List<Long> = emptyList()) : RestoreMergeDecision
  data class HydrateVersion(override val supersededQueueIds: List<Long> = emptyList()) : RestoreMergeDecision
  data class Issue(val reason: RestoreConflict, val localId: String? = null) : RestoreMergeDecision {
    override val supersededQueueIds: List<Long> = emptyList()
  }
}

class RestoreMergePolicy {
  fun decide(
    remote: RestoreRow,
    local: RestoreLocalRow?,
    collisionId: String? = null,
    queue: List<SyncEntry> = emptyList(),
    reminderExists: Boolean = true,
    eventExists: Boolean = true,
  ): RestoreMergeDecision {
    if (remote is RestoreRow.Invalid) return RestoreMergeDecision.Issue(RestoreConflict.CONTRACT)
    val incoming = remote.toLocalRow()
    val entries = queue.filter { it.entity == incoming.table && it.entityId == remote.id }.sortedBy { it.id }
    if (local == null && entries.lastOrNull()?.operation == SyncOperation.DELETE) {
      return RestoreMergeDecision.Keep()
    }
    if (collisionId != null && collisionId != remote.id) {
      val reason = if (remote is RestoreLogPayload) RestoreConflict.SLOT_COLLISION else RestoreConflict.DEDUPE_COLLISION
      return RestoreMergeDecision.Issue(reason, collisionId)
    }
    if (remote is RestoreLogPayload && (!reminderExists || !eventExists)) {
      return RestoreMergeDecision.Issue(RestoreConflict.MISSING_DEPENDENCY)
    }
    if (local == null) return RestoreMergeDecision.Insert

    val eligible = entries.filter {
      it.state in listOf(SyncState.PENDING, SyncState.CONFLICT) &&
        it.operation in listOf(SyncOperation.INSERT, SyncOperation.UPDATE)
    }
    val currentPayload = dataJson.parseToJsonElement(local.payload())
    val (current, outdated) = eligible.partition {
      try {
        dataJson.parseToJsonElement(it.payload) == currentPayload
      } catch (_: IllegalArgumentException) {
        false
      }
    }
    val localVersion = local.version
    if (localVersion == null) {
      return if (local.payload() == incoming.payload()) RestoreMergeDecision.HydrateVersion(outdated.map { it.id })
      else RestoreMergeDecision.Issue(RestoreConflict.LEGACY_DIVERGENCE, remote.id)
    }
    val remoteVersion = requireNotNull(incoming.version)
    if ((remote is RestoreEventPayload && remote.source == "pluggy") ||
      remoteVersion.toEpochMilli() > localVersion.toEpochMilli()
    ) {
      return RestoreMergeDecision.Update(eligible.map { it.id })
    }

    val missingPayload = current.isEmpty() &&
      (localVersion.toEpochMilli() > remoteVersion.toEpochMilli() || local.payload() != incoming.payload())
    return RestoreMergeDecision.Keep(
      supersededQueueIds = outdated.map { it.id },
      issue = if (missingPayload) RestoreConflict.LOCAL_WITHOUT_PAYLOAD else null,
    )
  }
}

internal fun String.restoreInstant(): Instant = Instant.ofEpochMilli(OffsetDateTime.parse(this).toInstant().toEpochMilli())

internal fun RestoreRow.toLocalRow(): RestoreLocalRow = when (this) {
  is RestoreEventPayload -> RestoreLocalRow.Event(EventEntity(
    id = id, occurredAt = occurredAt.restoreInstant(), type = type, source = source, title = title,
    amountCents = amountCents, quantity = quantity, unit = unit, tags = tags, rawText = rawText,
    confidence = confidence, status = status, externalId = externalId, dedupeKey = dedupeKey,
    metadata = metadata, createdAt = createdAt.restoreInstant(), updatedAt = updatedAt.restoreInstant(),
  ))
  is RestoreReminderPayload -> RestoreLocalRow.Reminder(ReminderEntity(
    id = id, name = name, kind = kind, enabled = enabled, schedule = schedule, vibrationPattern = vibrationPattern,
    silentWindows = silentWindows, escalate = escalate, skipAfterIgnored = skipAfterIgnored,
    stepQuantity = stepQuantity, stepUnit = stepUnit, dailyTarget = dailyTarget, channelId = channelId,
    updatedAt = updatedAt.restoreInstant(),
  ))
  is RestoreLogPayload -> RestoreLocalRow.Log(ReminderLogEntity(
    id = id, reminderId = reminderId, scheduledAt = scheduledAt.restoreInstant(), firedAt = firedAt?.restoreInstant(),
    actedAt = actedAt?.restoreInstant(), outcome = outcome, eventId = eventId, updatedAt = updatedAt.restoreInstant(),
    localAlarmExpected = false,
  ))
  is RestoreItemPayload -> RestoreLocalRow.Item(ItemEntity(
    id = id, kind = kind, title = title, data = data, dueOn = dueOn?.let(LocalDate::parse), repeat = repeat,
    repeatEvery = repeatEvery, notifyDaysBefore = notifyDaysBefore, projectSlug = projectSlug,
    archivedAt = archivedAt?.restoreInstant(), createdAt = createdAt.restoreInstant(),
    updatedAt = updatedAt.restoreInstant(),
  ))
  is RestoreRulePayload -> RestoreLocalRow.Rule(RuleEntity(
    id = id, name = name, enabled = enabled, priority = priority, match = match, action = action,
    createdAt = createdAt.restoreInstant(), updatedAt = updatedAt.restoreInstant(), queueEntryId = null,
  ))
  is RestoreRow.Invalid -> error("Linha inválida não pode ser convertida")
}

internal val RestoreLocalRow.table: String
  get() = when (this) {
    is RestoreLocalRow.Event -> "events"
    is RestoreLocalRow.Reminder -> "reminders"
    is RestoreLocalRow.Log -> "reminder_logs"
    is RestoreLocalRow.Item -> "items"
    is RestoreLocalRow.Rule -> "rules"
  }

private val RestoreLocalRow.version: Instant?
  get() = when (this) {
    is RestoreLocalRow.Event -> value.updatedAt
    is RestoreLocalRow.Reminder -> value.updatedAt
    is RestoreLocalRow.Log -> value.updatedAt
    is RestoreLocalRow.Item -> value.updatedAt
    is RestoreLocalRow.Rule -> value.updatedAt
  }

private fun RestoreLocalRow.payload(): String = when (this) {
  is RestoreLocalRow.Event -> value.toSyncPayload()
  is RestoreLocalRow.Reminder -> value.toSyncPayload()
  is RestoreLocalRow.Log -> value.toSyncPayload()
  is RestoreLocalRow.Item -> value.toSyncPayload()
  is RestoreLocalRow.Rule -> value.toSyncPayload()
}
