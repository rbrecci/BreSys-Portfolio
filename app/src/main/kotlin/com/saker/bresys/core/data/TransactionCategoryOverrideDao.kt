package com.saker.bresys.core.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface TransactionCategoryOverrideDao {
  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsert(entity: TransactionCategoryOverrideEntity)

  @Query("select * from transaction_category_overrides where transaction_id = :transactionId")
  suspend fun byId(transactionId: String): TransactionCategoryOverrideEntity?

  @Query(
    """
    select o.*, q.state as queue_state, q.last_error as queue_last_error
    from transaction_category_overrides o
    left join sync_queue q on q.id = o.queue_entry_id
    """
  )
  fun observeAll(): Flow<List<TransactionCategoryOverrideWithSync>>
}
