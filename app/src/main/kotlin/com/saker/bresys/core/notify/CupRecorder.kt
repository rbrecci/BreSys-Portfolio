package com.saker.bresys.core.notify

import com.saker.bresys.core.data.EventRepository
import com.saker.bresys.core.data.Reminder
import com.saker.bresys.core.data.ReminderKind
import com.saker.bresys.core.data.ReminderLogRepository
import com.saker.bresys.core.data.ReminderRepository
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.first

/** Agua bebida hoje contra a meta efetiva. `target` e nulo quando nao ha meta. */
data class CupProgress(val total: Double, val target: Double?, val unit: String) {

  fun subtitle(): String =
    if (target == null) "${plain(total)} $unit" else "${plain(total)} de ${plain(target)} $unit"

  // 1000.0 vira "1000", mas 1.5 continua "1.5": copo de unidade fracionada existe.
  private fun plain(value: Double): String =
    if (value % 1.0 == 0.0) value.toLong().toString() else value.toString()
}

/**
 * Registra um copo de agua. Existe uma classe so porque o copo nasce de varios
 * lugares (botao da tela Hoje, tile, widget), e cada copia da regra divergia das
 * outras: o botao da tela nao fechava o slot do lembrete, e o log de saude acusava
 * "ignorado" num ciclo em que a pessoa tinha bebido.
 *
 * Fica em `core/notify` e nao em `core/data` porque mexe em alarme e notificacao, e
 * `data` nao conhece essas camadas. Quem chama de fora de tela alcanca esta classe
 * por `NotifyEntryPoint`.
 */
class CupRecorder(
  private val events: EventRepository,
  private val reminders: ReminderRepository,
  private val reminderLogs: ReminderLogRepository,
  private val notifier: Notifier,
  private val scheduler: ReminderScheduler,
  private val clock: Clock,
  // Para quem mostra o total do dia (o widget) redesenhar depois de um copo gravado
  // por qualquer origem. Padrao vazio porque os testes nao precisam dele.
  private val onRecorded: () -> Unit = {},
  private val readWaterTarget: suspend () -> Double? = {
    reminders.observeAll().first().firstOrNull { it.kind == ReminderKind.WATER }?.dailyTarget
  },
) {

  suspend fun recordCup(): Event {
    val reminder = waterReminder()
    val event =
      Event(
        id = UUID.randomUUID().toString(),
        occurredAt = clock.instant(),
        type = EventType.WATER,
        source = EventSource.MANUAL,
        title = "Copo de agua",
        quantity = reminder?.stepQuantity ?: DEFAULT_QUANTITY,
        unit = reminder?.stepUnit ?: DEFAULT_UNIT,
        status = EventStatus.CONFIRMED,
      )
    recordWater(event)
    return event
  }

  /**
   * Agua que ja chega montada, como a da voz. Passa pelo mesmo fechamento de slot e
   * pelo mesmo rearme do botao, porque a voz gravando direto deixava o lembrete
   * pausado por ignorados mudo para sempre.
   */
  suspend fun recordWater(event: Event) {
    val now = clock.instant()
    val reminder = waterReminder()

    if (reminder != null && answersOpenSlot(reminder, event, now)) {
      // O retorno e ignorado de proposito: toque manual sempre grava. Falso aqui so
      // quer dizer que nao havia slot em aberto, nao que o copo nao foi bebido.
      reminderLogs.markActed(reminder.id, now, event.id)
      notifier.cancelReminder(reminder.id)
    }

    events.record(event)

    // Registrar levanta a pausa por ignorados, mas levantar a contagem nao rearma
    // o alarme sozinho. Pausado o lembrete nao dispara nem notifica, entao nenhum
    // dos outros caminhos que chamam o agendador roda, e sem esta linha ele fica
    // mudo para sempre depois do primeiro `skip_after_ignored`.
    reminder?.let { scheduler.schedule(it, now) }
    onRecorded()
  }

  /**
   * "Ontem bebi um copo" nao responde a notificacao de agora. O intervalo do lembrete
   * e a medida do slot: copo bebido dentro dele e resposta, antes dele nao.
   */
  private fun answersOpenSlot(reminder: Reminder, event: Event, now: Instant): Boolean {
    val every = reminder.schedule.everyMinutes ?: return true
    return !event.occurredAt.isBefore(now.minus(Duration.ofMinutes(every.toLong())))
  }

  suspend fun todayProgress(): CupProgress {
    val reminder = waterReminder()
    val total = events.observeDailyTotal(EventType.WATER, LocalDate.now(clock)).first()
    return CupProgress(total, readWaterTarget(), reminder?.stepUnit ?: DEFAULT_UNIT)
  }

  private suspend fun waterReminder() =
    reminders.observeAll().first().firstOrNull { it.kind == ReminderKind.WATER }

  private companion object {
    const val DEFAULT_QUANTITY = 500.0
    const val DEFAULT_UNIT = "ml"
  }
}
