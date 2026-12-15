package com.saker.bresys.core.notify

import com.saker.bresys.core.data.Reminder
import com.saker.bresys.core.data.SilentWindow
import java.time.Instant
import java.time.ZoneId

/**
 * Contrato do agendamento. A tela de lembrete e o repositorio chamam isso sem
 * saber que por tras existe `AlarmManager`, e o teste da regra de proximo disparo
 * nao precisa de aparelho.
 */
interface ReminderScheduler {
  /** Agenda o proximo disparo do lembrete e registra o slot no log. */
  suspend fun schedule(reminder: Reminder, from: Instant = Instant.now())

  suspend fun cancel(reminderId: String)

  /** Reagenda tudo que esta habilitado. Usado no boot e depois de atualizar o app. */
  suspend fun rescheduleAll()

  suspend fun restoreSchedules()
}

/**
 * Decide quando o lembrete deve vibrar de novo.
 *
 * Fica separado do `AlarmManager` de proposito: e a regra que precisa de teste,
 * porque nela moram a janela de atividade, a janela de silencio e a pausa por
 * notificacao ignorada.
 */
interface NextFireCalculator {
  /**
   * Proximo instante de disparo, ou `null` quando o lembrete deve pausar.
   *
   * Pausa acontece quando os ultimos `skipAfterIgnored` disparos foram ignorados,
   * e nesse caso nada e reagendado ate o proximo registro, porque dividia
   * acumulada de copo atrasado so gera culpa.
   */
  fun next(reminder: Reminder, from: Instant, consecutiveIgnored: Int): Instant?
}

/** O que o motor de notificacao sabe fazer. */
interface Notifier {
  /** Cria ou confirma o canal do lembrete. Canal existente nao muda de configuracao. */
  fun ensureChannel(reminder: Reminder)

  fun notifyReminder(reminder: Reminder, scheduledAt: Instant, escalation: EscalationLevel)

  fun cancelReminder(reminderId: String)

  /**
   * O usuario pode ter desligado a vibracao do canal nas configuracoes do sistema.
   *
   * Recebe o lembrete, e nao o id do canal, porque o id depende do padrao de
   * vibracao escolhido: quem sabe qual canal e o certo e o proprio lembrete.
   */
  fun channelVibrationEnabled(reminder: Reminder): Boolean
}

/**
 * Verdadeiro quando o instante cai numa janela de silencio. Janela com `from` maior
 * que `to` atravessa a meia noite; o inicio conta como silencio e o fim nao.
 */
internal fun List<SilentWindow>.silences(instant: Instant, zone: ZoneId): Boolean {
  val time = instant.atZone(zone).toLocalTime()
  return any { window ->
    if (window.from <= window.to) time >= window.from && time < window.to
    else time >= window.from || time < window.to
  }
}
