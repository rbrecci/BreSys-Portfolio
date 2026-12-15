package com.saker.bresys.core.data

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface RuleDao {
  @Upsert
  suspend fun upsert(entity: RuleEntity)

  @Query("select * from rules where id = :id limit 1")
  suspend fun byId(id: String): RuleEntity?

  @Query(
    """
    select r.*, q.state as queue_state, q.last_error as queue_last_error
    from rules r
    left join sync_queue q on q.id = r.queue_entry_id
    """
  )
  fun observeAll(): Flow<List<RuleWithSync>>
}
