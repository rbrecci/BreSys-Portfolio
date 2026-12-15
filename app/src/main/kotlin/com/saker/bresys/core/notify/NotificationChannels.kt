package com.saker.bresys.core.notify

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import com.saker.bresys.core.data.Reminder
import com.saker.bresys.core.data.ReminderKind

/**
 * Canais de notificacao do motor de lembretes.
 *
 * Tres coisas aqui parecem arbitrarias e nao sao:
 *
 * 1. A importancia e `IMPORTANCE_DEFAULT` e nao `IMPORTANCE_LOW` porque
 *    `IMPORTANCE_LOW` e silencioso por completo e nao vibra. O requisito do modulo
 *    e vibrar sem som, e isso se escreve com `IMPORTANCE_DEFAULT` mais
 *    `setSound(null, null)`.
 * 2. O id nasce versionado (`water_v1`) porque som, vibracao e importancia de um
 *    canal ficam imutaveis depois do primeiro `createNotificationChannel`. Mudar
 *    o padrao de vibracao exige id novo, entao a troca vira `water_v2` e migra.
 * 3. A escalada mora em canal proprio em vez de no builder. Em Android 8 e acima
 *    o `setVibrate` do builder e ignorado quando existe canal, e a configuracao do
 *    canal base nao pode ser alterada, entao a unica forma honesta de vibrar mais
 *    longo e um segundo canal com o padrao dobrado. Um canal a mais, `_urgent`, e o
 *    segundo nivel da escalada e repete o padrao tres vezes.
 */
object NotificationChannels {

  /** Sufixo do canal de escalada. O id completo continua versionado pelo canal base. */
  private const val ESCALATED_SUFFIX = "_loud"

  fun escalatedChannelIdOf(channelId: String): String = channelId + ESCALATED_SUFFIX

  /** Canal do segundo nivel da escalada, que repete o padrao tres vezes. */
  private const val URGENT_SUFFIX = "_urgent"
  private const val URGENT_REPEATS = 3
  private const val URGENT_GAP_MS = 600L

  fun urgentChannelIdOf(channelId: String): String = channelId + URGENT_SUFFIX

  /** Versionado pelo mesmo motivo do `water_v1`: vibracao e importancia do canal nao mudam depois de criado. */
  const val AGENDA_CHANNEL_ID = "agenda_v1"

  private val AGENDA_VIBRATION = listOf(0L, 180L, 120L, 180L)

  /** Aviso de data (documento, aniversario): vibra e nao toca, como o lembrete de agua. */
  fun ensureAgenda(context: Context) {
    val manager = context.getSystemService(NotificationManager::class.java) ?: return
    manager.createNotificationChannel(build(AGENDA_CHANNEL_ID, "Agenda de datas", AGENDA_VIBRATION))
  }

  /** Versionados pelo mesmo motivo do `water_v1`. */
  const val FOCUS_RUN_CHANNEL_ID = "focus_run_v1"
  const val FOCUS_DONE_CHANNEL_ID = "focus_done_v1"

  /**
   * O canal da contagem e `IMPORTANCE_LOW` porque a notificacao e continua e nao deve vibrar nem
   * tocar; so o aviso de termino vibra, no mesmo padrao do aviso de agenda.
   */
  fun ensureFocus(context: Context) {
    val manager = context.getSystemService(NotificationManager::class.java) ?: return
    manager.createNotificationChannel(
      NotificationChannel(FOCUS_RUN_CHANNEL_ID, "Foco em andamento", NotificationManager.IMPORTANCE_LOW).apply {
        setSound(null, null)
        enableVibration(false)
        setShowBadge(false)
      },
    )
    manager.createNotificationChannel(build(FOCUS_DONE_CHANNEL_ID, "Foco concluído", AGENDA_VIBRATION))
  }

  /**
   * Cria o canal base e os dois de escalada do lembrete. Chamar de novo com os mesmos
   * valores e inocuo, o sistema so ignora.
   */
  fun ensure(context: Context, reminder: Reminder) {
    val manager = context.getSystemService(NotificationManager::class.java) ?: return
    manager.createNotificationChannel(
      build(reminder.channelId, displayNameOf(reminder.kind), reminder.vibrationPattern),
    )
    manager.createNotificationChannel(
      build(
        escalatedChannelIdOf(reminder.channelId),
        displayNameOf(reminder.kind) + " insistente",
        escalatedPatternOf(reminder.vibrationPattern),
      ),
    )
    manager.createNotificationChannel(
      build(
        urgentChannelIdOf(reminder.channelId),
        displayNameOf(reminder.kind) + " urgente",
        urgentPatternOf(reminder.vibrationPattern),
      ),
    )
  }

  /**
   * Dobra o tempo de cada pulso e mantem as esperas. O padrao e uma lista de
   * espera e vibracao alternadas comecando pela espera, entao o pulso esta nos
   * indices impares.
   */
  fun escalatedPatternOf(pattern: List<Long>): List<Long> =
    pattern.mapIndexed { index, value -> if (index % 2 == 1) value * 2 else value }

  /**
   * Repete o padrao tres vezes. A primeira espera de cada repeticao vira a pausa fixa,
   * senao o fim de uma repeticao emendaria no comeco da seguinte.
   */
  fun urgentPatternOf(pattern: List<Long>): List<Long> =
    pattern + List(URGENT_REPEATS - 1) { listOf(URGENT_GAP_MS) + pattern.drop(1) }.flatten()

  private fun build(id: String, name: String, pattern: List<Long>): NotificationChannel =
    NotificationChannel(id, name, NotificationManager.IMPORTANCE_DEFAULT).apply {
      setSound(null, null)
      enableVibration(true)
      vibrationPattern = pattern.toLongArray()
      setShowBadge(false)
    }

  private fun displayNameOf(kind: ReminderKind): String = when (kind) {
    ReminderKind.WATER -> "Hidratação"
    ReminderKind.STRETCH -> "Alongamento"
    ReminderKind.MEDICINE -> "Remédio"
    ReminderKind.CUSTOM -> "Lembretes"
  }
}

/**
 * Request code e id de notificacao derivados do id do lembrete. Precisa ser
 * estavel entre processos porque o `PendingIntent` agendado hoje tem que casar com
 * o cancelamento de amanha, depois de o processo ter morrido.
 */
internal fun stableRequestCode(reminderId: String): Int = reminderId.hashCode() and 0x7fffffff
