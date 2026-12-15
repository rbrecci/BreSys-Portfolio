package com.saker.bresys.core.notify

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.saker.bresys.core.data.Reminder
import com.saker.bresys.core.data.ReminderKind
import java.time.Instant

/**
 * Notificacao do lembrete: vibra, nao toca, e traz o botao que registra sem abrir
 * o app.
 */
class DefaultNotifier(context: Context) : Notifier {

  private val context: Context = context.applicationContext

  override fun ensureChannel(reminder: Reminder) {
    NotificationChannels.ensure(context, reminder)
  }

  override fun notifyReminder(reminder: Reminder, scheduledAt: Instant, escalation: EscalationLevel) {
    ensureChannel(reminder)
    val channelId = when (escalation) {
      EscalationLevel.NONE -> reminder.channelId
      EscalationLevel.LOUD -> NotificationChannels.escalatedChannelIdOf(reminder.channelId)
      EscalationLevel.URGENT -> NotificationChannels.urgentChannelIdOf(reminder.channelId)
    }
    val code = stableRequestCode(reminder.id)
    val notification = NotificationCompat.Builder(context, channelId)
      // Icone do framework porque o modulo nao tem drawable proprio ainda.
      .setSmallIcon(android.R.drawable.ic_popup_reminder)
      .setContentTitle(
        if (reminder.kind == ReminderKind.WATER && reminder.name == "Agua") "Água" else reminder.name,
      )
      .setContentText(messageOf(reminder.kind))
      .setWhen(scheduledAt.toEpochMilli())
      .setShowWhen(true)
      .setCategory(NotificationCompat.CATEGORY_REMINDER)
      .setAutoCancel(true)
      .setContentIntent(openAppIntent(code))
      .addAction(
        android.R.drawable.ic_menu_add,
        "Registrar",
        ReminderActionReceiver.pendingIntent(context, reminder.id),
      )
      .build()
    NotificationManagerCompat.from(context).notify(code, notification)
  }

  override fun cancelReminder(reminderId: String) {
    NotificationManagerCompat.from(context).cancel(stableRequestCode(reminderId))
  }

  /**
   * Le o canal real no sistema em vez do que o app pediu, porque o usuario pode ter
   * desligado a vibracao nas configuracoes e o app nao reverte isso. A tela de
   * diagnostico avisa, nao forca.
   */
  override fun channelVibrationEnabled(reminder: Reminder): Boolean {
    val manager = context.getSystemService(NotificationManager::class.java) ?: return false
    val channel = manager.getNotificationChannel(reminder.channelId) ?: return false
    return channel.shouldVibrate() && channel.importance != NotificationManager.IMPORTANCE_NONE
  }

  private fun openAppIntent(code: Int): PendingIntent? {
    val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return null
    return PendingIntent.getActivity(
      context,
      code,
      launch,
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
  }

  private fun messageOf(kind: ReminderKind): String = when (kind) {
    ReminderKind.WATER -> "Hora de beber água. Toque em Registrar."
    ReminderKind.STRETCH -> "Hora de levantar e alongar. Toque em Registrar."
    ReminderKind.MEDICINE -> "Hora do remédio. Toque em Registrar."
    ReminderKind.CUSTOM -> "Está na hora. Toque em Registrar."
  }
}
