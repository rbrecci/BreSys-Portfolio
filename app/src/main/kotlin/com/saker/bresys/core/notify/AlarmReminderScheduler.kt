package com.saker.bresys.core.notify

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.util.Log
import com.saker.bresys.core.data.EventRepository
import com.saker.bresys.core.data.Reminder
import com.saker.bresys.core.data.ReminderLogRepository
import com.saker.bresys.core.data.ReminderRepository
import java.time.Clock
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

private const val TAG = "BreSysAlarm"

/**
 * Agendamento com `AlarmManager.setAndAllowWhileIdle`.
 *
 * Nao e alarme exato de proposito: dois minutos de atraso nao mudam nada para
 * beber agua, e a politica da Play Store restringe alarme exato a despertador,
 * calendario e chamada agendada. O `AllowWhileIdle` e obrigatorio porque sem ele o
 * Doze adia o alarme com a tela apagada, que e justamente quando se esquece de
 * beber agua.
 *
 * Reagenda a cada disparo em vez de usar `setRepeating`, que ja nasceu inexato e
 * ainda calcularia a proxima hora com a regra antiga, sem janela de silencio nem
 * pausa por lembrete ignorado.
 */
class AlarmReminderScheduler(
  context: Context,
  reminders: ReminderRepository,
  logs: ReminderLogRepository,
  events: EventRepository,
  calculator: NextFireCalculator,
  clock: Clock,
  notifier: Notifier = DefaultNotifier(context.applicationContext),
) : ReminderScheduler {

  // Nome diferente do parametro de proposito: dentro do corpo da classe o parametro
  // de construtor sombreia a propriedade, e `context.getSystemService` logo abaixo
  // pegaria o `Context` cru, vazando Activity se alguem construir o agendador com uma.
  private val appContext: Context = context.applicationContext
  private val alarmManager = appContext.getSystemService(AlarmManager::class.java)
  private val scheduling = ReminderScheduling(
    reminders, logs, events, calculator, notifier, clock,
    cancelAlarm = ::cancelAlarm,
    registerAlarm = { id, at ->
      alarmManager?.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toEpochMilli(), alarmIntent(id, at))
      trace(calls.incrementAndGet(), "set", id, "slot=$at")
    },
  )

  override suspend fun schedule(reminder: Reminder, from: Instant) {
    val call = calls.incrementAndGet()
    trace(call, "inicio", reminder.id)
    scheduling.schedule(reminder, from)
    trace(call, "fim", reminder.id)
  }

  override suspend fun cancel(reminderId: String) {
    scheduling.cancel(reminderId)
  }

  override suspend fun rescheduleAll() {
    scheduling.rescheduleAll()
  }

  override suspend fun restoreSchedules() = scheduling.restoreSchedules()

  // INSTRUMENTACAO do defeito aberto em docs/08 (slot gravado e alarme ausente no
  // `dumpsys alarm`). Sai quando a causa for provada. `piVivo` e o `PendingIntent` ainda
  // registrado no sistema: se virar falso logo depois do `set`, o agendador entregou ao
  // AlarmManager um `PendingIntent` que outra chamada acabou de cancelar.
  private val calls = AtomicInteger()

  private fun trace(call: Int, stage: String, reminderId: String, detail: String = "") {
    val piVivo = PendingIntent.getBroadcast(
      appContext,
      stableRequestCode(reminderId),
      ReminderAlarmReceiver.intent(appContext, reminderId, Instant.EPOCH),
      PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
    ) != null
    Log.i(TAG, "#$call $stage $reminderId $detail piVivo=$piVivo thread=${Thread.currentThread().name}")
  }

  private fun alarmIntent(reminderId: String, scheduledAt: Instant): PendingIntent =
    PendingIntent.getBroadcast(
      appContext,
      stableRequestCode(reminderId),
      ReminderAlarmReceiver.intent(appContext, reminderId, scheduledAt),
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

  private fun cancelAlarm(reminderId: String) {
    // `FLAG_NO_CREATE` devolve o `PendingIntent` ja existente, se houver. O casamento
    // ignora extras, entao o `scheduledAt` zerado aqui nao atrapalha.
    val existing = PendingIntent.getBroadcast(
      appContext,
      stableRequestCode(reminderId),
      ReminderAlarmReceiver.intent(appContext, reminderId, Instant.EPOCH),
      PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
    ) ?: return
    alarmManager?.cancel(existing)
    existing.cancel()
  }
}
