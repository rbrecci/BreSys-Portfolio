package com.saker.bresys.core.notify

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.saker.bresys.core.data.REMINDER_ID_KEY
import com.saker.bresys.core.data.Reminder
import com.saker.bresys.core.data.ReminderKind
import com.saker.bresys.core.data.eventType
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.UUID

/**
 * So a agua leva o passo do lembrete: nenhuma tela configura passo para os outros tipos, e o
 * padrao 1 "cup" gravado num remedio nao quer dizer nada. Os outros levam o `reminder_id`,
 * que e o que separa o registro de um do registro de outro dentro de `HABIT_CHECK`.
 */
internal fun reminderActionEvent(reminder: Reminder, eventId: String, now: Instant): Event {
  val isWater = reminder.kind == ReminderKind.WATER
  return Event(
    id = eventId,
    occurredAt = now,
    type = reminder.kind.eventType,
    source = EventSource.REMINDER,
    title = reminder.name,
    quantity = reminder.stepQuantity.takeIf { isWater },
    unit = reminder.stepUnit.takeIf { isWater },
    status = EventStatus.CONFIRMED,
    metadata = if (isWater) emptyMap() else mapOf(REMINDER_ID_KEY to reminder.id),
  )
}

/**
 * Botao "Registrar" da notificacao. Grava o evento e fecha a notificacao sem abrir
 * o app, que e o unico jeito de o lembrete custar um toque.
 *
 * O evento nasce `CONFIRMED` porque o toque no botao ja e a confirmacao. Confirmacao
 * em segundo plano so e exigida do que vem de voz ou de regra.
 */
class ReminderActionReceiver : BroadcastReceiver() {

  override fun onReceive(context: Context, intent: Intent) {
    val reminderId = intent.getStringExtra(EXTRA_REMINDER_ID) ?: return
    val app = context.applicationContext
    val pending = goAsync()
    CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
      try {
        handle(app, reminderId)
      } finally {
        pending.finish()
      }
    }
  }

  private suspend fun handle(context: Context, reminderId: String) {
    val data = NotifyEntryPoint.data(context)
    val notify = NotifyEntryPoint.notify(context)
    val reminder = data.reminders.byId(reminderId) ?: return
    val now = data.clock.instant()

    // O slot e reivindicado antes de o evento existir, e o id do evento nasce aqui
    // para poder viajar nessa reivindicacao. Quem nao reivindicou e o segundo toque
    // de um toque duplo, e ele nao pode gravar um copo que nao foi bebido.
    val eventId = UUID.randomUUID().toString()
    val claimed = data.reminderLogs.markActed(reminderId, now, eventId)
    notify.notifier.cancelReminder(reminderId)
    if (!claimed) return

    data.events.record(reminderActionEvent(reminder, eventId, now))

    // Reagenda porque o registro e justamente o que levanta a pausa por ignorados.
    notify.scheduler.schedule(reminder, now)
    WidgetRefresher.refresh(context)
  }

  companion object {
    const val ACTION_REGISTER: String = "com.saker.bresys.action.REMINDER_REGISTER"
    const val EXTRA_REMINDER_ID: String = "reminder_id"

    fun pendingIntent(context: Context, reminderId: String): PendingIntent {
      val intent = Intent(context, ReminderActionReceiver::class.java).apply {
        action = ACTION_REGISTER
        putExtra(EXTRA_REMINDER_ID, reminderId)
      }
      return PendingIntent.getBroadcast(
        context,
        stableRequestCode(reminderId),
        intent,
        // Imutavel porque quem recebe o `PendingIntent` nao tem motivo para alterar
        // o alvo nem os extras, e mutavel seria superficie de ataque de graca.
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
      )
    }
  }
}
