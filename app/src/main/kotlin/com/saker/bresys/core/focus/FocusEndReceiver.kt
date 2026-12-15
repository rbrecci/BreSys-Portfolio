package com.saker.bresys.core.focus

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Rede de seguranca do foco: se a MIUI matou o servico, este alarme fecha a sessao. Inexato como o
 * alarme do lembrete, entao pode chegar uns 5 minutos depois do fim (docs/08), e quem mede o fim de
 * verdade e o servico.
 *
 * O trabalho sai da thread principal com `goAsync` porque grava no banco. So avisa quando foi ele
 * quem gravou: se o servico ja fechou a sessao, `finishIfDue` devolve nulo e o aviso nao se repete.
 */
class FocusEndReceiver : BroadcastReceiver() {

  override fun onReceive(context: Context, intent: Intent) {
    val app = context.applicationContext
    val pending = goAsync()
    CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
      try {
        focusContainer(app).focusRecorder.finishIfDue()?.let { postFocusDone(app, it) }
      } finally {
        pending.finish()
      }
    }
  }

  companion object {
    const val ACTION_END: String = "com.saker.bresys.action.FOCUS_END"
    private const val REQUEST_CODE = 7103

    fun schedule(context: Context, endsAt: Instant) {
      val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
      alarmManager.setAndAllowWhileIdle(
        AlarmManager.RTC_WAKEUP,
        endsAt.toEpochMilli(),
        pendingIntent(context, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) ?: return,
      )
    }

    fun cancel(context: Context) {
      val existing = pendingIntent(context, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE) ?: return
      context.getSystemService(AlarmManager::class.java)?.cancel(existing)
      existing.cancel()
    }

    private fun pendingIntent(context: Context, flags: Int): PendingIntent? =
      PendingIntent.getBroadcast(
        context,
        REQUEST_CODE,
        Intent(context, FocusEndReceiver::class.java).setAction(ACTION_END),
        flags,
      )
  }
}
