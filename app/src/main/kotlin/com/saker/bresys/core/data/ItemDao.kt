package com.saker.bresys.core.data

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import java.time.Instant

@Dao
interface ItemDao {
  @Upsert
  suspend fun upsert(entity: ItemEntity)

  @Query("select * from items where id = :id limit 1")
  suspend fun byId(id: String): ItemEntity?

  @Query("select * from items where kind = :kind and archived_at is null order by title")
  fun observeByKind(kind: String): Flow<List<ItemEntity>>

  @Query("select * from items where archived_at is null and due_on is not null order by due_on, title")
  fun observeDated(): Flow<List<ItemEntity>>

  @Query("update items set archived_at = :archivedAt, updated_at = :updatedAt where id = :id")
  suspend fun archive(id: String, archivedAt: Instant, updatedAt: Instant)

  @Query("delete from items where id = :id")
  suspend fun delete(id: String)
}
