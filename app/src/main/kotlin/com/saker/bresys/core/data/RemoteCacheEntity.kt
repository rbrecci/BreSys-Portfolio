package com.saker.bresys.core.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import java.time.Instant
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "remote_cache")
data class RemoteCacheEntity(
  @PrimaryKey @ColumnInfo(name = "key") val key: String,
  @ColumnInfo(name = "json") val json: String,
  @ColumnInfo(name = "fetched_at") val fetchedAt: Instant,
)

@Dao
interface RemoteCacheDao {
  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsert(entity: RemoteCacheEntity)

  @Query("select * from remote_cache where `key` = :key")
  suspend fun get(key: String): RemoteCacheEntity?

  @Query("select * from remote_cache where `key` = :key")
  fun observe(key: String): Flow<RemoteCacheEntity?>

  @Query("delete from remote_cache where `key` = :key")
  suspend fun delete(key: String)
}
