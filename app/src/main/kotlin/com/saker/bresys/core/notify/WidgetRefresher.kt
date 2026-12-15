package com.saker.bresys.core.notify

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.RemoteViews
import com.saker.bresys.MainActivity
import com.saker.bresys.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Redesenha o widget do dia. Existe fora do provider porque o copo nasce em varios
 * lugares (tile, botao do Hoje, notificacao, o proprio widget) e todos precisam pedir o
 * mesmo redesenho.
 *
 * Voz nao passa por aqui: o `VoiceViewModel` grava sem o `CupRecorder`, entao o widget
 * so alcanca esse copo no proximo ciclo do `updatePeriodMillis`.
 */
object WidgetRefresher {

  private const val TAG = "WidgetRefresher"
  private const val REQUEST_OPEN_APP = 4202
  private const val REQUEST_ADD_CUP = 4203

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  @Volatile
  private var lastShown: Shown? = null

  private data class Shown(val text: String, val percent: Int)

  /** Dispara e esquece: serve a quem nao pode esperar nem suspender, como o callback do gravador. */
  fun refresh(context: Context) {
    val app = context.applicationContext
    scope.launch { update(app) }
  }

  suspend fun update(context: Context) {
    val app = context.applicationContext
    val manager = AppWidgetManager.getInstance(app)
    val ids = manager.getAppWidgetIds(ComponentName(app, DayWidgetProvider::class.java))
    // Sem widget na home nao ha o que desenhar, e a leitura do banco seria custo a toa.
    if (ids.isEmpty()) return

    val shown =
      try {
        val progress = NotifyEntryPoint.notify(app).cupRecorder.todayProgress()
        Shown(progress.subtitle(), progressPercent(progress.total, progress.target))
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w(TAG, "Nao consegui ler o progresso do dia, mantendo o ultimo valor", e)
        lastShown ?: Shown(app.getString(R.string.widget_no_data), 0)
      }
    lastShown = shown

    manager.updateAppWidget(ids, buildViews(app, shown))
  }

  private fun buildViews(context: Context, shown: Shown): RemoteViews =
    RemoteViews(context.packageName, R.layout.widget_day).apply {
      setTextViewText(R.id.widget_progress_text, shown.text)
      setProgressBar(R.id.widget_progress_bar, 100, shown.percent, false)
      setOnClickPendingIntent(R.id.widget_root, openAppIntent(context))
      setOnClickPendingIntent(R.id.widget_add_cup, addCupIntent(context))
    }

  private fun openAppIntent(context: Context): PendingIntent =
    PendingIntent.getActivity(
      context,
      REQUEST_OPEN_APP,
      Intent(context, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

  private fun addCupIntent(context: Context): PendingIntent =
    PendingIntent.getBroadcast(
      context,
      REQUEST_ADD_CUP,
      Intent(context, DayWidgetProvider::class.java).setAction(DayWidgetProvider.ACTION_ADD_CUP),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}
