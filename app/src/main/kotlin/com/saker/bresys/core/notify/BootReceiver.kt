package com.saker.bresys.core.notify

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Reagenda tudo depois de reiniciar o aparelho e depois de atualizar o app.
 *
 * Os dois casos apagam os alarmes registrados no `AlarmManager`, e sem este receiver
 * o lembrete simplesmente para de existir sem avisar ninguem.
 */
class BootReceiver : BroadcastReceiver() {

  override fun onReceive(context: Context, intent: Intent) {
    val action = intent.action
    if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
      return
    }
    val app = context.applicationContext
    val pending = goAsync()
    CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
      try {
        val phase = NotifyEntryPoint.data(app).database.restore().state()?.phase
        rescheduleAfterBoot(phase, NotifyEntryPoint.notify(app).scheduler)
      } finally {
        pending.finish()
      }
    }
  }
}
