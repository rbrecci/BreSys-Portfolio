package com.saker.bresys.core.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import androidx.room.Update
import java.time.Instant
import kotlinx.coroutines.flow.Flow

internal const val RESTORE_BASE_CONTENTS_QUERY = """
  select
    (select count(*) from events) as events,
    (select count(*) from reminders) as reminders,
    (select count(*) from reminder_logs) as reminder_logs,
    (select count(*) from sync_queue) as sync_queue,
    (select count(*) from remote_cache) as remote_cache,
    (select count(*) from items) as items,
    (select count(*) from rules) as rules
"""

@Dao
interface RestoreDao {
  @Query("select * from events where id = :id limit 1")
  suspend fun eventById(id: String): EventEntity?

  @Query("select * from events where dedupe_key = :key limit 1")
  suspend fun eventByDedupe(key: String): EventEntity?

  @Query("select * from reminders where id = :id limit 1")
  suspend fun reminderById(id: String): ReminderEntity?

  @Query("select * from reminder_logs where id = :id limit 1")
  suspend fun logById(id: String): ReminderLogEntity?

  @Query("select * from reminder_logs where reminder_id = :reminderId and scheduled_at = :at limit 1")
  suspend fun logBySlot(reminderId: String, at: Instant): ReminderLogEntity?

  @Query("select * from items where id = :id limit 1")
  suspend fun itemById(id: String): ItemEntity?

  @Query("select * from rules where id = :id limit 1")
  suspend fun ruleById(id: String): RuleEntity?

  @Insert
  suspend fun insertEvent(row: EventEntity)

  @Update
  suspend fun updateEvent(row: EventEntity)

  @Insert
  suspend fun insertReminder(row: ReminderEntity)

  @Update
  suspend fun updateReminder(row: ReminderEntity)

  @Insert
  suspend fun insertLog(row: ReminderLogEntity)

  @Update
  suspend fun updateLog(row: ReminderLogEntity)

  @Insert
  suspend fun insertItem(row: ItemEntity)

  @Update
  suspend fun updateItem(row: ItemEntity)

  @Insert
  suspend fun insertRule(row: RuleEntity)

  @Update
  suspend fun updateRule(row: RuleEntity)

  @Query("select * from restore_state where id = 1")
  suspend fun state(): RestoreStateEntity?

  @Query("select * from restore_state where id = 1")
  fun observeState(): Flow<RestoreStateEntity?>

  @Query(RESTORE_BASE_CONTENTS_QUERY)
  suspend fun baseContents(): RestoreBaseContents

  @Insert(onConflict = OnConflictStrategy.IGNORE)
  suspend fun insertInitialState(state: RestoreStateEntity)

  @Upsert
  suspend fun saveState(state: RestoreStateEntity)

  @Upsert
  suspend fun saveIssue(issue: RestoreIssueEntity)

  @Query("select * from restore_issues order by entity, remote_id")
  fun observeIssues(): Flow<List<RestoreIssueEntity>>

  @Query("select count(*) from restore_issues")
  fun observeIssueCount(): Flow<Int>

  @Query("delete from restore_issues where entity = :entity and remote_id = :remoteId")
  suspend fun removeIssue(entity: String, remoteId: String)
}
