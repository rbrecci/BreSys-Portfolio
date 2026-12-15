package com.saker.bresys.core.finance

import com.saker.bresys.core.data.Item
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit

const val SAVINGS_GOAL_KIND = "savings_goal"

enum class GoalState { IN_PROGRESS, REACHED, OVERDUE }

data class GoalProgress(
  val item: Item,
  val targetCents: Long,
  val savedCents: Long,
  /** Limitado a 100 para a barra: guardar alem do alvo nao passa disso. */
  val percent: Int,
  val remainingCents: Long,
  val reached: Boolean,
  /** So com prazo e meta ainda aberta e dentro do prazo. */
  val monthlyNeededCents: Long?,
  val state: GoalState,
)

// `saved` ausente ou ilegivel vale zero; sem `target` positivo nao ha o que medir.
fun goalProgress(item: Item, today: LocalDate): GoalProgress? {
  if (item.kind != SAVINGS_GOAL_KIND) return null
  val target = item.data["target"]?.toLongOrNull()?.takeIf { it > 0 } ?: return null
  val saved = item.data["saved"]?.toLongOrNull()?.coerceAtLeast(0) ?: 0L
  val reached = saved >= target
  val due = item.dueOn
  val overdue = !reached && due != null && due.isBefore(today)
  val remaining = (target - saved).coerceAtLeast(0)
  // Conta o mes corrente e nunca menos de um: prazo no ultimo dia do mes ainda e uma parcela.
  val monthly = if (reached || overdue || due == null) null else {
    val months = maxOf(1L, ChronoUnit.MONTHS.between(YearMonth.from(today), YearMonth.from(due)) + 1)
    (remaining + months - 1) / months
  }
  return GoalProgress(
    item = item,
    targetCents = target,
    savedCents = saved,
    percent = minOf(100L, saved * 100 / target).toInt(),
    remainingCents = remaining,
    reached = reached,
    monthlyNeededCents = monthly,
    state = when {
      reached -> GoalState.REACHED
      overdue -> GoalState.OVERDUE
      else -> GoalState.IN_PROGRESS
    },
  )
}
