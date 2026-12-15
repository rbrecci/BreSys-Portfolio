package com.saker.bresys.core.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import java.time.Instant

@Entity(tableName = "restore_issues", primaryKeys = ["entity", "remote_id"])
data class RestoreIssueEntity(
  @ColumnInfo(name = "entity") val entity: String,
  @ColumnInfo(name = "remote_id") val remoteId: String,
  @ColumnInfo(name = "local_id") val localId: String? = null,
  @ColumnInfo(name = "reason") val reason: String,
  @ColumnInfo(name = "seen_at") val seenAt: Instant,
)
