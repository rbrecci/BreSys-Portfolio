package com.saker.bresys.core.notify

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Widget de home com a agua do dia e o botao de copo.
 *
 * Nao e exportado: o sistema entrega o `APPWIDGET_UPDATE` mesmo assim, e o botao usa
 * um `PendingIntent` explicito do proprio app.
 *
 * O `DATE_CHANGED` nao foi tratado de proposito: ele nao esta na lista de broadcasts
 * implicitos que um receiver do manifesto ainda recebe desde a API 26. Na virada do dia
 * o widget continua mostrando o total de ontem ate o proximo ciclo de 30 minutos.
 */
class DayWidgetProvider : AppWidgetProvider() {

  override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
    runAsync { WidgetRefresher.update(context) }
  }

  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action != ACTION_ADD_CUP) {
      super.onReceive(context, intent)
      return
    }
    val app = context.applicationContext
    runAsync {
      try {
        NotifyEntryPoint.notify(app).cupRecorder.recordCup()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        // Sem esta linha um copo que nao gravou ficaria igual a um que gravou, porque a
        // barra redesenha do mesmo jeito.
        Log.w(TAG, "Falha ao gravar o copo pelo widget", e)
      }
      WidgetRefresher.update(app)
    }
  }

  private fun BroadcastReceiver.runAsync(block: suspend () -> Unit) {
    val pending = goAsync()
    CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
      try {
        block()
      } finally {
        pending.finish()
      }
    }
  }

  companion object {
    const val ACTION_ADD_CUP: String = "com.saker.bresys.action.WIDGET_ADD_CUP"
    private const val TAG = "DayWidgetProvider"
  }
}
