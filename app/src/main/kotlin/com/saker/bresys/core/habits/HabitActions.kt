package com.saker.bresys.core.habits

import com.saker.bresys.core.data.EventRepository
import com.saker.bresys.core.data.Item
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.events.TimelineFilter
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

const val HABIT_KIND = "habit"
const val ROUTINE_KIND = "routine"

/** Chaves de `data` do formulario: passos da rotina, um por linha, e a meta semanal (1 a 7). */
const val STEPS_KEY = "steps"
const val PER_WEEK_KEY = "per_week"
const val MAX_STEPS = 20

/** Passos na ordem em que a rotina os guarda. O indice do passo e o que entra na `dedupe_key`. */
fun stepsOf(item: Item): List<String> = item.data[STEPS_KEY]?.takeIf { it.isNotBlank() }?.split("\n") ?: emptyList()

class HabitActions(
  private val events: EventRepository,
  private val clock: Clock,
  private val zone: ZoneId,
) {
  private val mutex = Mutex()

  private fun today(): LocalDate = clock.instant().atZone(zone).toLocalDate()

  /** Devolve se o dia ficou marcado. Dia posterior a hoje e ignorado e devolve falso. */
  suspend fun toggleDay(habit: Item, day: LocalDate): Boolean =
    toggle(day, "habit:${habit.id}:$day") { at ->
      checkEvent(habit, at, title = habit.title, extra = emptyMap())
    }

  /** Passo fora de `0 until steps.size` ou dia futuro e ignorado e devolve falso. */
  suspend fun toggleStep(routine: Item, day: LocalDate, index: Int): Boolean {
    val steps = stepsOf(routine)
    if (index !in steps.indices) return false
    return toggle(day, "routine:${routine.id}:$day:$index") { at ->
      checkEvent(
        routine,
        at,
        title = "${routine.title}: ${steps[index]}",
        extra = mapOf(STEP_KEY to index.toString(), STEPS_TOTAL_KEY to steps.size.toString()),
      )
    }
  }

  private fun checkEvent(item: Item, at: Instant, title: String, extra: Map<String, String>) =
    Event(
      id = UUID.randomUUID().toString(),
      occurredAt = at,
      type = EventType.HABIT_CHECK,
      source = EventSource.MANUAL,
      status = EventStatus.CONFIRMED,
      title = title,
      metadata = mapOf(ITEM_ID_KEY to item.id) + extra,
    )

  /**
   * Desmarcar vira `dismiss` e marcar de novo vira `confirm` do mesmo evento: apagar e regravar a chave
   * mandaria o INSERT novo antes do DELETE antigo no sink, e o indice unico do servidor recusaria.
   */
  private suspend fun toggle(day: LocalDate, key: String, build: (Instant) -> Event): Boolean {
    if (day.isAfter(today())) return false
    return mutex.withLock {
      val existing = checksOf(day).firstOrNull { it.dedupeKey == key }
      when (existing?.status) {
        EventStatus.CONFIRMED -> {
          events.dismiss(existing.id)
          false
        }
        EventStatus.DISMISSED,
        EventStatus.PENDING -> {
          events.confirm(existing.id)
          true
        }
        null -> {
          events.record(build(occurredAt(day)).copy(dedupeKey = key))
          true
        }
      }
    }
  }

  private suspend fun checksOf(day: LocalDate): List<Event> {
    val filter =
      TimelineFilter(
        types = setOf(EventType.HABIT_CHECK),
        statuses = EventStatus.entries.toSet(),
        from = day.atStartOfDay(zone).toInstant(),
        to = day.plusDays(1).atStartOfDay(zone).toInstant().minusMillis(1),
      )
    return events.observeTimeline(filter, limit = Int.MAX_VALUE).first()
  }

  private fun occurredAt(day: LocalDate): Instant =
    if (day == today()) clock.instant() else day.atTime(LocalTime.NOON).atZone(zone).toInstant()
}
