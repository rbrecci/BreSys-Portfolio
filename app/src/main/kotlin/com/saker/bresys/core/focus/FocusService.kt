package com.saker.bresys.core.focus

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.saker.bresys.BreSysApp
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.notify.MiuiSetup
import com.saker.bresys.core.notify.NotificationChannels
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val RUN_NOTIFICATION_ID = 7101
private const val DONE_NOTIFICATION_ID = 7102

/** O fim e medido pelo relogio a cada fatia porque `delay` pode estourar com o aparelho em suspensao. */
private const val SLICE_MS = 30_000L

/**
 * Cronometro de foco em primeiro plano. A sessao ja foi gravada pela tela, e o servico monta a
 * notificacao so com os extras para chamar `startForeground` na hora, sem ler o DataStore.
 *
 * `START_NOT_STICKY` porque um reinicio do sistema nao traria extras para remontar a notificacao:
 * a recuperacao e da tela, pelo `focusStatus`.
 */
class FocusService : Service() {

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private var waitJob: Job? = null

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    when (intent?.action) {
      ACTION_START -> start(intent)
      ACTION_STOP -> stop()
      else -> stopSelf()
    }
    return START_NOT_STICKY
  }

  override fun onDestroy() {
    isAlive = false
    scope.cancel()
    super.onDestroy()
  }

  private fun start(intent: Intent) {
    val endsAt = Instant.ofEpochMilli(intent.getLongExtra(EXTRA_ENDS_AT_MS, 0L))
    val title = intent.getStringExtra(EXTRA_TITLE)
    NotificationChannels.ensureFocus(this)
    val notification = runNotification(endsAt, title)
    if (Build.VERSION.SDK_INT >= 34) {
      startForeground(RUN_NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
    } else {
      startForeground(RUN_NOTIFICATION_ID, notification)
    }
    isAlive = true

    // Um START repetido recria a notificacao com o mesmo id e troca a espera, nunca abre outra.
    waitJob?.cancel()
    waitJob = scope.launch {
      waitUntil(endsAt)
      // Depois do fim nao se cancela: uma parada nesse instante nao pode cortar o meio entre gravar e limpar.
      withContext(NonCancellable) { complete() }
    }
  }

  private fun stop() {
    waitJob?.cancel()
    scope.launch {
      try {
        container().focusRecorder.finish(FocusOutcome.STOPPED)
      } finally {
        shutDown()
      }
    }
  }

  private suspend fun waitUntil(endsAt: Instant) {
    val clock = container().clock
    while (true) {
      val remaining = Duration.between(clock.instant(), endsAt).toMillis()
      if (remaining <= 0) return
      delay(minOf(remaining, SLICE_MS))
    }
  }

  private suspend fun complete() {
    try {
      // Nulo quando o alarme de seguranca ja gravou e avisou: o aviso nao se repete.
      container().focusRecorder.finish(FocusOutcome.COMPLETED)?.let { postFocusDone(this, it) }
    } finally {
      shutDown()
    }
  }

  private fun shutDown() {
    FocusEndReceiver.cancel(this)
    stopForeground(STOP_FOREGROUND_REMOVE)
    stopSelf()
  }

  private fun container(): AppContainer = focusContainer(this)

  private fun runNotification(endsAt: Instant, title: String?) =
    NotificationCompat.Builder(this, NotificationChannels.FOCUS_RUN_CHANNEL_ID)
      // Icone do framework pelo mesmo motivo do lembrete: o modulo nao tem drawable proprio ainda.
      .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
      .setContentTitle(if (title.isNullOrBlank()) "Foco" else "Foco: $title")
      .setWhen(endsAt.toEpochMilli())
      .setShowWhen(true)
      .setUsesChronometer(true)
      .setChronometerCountDown(true)
      .setOngoing(true)
      .setOnlyAlertOnce(true)
      .setCategory(NotificationCompat.CATEGORY_STOPWATCH)
      .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
      .setContentIntent(openAppIntent(this))
      .addAction(
        android.R.drawable.ic_menu_close_clear_cancel,
        "Parar",
        PendingIntent.getService(
          this,
          RUN_NOTIFICATION_ID,
          stopIntent(this),
          PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        ),
      )
      .build()

  companion object {
    const val ACTION_START: String = "com.saker.bresys.action.FOCUS_START"
    const val ACTION_STOP: String = "com.saker.bresys.action.FOCUS_STOP"
    const val EXTRA_ENDS_AT_MS: String = "ends_at_ms"
    const val EXTRA_TITLE: String = "title"

    /** Zera com o processo, e e essa a leitura correta do `serviceAlive` do `focusStatus`. */
    @Volatile
    var isAlive: Boolean = false
      private set

    /**
     * A sessao ja tem de estar gravada por `focusRecorder.start`. Agenda o alarme de seguranca junto,
     * para a tela nao poder iniciar o servico sem a rede.
     */
    fun start(context: Context, session: FocusSession) {
      val app = context.applicationContext
      FocusEndReceiver.schedule(app, session.endsAt)
      ContextCompat.startForegroundService(
        app,
        Intent(app, FocusService::class.java)
          .setAction(ACTION_START)
          .putExtra(EXTRA_ENDS_AT_MS, session.endsAt.toEpochMilli())
          .putExtra(EXTRA_TITLE, session.title),
      )
    }

    fun stop(context: Context) {
      context.applicationContext.startService(stopIntent(context.applicationContext))
    }

    private fun stopIntent(context: Context): Intent =
      Intent(context, FocusService::class.java).setAction(ACTION_STOP)
  }
}

/**
 * Servico e receiver acordam sem tela, e o gravador tem de ser o mesmo do app: o `Mutex` dele so
 * serializa chamadas feitas pela mesma instancia. A `Application` monta o container antes de qualquer
 * componente do processo.
 */
internal fun focusContainer(context: Context): AppContainer =
  (context.applicationContext as BreSysApp).container

/** Sem permissao de notificacao o evento ja foi gravado e so o aviso se perde. */
internal fun postFocusDone(context: Context, event: Event) {
  if (!MiuiSetup.notificationsGranted(context) || !NotificationManagerCompat.from(context).areNotificationsEnabled()) {
    return
  }
  NotificationChannels.ensureFocus(context)
  val minutes = event.quantity?.toInt() ?: 0
  val notification = NotificationCompat.Builder(context, NotificationChannels.FOCUS_DONE_CHANNEL_ID)
    .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
    .setContentTitle("Foco concluído")
    .setContentText("${event.title ?: "Foco"}: $minutes min.")
    .setCategory(NotificationCompat.CATEGORY_ALARM)
    .setAutoCancel(true)
    .setOnlyAlertOnce(true)
    .setContentIntent(openAppIntent(context))
    .build()
  NotificationManagerCompat.from(context).notify(DONE_NOTIFICATION_ID, notification)
}

private fun openAppIntent(context: Context): PendingIntent? {
  val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return null
  return PendingIntent.getActivity(
    context,
    DONE_NOTIFICATION_ID,
    launch,
    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
  )
}
