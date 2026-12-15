package com.saker.bresys.core.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Query
import com.saker.bresys.core.export.SyncExportRow

data class TransactionCategoryOverrideExportRow(
  @Embedded val choice: TransactionCategoryOverrideEntity,
  @ColumnInfo(name = "sync_state") val syncState: String?,
)

data class RuleExportRow(
  @Embedded val rule: RuleEntity,
  @ColumnInfo(name = "sync_state") val syncState: String?,
)

@Dao
interface LocalExportDao {
  @Query("""
    SELECT id, occurred_at, type, source, title, amount_cents, quantity, unit, tags,
      raw_text, confidence, status, external_id, dedupe_key, metadata, created_at, updated_at
    FROM events WHERE (:after IS NULL OR id > :after) ORDER BY id ASC LIMIT :limit
  """)
  suspend fun events(after: String?, limit: Int): List<EventEntity>

  @Query("""
    SELECT id, name, kind, enabled, schedule, vibration_pattern, silent_windows, escalate,
      skip_after_ignored, step_quantity, step_unit, daily_target, channel_id, updated_at
    FROM reminders WHERE (:after IS NULL OR id > :after) ORDER BY id ASC LIMIT :limit
  """)
  suspend fun reminders(after: String?, limit: Int): List<ReminderEntity>

  @Query("""
    SELECT id, reminder_id, scheduled_at, fired_at, acted_at, outcome, event_id,
      updated_at, local_alarm_expected
    FROM reminder_logs WHERE (:after IS NULL OR id > :after) ORDER BY id ASC LIMIT :limit
  """)
  suspend fun reminderLogs(after: String?, limit: Int): List<ReminderLogEntity>

  @Query("""
    SELECT id, kind, title, data, due_on, repeat, repeat_every, notify_days_before, project_slug,
      archived_at, created_at, updated_at
    FROM items WHERE (:after IS NULL OR id > :after) ORDER BY id ASC LIMIT :limit
  """)
  suspend fun items(after: String?, limit: Int): List<ItemEntity>

  @Query("""
    SELECT r.id, r.name, r.enabled, r.priority, r.`match`, r.action, r.created_at, r.updated_at,
      r.queue_entry_id, q.state AS sync_state
    FROM rules r LEFT JOIN sync_queue q ON q.id = r.queue_entry_id
    WHERE (:after IS NULL OR r.id > :after) ORDER BY r.id ASC LIMIT :limit
  """)
  suspend fun rules(after: String?, limit: Int): List<RuleExportRow>

  @Query("""
    SELECT id, entity, entity_id AS entityId, operation, payload, state, attempts,
      queued_at AS queuedAt
    FROM sync_queue WHERE (:after IS NULL OR id > :after) ORDER BY id ASC LIMIT :limit
  """)
  suspend fun syncQueue(after: Long?, limit: Int): List<SyncExportRow>

  @Query("""
    SELECT o.transaction_id, o.category_id, o.category_slug, o.category_name, o.essential,
      o.queue_entry_id, o.updated_at, q.state AS sync_state
    FROM transaction_category_overrides o LEFT JOIN sync_queue q ON q.id = o.queue_entry_id
    WHERE (:after IS NULL OR o.transaction_id > :after) ORDER BY o.transaction_id ASC LIMIT :limit
  """)
  suspend fun transactionCategoryOverrides(after: String?, limit: Int): List<TransactionCategoryOverrideExportRow>

  @Query("""
    SELECT `key`, json, fetched_at FROM remote_cache
    WHERE (:after IS NULL OR `key` > :after) ORDER BY `key` ASC LIMIT :limit
  """)
  suspend fun remoteCaches(after: String?, limit: Int): List<RemoteCacheEntity>
}
