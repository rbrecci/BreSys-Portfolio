package com.saker.bresys.core.data

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

const val RESTORE_WORK_NAME = "bresys-restore"
internal const val RESTORE_MANUAL_KEY = "manual"

class RestoreWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
  override suspend fun doWork(): Result {
    val data = DataModule.from(applicationContext)
    val coordinator = data.restoreCoordinator
    return when (coordinator.run(inputData.getBoolean(RESTORE_MANUAL_KEY, false))) {
      RestoreCycleResult.SUCCESS, RestoreCycleResult.NOT_CONFIGURED -> Result.success()
      RestoreCycleResult.RETRY -> Result.retry()
      RestoreCycleResult.FAILURE -> Result.failure()
    }
  }
}
