package com.saker.bresys.core.data

import androidx.room.withTransaction
import com.saker.bresys.core.export.ExportPage
import com.saker.bresys.core.export.ExportSnapshotRows
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

class RoomExportReader(private val database: BreSysDatabase) {
  suspend fun readSnapshot(capture: suspend (ExportSnapshotRows) -> Unit) {
    database.withTransaction {
      val dao = database.localExport()
      capture { emit ->
        pages(256, dao::events, { it.id }) { emit(ExportPage.Events(it)) }
        pages(256, dao::reminders, { it.id }) { emit(ExportPage.Reminders(it)) }
        pages(256, dao::reminderLogs, { it.id }) { emit(ExportPage.ReminderLogs(it)) }
        pages(256, dao::items, { it.id }) { emit(ExportPage.Items(it)) }
        pages(256, dao::rules, { it.rule.id }) { emit(ExportPage.Rules(it)) }
        pages(256, dao::syncQueue, { it.id }) { emit(ExportPage.SyncQueue(it)) }
        pages(256, dao::transactionCategoryOverrides, { it.choice.transactionId }) { emit(ExportPage.TransactionCategoryOverrides(it)) }
        pages(1, dao::remoteCaches, { it.key }) { emit(ExportPage.RemoteCaches(it)) }
      }
    }
  }

  private suspend fun <T, K> pages(
    limit: Int,
    load: suspend (K?, Int) -> List<T>,
    key: (T) -> K,
    emit: suspend (List<T>) -> Unit,
  ) {
    var after: K? = null
    do {
      currentCoroutineContext().ensureActive()
      val rows = load(after, limit)
      emit(rows)
      if (rows.size < limit) return
      after = key(rows.last())
    } while (true)
  }
}
