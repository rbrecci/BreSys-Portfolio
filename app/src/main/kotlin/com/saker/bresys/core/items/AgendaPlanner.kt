package com.saker.bresys.core.items

import com.saker.bresys.core.data.Item
import com.saker.bresys.core.data.ItemRepeat
import com.saker.bresys.core.finance.goalProgress
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit

/**
 * Um aviso da agenda. `daysUntil` negativo e item vencido, e so existe para `repeat` none:
 * os que repetem sempre tem uma proxima ocorrencia a partir de hoje.
 */
data class AgendaNotice(val item: Item, val occurrence: LocalDate, val daysUntil: Int) {
  /**
   * Vencido usa um marcador fixo em vez do numero de dias: com o numero, a chave mudaria a
   * cada dia e o aviso de "venceu ha N dias" se repetiria em toda varredura.
   */
  val key: String
    get() = stageKey(item.id, occurrence, if (daysUntil < 0) LATE_STAGE else daysUntil.toString())
}

/** `fresh` sao os avisos ainda nao dados e `kept` e o conjunto ja avisado, sem as chaves velhas. */
data class AgendaSelection(val fresh: List<AgendaNotice>, val kept: Set<String>)

private const val LATE_STAGE = "late"

private fun stageKey(itemId: String, occurrence: LocalDate, stage: String) = "$itemId:$occurrence:$stage"

// Unica excecao por tipo no planejador: so a meta sabe quando esta cumprida, e meta alcancada nao avisa prazo.
private fun isSettled(item: Item, today: LocalDate): Boolean = goalProgress(item, today)?.reached == true

object AgendaPlanner {
  /** Quanto tempo a chave de um aviso fica guardada, contado a partir da ocorrencia. */
  const val RETENTION_DAYS = 60L

  const val UPCOMING_DAYS = 7L

  const val STALE_AFTER_HOURS = 26L

  /** Primeira ocorrencia de hoje em diante, ou o vencimento quando ele ja passou e nao repete. */
  fun nextOccurrence(item: Item, today: LocalDate): LocalDate? {
    val due = item.dueOn ?: return null
    return when (item.repeat) {
      ItemRepeat.NONE -> due
      ItemRepeat.YEARLY -> nextYearlyOccurrence(due, today)
      ItemRepeat.MONTHLY -> nextMonthlyOccurrence(due, today)
      ItemRepeat.DAYS -> nextEveryDaysOccurrence(due, item.repeatEvery, today)
    }
  }

  /**
   * Cai em `daysUntil == notifyDaysBefore` ou no proprio dia, e tambem no vencido que nao
   * repete e esta dentro da janela de retencao: alem dela a chave seria podada na hora e o
   * aviso voltaria em toda varredura.
   */
  fun notices(items: List<Item>, today: LocalDate): List<AgendaNotice> =
    items.mapNotNull { item ->
      if (item.archivedAt != null || isSettled(item, today)) return@mapNotNull null
      val occurrence = nextOccurrence(item, today) ?: return@mapNotNull null
      val daysUntil = ChronoUnit.DAYS.between(today, occurrence).toInt()
      val due = daysUntil == 0 || daysUntil == item.notifyDaysBefore || daysUntil in -RETENTION_DAYS..-1
      if (due) AgendaNotice(item, occurrence, daysUntil) else null
    }

  /**
   * Separa o que ainda nao foi avisado e poda do conjunto as chaves de ocorrencia mais velha
   * que a retencao. Quem chama soma as chaves dos avisos que realmente sairam.
   *
   * Vencido so e coberto por aviso do proprio dia ou por outro vencido: um aviso de "faltam 7
   * dias" nao impede o "venceu" quando a varredura do dia exato nao rodou.
   */
  fun dedupe(candidates: List<AgendaNotice>, notified: Set<String>, today: LocalDate): AgendaSelection {
    val kept = retainedKeys(notified, today)
    val fresh = candidates.filter { notice ->
      notice.key !in kept &&
        !(notice.daysUntil < 0 && stageKey(notice.item.id, notice.occurrence, "0") in kept)
    }
    return AgendaSelection(fresh, kept)
  }

  /** Chaves cuja ocorrencia (penultimo trecho, uma data) ainda esta dentro da retencao. */
  fun retainedKeys(notified: Set<String>, today: LocalDate): Set<String> {
    val oldest = today.minusDays(RETENTION_DAYS)
    return notified.filterTo(HashSet()) { key -> occurrenceOf(key)?.let { !it.isBefore(oldest) } == true }
  }

  /** Itens que acontecem de hoje a `UPCOMING_DAYS` dias, na ordem da data. */
  fun upcoming(items: List<Item>, today: LocalDate): List<AgendaNotice> =
    items.mapNotNull { item ->
      if (item.archivedAt != null || isSettled(item, today)) return@mapNotNull null
      val occurrence = nextOccurrence(item, today) ?: return@mapNotNull null
      val daysUntil = ChronoUnit.DAYS.between(today, occurrence).toInt()
      if (daysUntil in 0..UPCOMING_DAYS) AgendaNotice(item, occurrence, daysUntil) else null
    }.sortedWith(compareBy<AgendaNotice> { it.occurrence }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.item.title })

  /** Sem varredura registrada tambem conta: ou nunca rodou, ou a MIUI matou antes de gravar. */
  fun sweepIsStale(last: Instant?, now: Instant): Boolean =
    last == null || Duration.between(last, now) > Duration.ofHours(STALE_AFTER_HOURS)

  /** `plusMonths` parte sempre do vencimento original, e por isso o dia 31 volta ao 31 depois de fevereiro. */
  private fun nextMonthlyOccurrence(due: LocalDate, today: LocalDate): LocalDate {
    if (!due.isBefore(today)) return due
    val months = ChronoUnit.MONTHS.between(due, today)
    val candidate = due.plusMonths(months)
    return if (candidate.isBefore(today)) due.plusMonths(months + 1) else candidate
  }

  private fun nextEveryDaysOccurrence(due: LocalDate, every: Int?, today: LocalDate): LocalDate {
    if (!due.isBefore(today) || every == null || every <= 0) return due
    val elapsed = ChronoUnit.DAYS.between(due, today)
    val steps = (elapsed + every - 1) / every
    return due.plusDays(steps * every)
  }

  private fun occurrenceOf(key: String): LocalDate? =
    try {
      LocalDate.parse(key.substringBeforeLast(':').substringAfterLast(':'))
    } catch (_: DateTimeParseException) {
      null
    }
}
