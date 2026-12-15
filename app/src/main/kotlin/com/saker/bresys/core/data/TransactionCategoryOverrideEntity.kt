package com.saker.bresys.core.data

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.PrimaryKey
import java.time.Instant

@Entity(tableName = "transaction_category_overrides")
data class TransactionCategoryOverrideEntity(
  @PrimaryKey @ColumnInfo(name = "transaction_id") val transactionId: String,
  @ColumnInfo(name = "category_id") val categoryId: String,
  @ColumnInfo(name = "category_slug") val categorySlug: String,
  @ColumnInfo(name = "category_name") val categoryName: String,
  @ColumnInfo(name = "essential") val essential: Boolean,
  @ColumnInfo(name = "queue_entry_id") val queueEntryId: Long,
  @ColumnInfo(name = "updated_at") val updatedAt: Instant,
)

data class TransactionCategoryOverrideWithSync(
  @Embedded val choice: TransactionCategoryOverrideEntity,
  @ColumnInfo(name = "queue_state") val queueState: String?,
  @ColumnInfo(name = "queue_last_error") val lastError: String?,
)

enum class TransactionCategoryOverrideState { PENDING, SYNCED, CONFLICT, INVALID_INTEGRITY }

fun TransactionCategoryOverrideWithSync.readState(): TransactionCategoryOverrideState =
  when (queueState) {
    "PENDING" -> TransactionCategoryOverrideState.PENDING
    "SYNCED" -> TransactionCategoryOverrideState.SYNCED
    "CONFLICT" -> TransactionCategoryOverrideState.CONFLICT
    else -> TransactionCategoryOverrideState.INVALID_INTEGRITY
  }
