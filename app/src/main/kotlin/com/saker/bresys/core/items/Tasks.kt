package com.saker.bresys.core.items

import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.data.Item
import com.saker.bresys.core.data.ItemRepeat
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit

const val TASK_KIND = "task"

/** Chaves internas de `data`: o formulario nao as mostra e o `buildItem` as preserva. */
const val POSTPONED_KEY = "postponed"
const val ANCHOR_DAY_KEY = "anchor_day"
const val PRIORITY_KEY = "priority"

/** Adiamentos a partir dos quais a tarefa vira zumbi. */
const val ZOMBIE_AT = 3

/** Caixa de entrada: a tarefa que ainda nao tem data. */
fun isInbox(item: Item): Boolean = item.dueOn == null

fun postponedCount(item: Item): Int = item.data[POSTPONED_KEY]?.toIntOrNull()?.coerceAtLeast(0) ?: 0

fun isZombie(item: Item): Boolean = postponedCount(item) >= ZOMBIE_AT

/**
 * Regras que valem em toda gravacao de tarefa, venha do formulario ou do botao Adiar.
 * So data posterior a uma data anterior conta como adiamento. O dia ancora existe porque o
 * mensal que cai em fevereiro precisa lembrar que e dia 31.
 */
fun applyTaskRules(existing: Item?, built: Item): Item {
  val data = built.data.toMutableMap()
  val before = existing?.dueOn
  val after = built.dueOn
  if (existing != null && before != null && after != null && after.isAfter(before)) {
    data[POSTPONED_KEY] = (postponedCount(existing) + 1).toString()
  }
  if (built.repeat == ItemRepeat.MONTHLY && after != null) {
    if (existing == null || before != after || ANCHOR_DAY_KEY !in data) {
      data[ANCHOR_DAY_KEY] = after.dayOfMonth.toString()
    }
  } else {
    data.remove(ANCHOR_DAY_KEY)
  }
  return built.copy(data = data)
}

/** Adiar de uma tarefa vencida ou de hoje leva para amanha, e de uma futura soma um dia. */
fun postponedDue(due: LocalDate?, today: LocalDate): LocalDate =
  if (due == null || !due.isAfter(today)) today.plusDays(1) else due.plusDays(1)

/**
 * Primeira ocorrencia estritamente depois de hoje ou do vencimento, o que for maior. As
 * ocorrencias perdidas ficam para tras: atrasar nove dias nao gera nove conclusoes.
 */
fun nextRecurrence(item: Item, today: LocalDate): LocalDate? {
  val due = item.dueOn ?: return null
  val ref = if (due.isAfter(today)) due else today
  return when (item.repeat) {
    ItemRepeat.NONE,
    ItemRepeat.YEARLY -> null
    ItemRepeat.DAYS -> {
      val every = item.repeatEvery?.takeIf { it > 0 } ?: return null
      due.plusDays((ChronoUnit.DAYS.between(due, ref) / every + 1) * every)
    }
    ItemRepeat.MONTHLY -> nextMonthly(due, item.data[ANCHOR_DAY_KEY]?.toIntOrNull(), ref)
  }
}

private fun nextMonthly(due: LocalDate, anchor: Int?, ref: LocalDate): LocalDate {
  val day = anchor?.takeIf { it in 1..31 } ?: due.dayOfMonth
  val start = YearMonth.from(due)
  var months = maxOf(1L, ChronoUnit.MONTHS.between(start, YearMonth.from(ref)))
  while (true) {
    val month = start.plusMonths(months)
    val candidate = month.atDay(minOf(day, month.lengthOfMonth()))
    if (candidate.isAfter(ref)) return candidate
    months++
  }
}

/** `occurrence` e o vencimento que esta conclusao cumpre, nulo na tarefa sem data. */
data class TaskCompletion(val occurrence: LocalDate?, val next: Item?, val archive: Boolean)

fun completionOf(item: Item, today: LocalDate): TaskCompletion {
  val nextDue = nextRecurrence(item, today)
  return if (nextDue != null) {
    TaskCompletion(item.dueOn, item.copy(dueOn = nextDue, data = item.data - POSTPONED_KEY), archive = false)
  } else {
    TaskCompletion(item.dueOn, next = null, archive = true)
  }
}

fun taskDoneEvent(item: Item, occurrence: LocalDate?, now: Instant, id: String): Event =
  Event(
    id = id,
    occurredAt = now,
    type = EventType.TASK_DONE,
    source = EventSource.MANUAL,
    title = item.title,
    status = EventStatus.CONFIRMED,
    dedupeKey = "task_done:${item.id}:${occurrence ?: "once"}",
    metadata =
      buildMap {
        put("item_id", item.id)
        occurrence?.let { put("occurrence", it.toString()) }
        item.projectSlug?.let { put("project_slug", it) }
      },
  )

const val DUE_ON_KEY = "due_on"

/**
 * Prazo de uma tarefa falada. O evento novo guarda o dia em `due_on`. O antigo guardava o dia
 * falado em `occurredAt`, entao so vale como prazo quando e posterior ao registro.
 */
fun dueOnOf(event: Event): LocalDate? {
  val stored = event.metadata[DUE_ON_KEY]
  if (stored != null) return try { LocalDate.parse(stored) } catch (_: DateTimeParseException) { null }
  return if (event.occurredAt.isAfter(event.createdAt)) event.occurredAt.atZone(APP_ZONE).toLocalDate() else null
}

/** Zumbi aparece so em `zombies`, e as outras listas nunca o repetem. */
data class TaskBoard(
  val today: List<Item>,
  val overdue: List<Item>,
  val upcoming: List<Item>,
  val inbox: List<Item>,
  val zombies: List<Item>,
)

private fun priorityRank(item: Item): Int =
  when (item.data[PRIORITY_KEY]) {
    "high" -> 0
    "low" -> 2
    else -> 1
  }

private val byPriorityDateTitle =
  compareBy<Item> { priorityRank(it) }
    .thenBy { it.dueOn }
    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }

fun buildBoard(items: List<Item>, today: LocalDate): TaskBoard {
  val (zombies, live) = items.partition(::isZombie)
  val (dated, undated) = live.partition { it.dueOn != null }
  return TaskBoard(
    today = dated.filter { it.dueOn == today }.sortedWith(byPriorityDateTitle),
    overdue = dated.filter { it.dueOn!!.isBefore(today) }.sortedWith(byPriorityDateTitle),
    upcoming = dated.filter { it.dueOn!!.isAfter(today) }.sortedBy { it.dueOn },
    inbox =
      undated.sortedWith(
        compareBy<Item, Instant?>(nullsLast<Instant>(reverseOrder())) { it.createdAt }
          .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }
      ),
    zombies = zombies.sortedWith(compareByDescending<Item> { postponedCount(it) }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }),
  )
}
