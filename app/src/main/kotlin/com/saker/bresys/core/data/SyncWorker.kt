package com.saker.bresys.core.data

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.workDataOf
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

const val SYNC_WORK_NAME = "bresys-sync"
const val SYNC_NOW_WORK_NAME = "bresys-sync-now"
private const val KEY_MANUAL = "manual"

/** 15 minutos e o minimo que o WorkManager aceita para trabalho periodico. */
private const val SYNC_INTERVAL_MINUTES = 15L

/**
 * Sobe a fila para o remoto. Sem remoto configurado o trabalho termina em sucesso
 * sem tocar na fila: nada foi enviado, nada foi consumido, e nao faz sentido
 * registrar erro a cada quinze minutos por uma condicao que e o estado atual do
 * projeto, nao uma falha.
 */
class SyncWorker(
  appContext: Context,
  params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

  override suspend fun doWork(): ListenableWorker.Result {
    val data = DataModule.from(applicationContext)
    val result = runSyncCycle(
      data.syncMutex, data.syncQueue, data.remoteSink, data.clock,
      data.remote.status::recordFailure, data.remote.status::clearFailure, data.remote.status::recordSuccess,
    )
    return when (result) {
      SyncCycleResult.SUCCESS -> ListenableWorker.Result.success()
      SyncCycleResult.INCOMPLETE -> retryOrGiveUp()
    }
  }

  // O ciclo avulso nasce de um toque, e quem decide tentar de novo e o proximo toque. Com
  // retry ele ficaria enfileirado em backoff, a tela mostraria "sincronizando" por minutos
  // e o botao travaria sem nada acontecendo.
  private fun retryOrGiveUp(): ListenableWorker.Result =
    if (inputData.getBoolean(KEY_MANUAL, false)) {
      ListenableWorker.Result.failure()
    } else {
      ListenableWorker.Result.retry()
    }
}

fun enqueuePeriodicSync(context: Context) {
  val request = PeriodicWorkRequestBuilder<SyncWorker>(SYNC_INTERVAL_MINUTES, TimeUnit.MINUTES)
    .setConstraints(
      Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build(),
    )
    .build()
  WorkManager.getInstance(context).enqueueUniquePeriodicWork(
    SYNC_WORK_NAME,
    // KEEP para o app abrir sem reiniciar o intervalo a cada vez.
    ExistingPeriodicWorkPolicy.KEEP,
    request,
  )
}

/**
 * Roda um ciclo agora. O periodico so dispara ao fim do intervalo e o WorkManager
 * recusa forcar antes disso, entao sem este caminho cada teste custaria quinze minutos.
 * REPLACE porque um ciclo avulso antigo parado em fila nao pode impedir o toque novo de
 * rodar.
 */
fun enqueueSyncNow(context: Context) {
  val request = OneTimeWorkRequestBuilder<SyncWorker>()
    .setInputData(workDataOf(KEY_MANUAL to true))
    .setConstraints(
      Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build(),
    )
    .build()
  WorkManager.getInstance(context).enqueueUniqueWork(
    SYNC_NOW_WORK_NAME,
    ExistingWorkPolicy.REPLACE,
    request,
  )
}
