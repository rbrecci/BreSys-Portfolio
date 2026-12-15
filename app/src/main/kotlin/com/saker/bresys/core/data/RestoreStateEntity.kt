package com.saker.bresys.core.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import java.time.Instant

internal object RestorePhase {
  const val PENDING = "pending"
  const val SKIPPED = "skipped"
  const val REMINDERS = "reminders"
  const val EVENTS = "events"
  const val REMINDER_LOGS = "reminder_logs"
  const val ITEMS = "items"
  const val RULES = "rules"
  const val SCHEDULING = "scheduling"
  const val COMPLETE = "complete"
  const val PARTIAL = "partial"
  const val FAILED = "failed"
}

@Entity(tableName = "restore_state")
data class RestoreStateEntity(
  @PrimaryKey @ColumnInfo(name = "id") val id: Int = 1,
  @ColumnInfo(name = "owner_id") val ownerId: String? = null,
  @ColumnInfo(name = "phase") val phase: String,
  @ColumnInfo(name = "last_id") val lastId: String? = null,
  @ColumnInfo(name = "started_at") val startedAt: Instant? = null,
  @ColumnInfo(name = "last_attempt_at") val lastAttemptAt: Instant? = null,
  @ColumnInfo(name = "last_success_at") val lastSuccessAt: Instant? = null,
  @ColumnInfo(name = "last_error") val lastError: String? = null,
  @ColumnInfo(name = "resume_phase") val resumePhase: String? = null,
  @ColumnInfo(name = "resume_id") val resumeId: String? = null,
)

data class RestoreBaseContents(
  @ColumnInfo(name = "events") val events: Long = 0,
  @ColumnInfo(name = "reminders") val reminders: Long = 0,
  @ColumnInfo(name = "reminder_logs") val reminderLogs: Long = 0,
  @ColumnInfo(name = "sync_queue") val syncQueue: Long = 0,
  @ColumnInfo(name = "remote_cache") val remoteCache: Long = 0,
  @ColumnInfo(name = "items") val items: Long = 0,
  @ColumnInfo(name = "rules") val rules: Long = 0,
)

internal fun initialRestoreState(contents: RestoreBaseContents): RestoreStateEntity =
  RestoreStateEntity(
    phase = if (contents.events == 0L && contents.reminders == 0L &&
      contents.reminderLogs == 0L && contents.items == 0L && contents.rules == 0L &&
      contents.syncQueue == 0L
    ) RestorePhase.PENDING else RestorePhase.SKIPPED,
  )

/**
 * `PENDING` ainda não é uma tabela: o coordenador só o promove a `REMINDERS` depois de obter o
 * dono da sessão. Guardar `pending` como ponto de retomada faria o toque manual cair numa fase
 * sem tabela, para sempre.
 */
internal fun RestoreStateEntity.failed(at: Instant, message: String): RestoreStateEntity =
  copy(
    phase = RestorePhase.FAILED,
    lastAttemptAt = at,
    lastError = message,
    resumePhase = if (phase == RestorePhase.FAILED) resumePhase
    else if (phase == RestorePhase.PENDING) RestorePhase.REMINDERS else phase,
    resumeId = if (phase == RestorePhase.FAILED) resumeId else lastId,
  )
