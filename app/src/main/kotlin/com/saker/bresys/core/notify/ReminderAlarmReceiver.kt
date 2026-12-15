package com.saker.bresys.core.notify

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.data.EventRepository
import com.saker.bresys.core.data.ReminderLogRepository
import com.saker.bresys.core.data.ReminderRepository
import com.saker.bresys.core.data.lastRegistrationAt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId

/**
 * A sequencia de um disparo, fora do receiver para ter teste: receiver nao se
 * instancia na JVM, e a ordem destas chamadas ja custou um desfecho errado no
 * aparelho.
 */
internal suspend fun handleReminderFire(
  reminders: ReminderRepository,
  logs: ReminderLogRepository,
  events: EventRepository,
  notifier: Notifier,
  scheduler: ReminderScheduler,
  reminderId: String,
  scheduledAt: Instant,
  now: Instant,
  zone: ZoneId = APP_ZONE,
) {
  val reminder = reminders.byId(reminderId) ?: return

  // O silencio so era conferido ao agendar, e o alarme inexato que a MIUI ou o Doze
  // atrasa chega dentro dele. Calado, o slot sai do log como num reagendamento:
  // marcado como disparo, viraria ignorado e contaria para a pausa sem ninguem ver.
  if (reminder.silentWindows.silences(now, zone)) {
    logs.discardOpenSlotsFrom(reminderId, scheduledAt)
    logs.closeStaleSlots(now)
    scheduler.schedule(reminder, now)
    return
  }

  // O disparo e registrado antes de fechar os vencidos, e nao o contrario. O alarme
  // e inexato e chega atrasado, entao o slot que esta vibrando agora ja venceu: na
  // ordem inversa ele era fechado como `missed` e so depois corrigido para `fired`,
  // e um processo morto no meio deixava "nao disparou" gravado num lembrete que
  // vibrou. Nesta ordem o `staleIgnored` tambem passa a enxergar este disparo como o
  // slot posterior que fecha o anterior, que e o que aquela consulta promete.
  logs.markFired(reminderId, scheduledAt, now)
  logs.closeStaleSlots(now)

  val registeredAt = events.lastRegistrationAt(reminder)
  val escalation =
    if (reminder.escalate) escalationLevel(logs.consecutiveIgnored(reminderId, registeredAt))
    else EscalationLevel.NONE
  notifier.notifyReminder(reminder, scheduledAt, escalation)

  // O reagendamento devolve `null` e nao agenda nada quando o limite de ignorados
  // foi atingido. A retomada vem do registro, nao do tempo.
  scheduler.schedule(reminder, now)
}

/**
 * Recebe o alarme, fecha o que ficou para tras, registra o disparo, notifica e
 * reagenda.
 *
 * O trabalho sai da thread principal do receiver com `goAsync`, porque tudo aqui
 * toca banco e o receiver tem poucos segundos de vida antes de o sistema derrubar
 * o processo.
 */
class ReminderAlarmReceiver : BroadcastReceiver() {

  override fun onReceive(context: Context, intent: Intent) {
    val reminderId = intent.getStringExtra(EXTRA_REMINDER_ID) ?: return
    val scheduledMillis = intent.getLongExtra(EXTRA_SCHEDULED_AT, 0L)
    if (scheduledMillis <= 0L) return

    val app = context.applicationContext
    val scheduledAt = Instant.ofEpochMilli(scheduledMillis)
    val pending = goAsync()
    CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
      try {
        handle(app, reminderId, scheduledAt)
      } finally {
        pending.finish()
      }
    }
  }

  private suspend fun handle(context: Context, reminderId: String, scheduledAt: Instant) {
    val data = NotifyEntryPoint.data(context)
    val notify = NotifyEntryPoint.notify(context)
    handleReminderFire(
      reminders = data.reminders,
      logs = data.reminderLogs,
      events = data.events,
      notifier = notify.notifier,
      scheduler = notify.scheduler,
      reminderId = reminderId,
      scheduledAt = scheduledAt,
      now = data.clock.instant(),
    )
  }

  companion object {
    const val ACTION_FIRE: String = "com.saker.bresys.action.REMINDER_FIRE"
    const val EXTRA_REMINDER_ID: String = "reminder_id"
    const val EXTRA_SCHEDULED_AT: String = "scheduled_at"

    fun intent(context: Context, reminderId: String, scheduledAt: Instant): Intent =
      Intent(context, ReminderAlarmReceiver::class.java).apply {
        action = ACTION_FIRE
        putExtra(EXTRA_REMINDER_ID, reminderId)
        putExtra(EXTRA_SCHEDULED_AT, scheduledAt.toEpochMilli())
      }
  }
}
