package com.saker.bresys.core.data

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import java.time.Instant

@Dao
interface ReminderDao {
  @Upsert
  suspend fun upsert(entity: ReminderEntity)

  @Query("select * from reminders order by name")
  fun observeAll(): Flow<List<ReminderEntity>>

  @Query("select * from reminders where enabled = 1 order by name")
  fun observeEnabled(): Flow<List<ReminderEntity>>

  @Query("select * from reminders where id = :id limit 1")
  suspend fun byId(id: String): ReminderEntity?

  @Query("update reminders set enabled = :enabled, updated_at = :updatedAt where id = :id")
  suspend fun setEnabled(id: String, enabled: Boolean, updatedAt: Instant)

  @Query("delete from reminders where id = :id")
  suspend fun delete(id: String)
}
