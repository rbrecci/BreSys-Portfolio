package com.saker.bresys.core.focus

import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import java.time.Duration
import java.time.Instant

val FOCUS_PRESETS = listOf(15, 25, 50)
const val FOCUS_DEFAULT_MINUTES = 25

/** Folga depois do fim para o servico, ainda vivo, gravar a sessao antes de a tela cobrar. */
private const val GRACE_SECONDS = 30L

/** `COMPLETED` grava o planejado e `STOPPED` grava o decorrido. */
enum class FocusOutcome(val wire: String) {
  COMPLETED("completed"),
  STOPPED("stopped"),
}

enum class FocusStatus { IDLE, RUNNING, INTERRUPTED, ENDED_UNRECORDED }

/** `startedAt` em milissegundos: e ele que vira a `dedupe_key`, e o DataStore guarda milissegundos. */
data class FocusSession(
  val startedAt: Instant,
  val plannedMinutes: Int,
  val itemId: String? = null,
  val title: String? = null,
) {
  val endsAt: Instant get() = startedAt.plusSeconds(plannedMinutes * 60L)
}

/** Minutos inteiros entre o inicio e `min(now, endsAt)`. Relogio que andou para tras da 0. */
fun elapsedMinutes(session: FocusSession, now: Instant): Int {
  val until = if (now < session.endsAt) now else session.endsAt
  return Duration.between(session.startedAt, until).toMinutes().coerceAtLeast(0).toInt()
}

/** Nulo quando `STOPPED` com menos de 1 minuto: nao ha o que registrar. */
fun focusEvent(session: FocusSession, now: Instant, outcome: FocusOutcome, id: String): Event? {
  val minutes =
    when (outcome) {
      FocusOutcome.COMPLETED -> session.plannedMinutes
      FocusOutcome.STOPPED -> elapsedMinutes(session, now)
    }
  if (minutes < 1) return null
  return Event(
    id = id,
    occurredAt = session.startedAt,
    type = EventType.FOCUS,
    source = EventSource.MANUAL,
    status = EventStatus.CONFIRMED,
    title = session.title ?: "Foco",
    quantity = minutes.toDouble(),
    unit = "min",
    dedupeKey = "focus:${session.startedAt.toEpochMilli()}",
    metadata =
      buildMap {
        put("planned_min", session.plannedMinutes.toString())
        put("outcome", outcome.wire)
        session.itemId?.let { put("item_id", it) }
      },
  )
}

/**
 * `serviceAlive` vem do campo do servico, que um processo morto zera: servico morto antes do fim e
 * `INTERRUPTED`, e depois do fim (fora da folga) a sessao ficou sem gravar.
 */
fun focusStatus(session: FocusSession?, now: Instant, serviceAlive: Boolean): FocusStatus {
  if (session == null) return FocusStatus.IDLE
  if (now < session.endsAt) return if (serviceAlive) FocusStatus.RUNNING else FocusStatus.INTERRUPTED
  val inGrace = !now.isAfter(session.endsAt.plusSeconds(GRACE_SECONDS))
  return if (serviceAlive && inGrace) FocusStatus.RUNNING else FocusStatus.ENDED_UNRECORDED
}

data class FocusDaySummary(val sessions: Int, val minutes: Int)

/** Eventos `FOCUS` confirmados do dia. A tela Foco e o cartao da Hoje contam do mesmo jeito. */
fun focusDaySummary(day: List<Event>): FocusDaySummary {
  val focus = day.filter { it.type == EventType.FOCUS && it.status == EventStatus.CONFIRMED }
  return FocusDaySummary(sessions = focus.size, minutes = focus.sumOf { it.quantity?.toInt() ?: 0 })
}
