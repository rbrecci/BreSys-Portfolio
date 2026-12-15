package com.saker.bresys.core.finance

import com.saker.bresys.core.data.Item
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SavingsGoalTest {
  private val today = LocalDate.of(2026, 10, 19)

  @Test
  fun `progresso parcial mostra percentual inteiro e restante`() {
    val progress = goalProgress(goal(target = "100000", saved = "25000"), today)!!

    assertEquals(25_000L, progress.savedCents)
    assertEquals(100_000L, progress.targetCents)
    assertEquals(25, progress.percent)
    assertEquals(75_000L, progress.remainingCents)
    assertFalse(progress.reached)
    assertEquals(GoalState.IN_PROGRESS, progress.state)
  }

  @Test
  fun `percentual usa divisao inteira`() {
    assertEquals(33, goalProgress(goal(target = "30000", saved = "10000"), today)!!.percent)
    assertEquals(99, goalProgress(goal(target = "10000", saved = "9999"), today)!!.percent)
  }

  @Test
  fun `saved ausente ou ilegivel vale zero`() {
    assertEquals(0L, goalProgress(goal(target = "50000"), today)!!.savedCents)
    assertEquals(0L, goalProgress(goal(target = "50000", saved = ""), today)!!.savedCents)
    assertEquals(0L, goalProgress(goal(target = "50000", saved = "abc"), today)!!.savedCents)
    assertEquals(0, goalProgress(goal(target = "50000"), today)!!.percent)
  }

  @Test
  fun `target ausente nao numerico zero ou negativo nao tem progresso`() {
    assertNull(goalProgress(goal(target = null), today))
    assertNull(goalProgress(goal(target = "abc"), today))
    assertNull(goalProgress(goal(target = "0"), today))
    assertNull(goalProgress(goal(target = "-100"), today))
  }

  @Test
  fun `item de outro tipo nao tem progresso`() {
    assertNull(goalProgress(Item("x", "budget", "Orcamento", mapOf("target" to "1000")), today))
  }

  @Test
  fun `saved igual ao alvo esta alcancada`() {
    val progress = goalProgress(goal(target = "50000", saved = "50000", due = "2026-12-01"), today)!!

    assertTrue(progress.reached)
    assertEquals(100, progress.percent)
    assertEquals(0L, progress.remainingCents)
    assertNull(progress.monthlyNeededCents)
    assertEquals(GoalState.REACHED, progress.state)
  }

  @Test
  fun `saved maior que o alvo limita em 100 sem restante`() {
    val progress = goalProgress(goal(target = "50000", saved = "80000"), today)!!

    assertTrue(progress.reached)
    assertEquals(100, progress.percent)
    assertEquals(0L, progress.remainingCents)
    assertEquals(GoalState.REACHED, progress.state)
  }

  @Test
  fun `valor mensal arredonda para cima e conta o mes corrente`() {
    val progress = goalProgress(goal(target = "100000", saved = "0", due = "2026-12-15"), today)!!

    // outubro, novembro e dezembro: tres parcelas
    assertEquals(33_334L, progress.monthlyNeededCents)
    assertEquals(GoalState.IN_PROGRESS, progress.state)
  }

  @Test
  fun `prazo hoje conta um mes`() {
    val progress = goalProgress(goal(target = "90000", saved = "30000", due = "2026-10-19"), today)!!

    assertEquals(60_000L, progress.monthlyNeededCents)
    assertEquals(GoalState.IN_PROGRESS, progress.state)
  }

  @Test
  fun `prazo no ultimo dia do mes corrente conta um mes e nao zero`() {
    val progress = goalProgress(goal(target = "90000", saved = "0", due = "2026-10-31"), today)!!

    assertEquals(90_000L, progress.monthlyNeededCents)
  }

  @Test
  fun `prazo no primeiro dia do mes seguinte conta dois meses`() {
    val progress = goalProgress(goal(target = "90000", saved = "0", due = "2026-11-01"), today)!!

    assertEquals(45_000L, progress.monthlyNeededCents)
  }

  @Test
  fun `prazo no ano seguinte conta os meses corridos`() {
    val progress = goalProgress(goal(target = "120000", saved = "0", due = "2027-09-30"), today)!!

    // outubro de 2026 a setembro de 2027: doze parcelas
    assertEquals(10_000L, progress.monthlyNeededCents)
  }

  @Test
  fun `meta sem prazo nao tem valor mensal`() {
    val progress = goalProgress(goal(target = "100000", saved = "10000"), today)!!

    assertNull(progress.monthlyNeededCents)
    assertEquals(GoalState.IN_PROGRESS, progress.state)
  }

  @Test
  fun `prazo vencido sem alcancar vira atrasada sem valor mensal`() {
    val progress = goalProgress(goal(target = "100000", saved = "10000", due = "2026-10-18"), today)!!

    assertEquals(GoalState.OVERDUE, progress.state)
    assertNull(progress.monthlyNeededCents)
    assertEquals(90_000L, progress.remainingCents)
  }

  @Test
  fun `prazo vencido de meta alcancada continua alcancada`() {
    val progress = goalProgress(goal(target = "100000", saved = "100000", due = "2026-01-01"), today)!!

    assertEquals(GoalState.REACHED, progress.state)
  }

  private fun goal(target: String?, saved: String? = null, due: String? = null) =
    Item(
      id = "g",
      kind = "savings_goal",
      title = "Meta",
      data = buildMap {
        target?.let { put("target", it) }
        saved?.let { put("saved", it) }
      },
      dueOn = due?.let(LocalDate::parse),
      notifyDaysBefore = 7,
    )
}
