package com.saker.bresys.core.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Base local. Espelha de `events`, `reminders` e `reminder_logs` o que precisa
 * ficar offline, e acrescenta `sync_queue`, que e so daqui.
 *
 * `exportSchema` ligado porque o JSON em `app/schemas` e o unico registro de como
 * a base estava numa versao ja instalada, e sem ele nao da para escrever migracao
 * depois.
 */
@Database(
  entities = [
    EventEntity::class,
    ReminderEntity::class,
    ReminderLogEntity::class,
    SyncEntryEntity::class,
    RemoteCacheEntity::class,
    TransactionCategoryOverrideEntity::class,
    RestoreStateEntity::class,
    RestoreIssueEntity::class,
    ItemEntity::class,
    RuleEntity::class,
  ],
  version = BreSysDatabase.SCHEMA_VERSION,
  exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class BreSysDatabase : RoomDatabase() {
  abstract fun events(): EventDao

  abstract fun reminders(): ReminderDao

  abstract fun reminderLogs(): ReminderLogDao

  abstract fun syncQueue(): SyncQueueDao

  abstract fun remoteCache(): RemoteCacheDao

  abstract fun transactionCategoryOverrides(): TransactionCategoryOverrideDao
  abstract fun localExport(): LocalExportDao

  abstract fun restore(): RestoreDao

  abstract fun items(): ItemDao

  abstract fun rules(): RuleDao

  companion object {
    const val NAME = "bresys.db"
    const val SCHEMA_VERSION = 6

    val MIGRATION_1_2: Migration = object : Migration(1, 2) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
          "CREATE TABLE IF NOT EXISTS `remote_cache` (`key` TEXT NOT NULL, `json` TEXT NOT NULL, `fetched_at` INTEGER NOT NULL, PRIMARY KEY(`key`))"
        )
      }
    }

    val MIGRATION_2_3: Migration = object : Migration(2, 3) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
          "CREATE TABLE IF NOT EXISTS `transaction_category_overrides` (`transaction_id` TEXT NOT NULL, `category_id` TEXT NOT NULL, `category_slug` TEXT NOT NULL, `category_name` TEXT NOT NULL, `essential` INTEGER NOT NULL, `queue_entry_id` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`transaction_id`))"
        )
      }
    }

    val MIGRATION_3_4: Migration = object : Migration(3, 4) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `reminders` ADD COLUMN `updated_at` INTEGER")
        db.execSQL("ALTER TABLE `reminder_logs` ADD COLUMN `updated_at` INTEGER")
        db.execSQL("ALTER TABLE `reminder_logs` ADD COLUMN `local_alarm_expected` INTEGER NOT NULL DEFAULT 1")
        db.execSQL(
          "CREATE TABLE IF NOT EXISTS `restore_state` (`id` INTEGER NOT NULL, `owner_id` TEXT, `phase` TEXT NOT NULL, `last_id` TEXT, `started_at` INTEGER, `last_attempt_at` INTEGER, `last_success_at` INTEGER, `last_error` TEXT, `resume_phase` TEXT, `resume_id` TEXT, PRIMARY KEY(`id`))"
        )
        db.execSQL(
          "CREATE TABLE IF NOT EXISTS `restore_issues` (`entity` TEXT NOT NULL, `remote_id` TEXT NOT NULL, `local_id` TEXT, `reason` TEXT NOT NULL, `seen_at` INTEGER NOT NULL, PRIMARY KEY(`entity`, `remote_id`))"
        )
        insertInitialRestoreState(db)
      }
    }

    val MIGRATION_4_5: Migration = object : Migration(4, 5) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
          "CREATE TABLE IF NOT EXISTS `items` (`id` TEXT NOT NULL, `kind` TEXT NOT NULL, `title` TEXT NOT NULL, `data` TEXT NOT NULL, `due_on` TEXT, `repeat` TEXT NOT NULL, `repeat_every` INTEGER, `notify_days_before` INTEGER, `project_slug` TEXT, `archived_at` INTEGER, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`id`))"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_items_kind` ON `items` (`kind`)")
      }
    }

    val MIGRATION_5_6: Migration = object : Migration(5, 6) {
      override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
          "CREATE TABLE IF NOT EXISTS `rules` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `enabled` INTEGER NOT NULL, `priority` INTEGER NOT NULL, `match` TEXT NOT NULL, `action` TEXT NOT NULL, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `queue_entry_id` INTEGER, PRIMARY KEY(`id`))"
        )
      }
    }

    val RESTORE_CALLBACK: RoomDatabase.Callback = object : RoomDatabase.Callback() {
      override fun onCreate(db: SupportSQLiteDatabase) {
        insertInitialRestoreState(db)
      }
    }

    private fun insertInitialRestoreState(db: SupportSQLiteDatabase) {
      val contents = db.query(RESTORE_BASE_CONTENTS_QUERY).use { cursor ->
        cursor.moveToFirst()
        RestoreBaseContents(
          events = cursor.getLong(0),
          reminders = cursor.getLong(1),
          reminderLogs = cursor.getLong(2),
          syncQueue = cursor.getLong(3),
          remoteCache = cursor.getLong(4),
          items = cursor.getLong(5),
          rules = cursor.getLong(6),
        )
      }
      val state = initialRestoreState(contents)
      db.execSQL(
        "INSERT OR IGNORE INTO `restore_state` (`id`, `phase`) VALUES (1, ?)",
        arrayOf<Any>(state.phase),
      )
    }

    fun build(context: Context): BreSysDatabase =
      Room.databaseBuilder(context, BreSysDatabase::class.java, NAME)
        .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)
        .addCallback(RESTORE_CALLBACK)
        .build()
  }
}
