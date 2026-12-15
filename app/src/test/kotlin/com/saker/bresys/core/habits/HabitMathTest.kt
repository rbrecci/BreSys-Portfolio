package com.saker.bresys.core.habits

import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HabitMathTest {
  private val zone = ZoneId.of("America/Sao_Paulo")
  private val base = LocalDate.of(2026, 9, 1)

  private fun day(n: Int): LocalDate = base.plusDays(n - 1L)

  private var seq = 0

  private fun check(
    at: Instant,
    itemId: String? = "h1",
    status: EventStatus = EventStatus.CONFIRMED,
    extra: Map<String, String> = emptyMap(),
    type: EventType = EventType.HABIT_CHECK,
  ): Event {
    val meta = buildMap {
      if (itemId != null) put("item_id", itemId)
      putAll(extra)
    }
    return Event(
      id = "e${seq++}",
      occurredAt = at,
      type = type,
      source = EventSource.MANUAL,
      status = status,
      metadata = meta,
    )
  }

  private fun noon(d: LocalDate): Instant = d.atTime(12, 0).atZone(zone).toInstant()

  private fun strength(perWeek: Int?, today: LocalDate, vararg days: LocalDate): HabitStrength? =
    habitStrength(days.toSet(), perWeek, today)

  private fun series(bits: String): Set<LocalDate> =
    bits.mapIndexedNotNull { i, c -> if (c == '1') day(i + 1) else null }.toSet()

  // doneDaysOf

  @Test
  fun `doneDaysOf conta so check confirmado do item`() {
    val events = listOf(
      check(noon(day(1))),
      check(noon(day(2)), status = EventStatus.PENDING),
      check(noon(day(3)), status = EventStatus.DISMISSED),
      check(noon(day(4)), itemId = "outro"),
      check(noon(day(5)), type = EventType.NOTE),
    )

    assertEquals(setOf(day(1)), doneDaysOf(events, "h1", zone))
  }

  @Test
  fun `check de lembrete sem item_id nao entra`() {
    val reminder = check(noon(day(1)), itemId = null, extra = mapOf("reminder_id" to "r1"))

    assertEquals(emptySet<LocalDate>(), doneDaysOf(listOf(reminder), "h1", zone))
  }

  @Test
  fun `dois checks no mesmo dia contam como um`() {
    val events = listOf(
      check(day(1).atTime(8, 0).atZone(zone).toInstant()),
      check(day(1).atTime(20, 0).atZone(zone).toInstant()),
    )

    assertEquals(setOf(day(1)), doneDaysOf(events, "h1", zone))
  }

  @Test
  fun `evento as 23h30 de Sao Paulo pertence ao dia local e nao ao dia UTC`() {
    val at = LocalDate.of(2026, 10, 19).atTime(23, 30).atZone(zone).toInstant()
    assertEquals(LocalDate.of(2026, 10, 20), at.atZone(ZoneOffset.UTC).toLocalDate())

    assertEquals(setOf(LocalDate.of(2026, 10, 19)), doneDaysOf(listOf(check(at)), "h1", zone))
  }

  // routineDoneDaysOf

  private fun step(d: LocalDate, step: String, total: Int) =
    check(noon(d), extra = mapOf("step" to step, "steps_total" to total.toString()))

  @Test
  fun `rotina completa quando todos os passos distintos foram feitos`() {
    val events = listOf(
      step(day(1), "a", 3), step(day(1), "b", 3), step(day(1), "c", 3),
      step(day(2), "a", 3), step(day(2), "b", 3),
    )

    assertEquals(setOf(day(1)), routineDoneDaysOf(events, "h1", zone))
  }

  @Test
  fun `passo repetido no mesmo dia conta uma vez so`() {
    val events = listOf(step(day(1), "a", 2), step(day(1), "a", 2))

    assertEquals(emptySet<LocalDate>(), routineDoneDaysOf(events, "h1", zone))
  }

  @Test
  fun `dia antigo completa pelo steps_total do evento e nao pela rotina de hoje`() {
    val events = listOf(step(day(1), "a", 3), step(day(1), "b", 3), step(day(1), "c", 3))

    assertEquals(setOf(day(1)), routineDoneDaysOf(events, "h1", zone))
  }

  @Test
  fun `rotina editada no meio do dia exige o maior total`() {
    val events = listOf(step(day(1), "a", 2), step(day(1), "b", 3))

    assertEquals(emptySet<LocalDate>(), routineDoneDaysOf(events, "h1", zone))
  }

  @Test
  fun `rotina ignora passo nao confirmado e de outro item`() {
    val events = listOf(
      step(day(1), "a", 2),
      check(noon(day(1)), status = EventStatus.PENDING, extra = mapOf("step" to "b", "steps_total" to "2")),
      check(noon(day(1)), itemId = "outro", extra = mapOf("step" to "b", "steps_total" to "2")),
    )

    assertEquals(emptySet<LocalDate>(), routineDoneDaysOf(events, "h1", zone))
  }

  // habitStrength

  @Test
  fun `todo dia com checks nos dias 1 2 3 e 5 chega a 37 por cento`() {
    val s = strength(7, day(5), day(1), day(2), day(3), day(5))!!

    assertEquals(0.36701, s.value, 1e-4)
    assertEquals(37, s.percent)
    assertTrue(s.doneToday)
    assertEquals(day(5), s.lastDone)
  }

  @Test
  fun `todo dia passo a passo bate com a serie do plano`() {
    assertEquals(0.1000, strength(7, day(1), day(1))!!.value, 1e-4)
    assertEquals(0.1900, strength(7, day(2), day(1), day(2))!!.value, 1e-4)
    assertEquals(0.2710, strength(7, day(3), day(1), day(2), day(3))!!.value, 1e-4)
    assertEquals(0.2710, strength(7, day(4), day(1), day(2), day(3))!!.value, 1e-4)
  }

  @Test
  fun `tres vezes por semana com checks nos dias 1 3 e 5 chega a 32 por cento`() {
    val s = strength(3, day(5), day(1), day(3), day(5))!!

    assertEquals(0.3161, s.value, 1e-4)
    assertEquals(32, s.percent)
  }

  @Test
  fun `tres vezes por semana passo a passo bate com a serie do plano`() {
    assertEquals(0.1927, strength(3, day(3), day(1), day(3))!!.value, 1e-4)
    assertEquals(0.1927, strength(3, day(4), day(1), day(3))!!.value, 1e-4)
  }

  @Test
  fun `sem nenhum check a forca e nula`() {
    assertNull(habitStrength(emptySet(), 7, day(5)))
  }

  @Test
  fun `so um check hoje da 10 por cento`() {
    val s = strength(7, day(1), day(1))!!

    assertEquals(10, s.percent)
    assertTrue(s.doneToday)
  }

  @Test
  fun `hoje sem check avalia ate ontem e o dia aberto nao derruba a forca`() {
    val withToday = strength(7, day(3), day(1), day(2), day(3))!!
    val openToday = strength(7, day(4), day(1), day(2), day(3))!!

    assertFalse(openToday.doneToday)
    assertEquals(day(3), openToday.lastDone)
    assertEquals(withToday.value, openToday.value, 1e-12)
  }

  @Test
  fun `habito retomado depois de 30 dias parado cai sem zerar e sobe de novo`() {
    val streak = (1..10).map { day(it) }.toSet()
    val atTen = habitStrength(streak, 7, day(10))!!.value
    val stillStopped = habitStrength(streak, 7, day(41))!!.value
    val resumed = habitStrength(streak + (41..47).map { day(it) }, 7, day(47))!!.value

    assertTrue(stillStopped < atTen)
    assertTrue(stillStopped > 0.0)
    assertTrue(resumed > stillStopped)
  }

  @Test
  fun `perWeek nulo 0 e 9 viram 7 1 e 7`() {
    val days = arrayOf(day(1), day(3), day(5))
    val seven = strength(7, day(5), *days)!!.value

    assertEquals(seven, strength(null, day(5), *days)!!.value, 1e-12)
    assertEquals(seven, strength(9, day(5), *days)!!.value, 1e-12)
    assertEquals(strength(1, day(5), *days)!!.value, strength(0, day(5), *days)!!.value, 1e-12)
    assertTrue(strength(1, day(5), *days)!!.value > seven)
  }

  @Test
  fun `dia futuro e ignorado`() {
    val withFuture = strength(7, day(5), day(1), day(2), day(3), day(5), day(9))!!

    assertEquals(0.36701, withFuture.value, 1e-4)
    assertEquals(day(5), withFuture.lastDone)
  }

  @Test
  fun `so dia futuro conta como sem registro`() {
    assertNull(strength(7, day(5), day(9)))
  }

  @Test
  fun `a avaliacao comeca 89 dias antes de hoje e check antigo so entra na taxa`() {
    val old = (1..30).map { day(it) }.toSet()
    val today = day(200)

    val s = habitStrength(old + today, 7, today)!!

    // x(hoje) = 1 / min(7, janela) = 1/7 e s parte de 0 no dia 111
    assertEquals(0.1 / 7.0, s.value, 1e-9)
  }

  // weeklyConsistency

  @Test
  fun `consistencia por semana marca contagem completude e meta`() {
    val today = LocalDate.of(2026, 10, 21)
    val done = setOf(
      LocalDate.of(2026, 10, 13), LocalDate.of(2026, 10, 14),
      LocalDate.of(2026, 10, 19), LocalDate.of(2026, 10, 21),
    )

    val two = weeklyConsistency(done, today, weeks = 2, perWeek = 2)
    assertEquals(2, two.size)
    assertEquals(LocalDate.of(2026, 10, 12), two[0].weekStart)
    assertEquals(DayOfWeek.MONDAY, two[0].weekStart.dayOfWeek)
    assertEquals(2, two[0].count)
    assertTrue(two[0].complete)
    assertEquals(LocalDate.of(2026, 10, 19), two[1].weekStart)
    assertEquals(2, two[1].count)
    assertFalse(two[1].complete)
    assertTrue(two.all { it.hit })

    val three = weeklyConsistency(done, today, weeks = 2, perWeek = 3)
    assertTrue(three.none { it.hit })
  }

  @Test
  fun `consistencia padrao devolve 12 semanas da mais antiga para a atual`() {
    val today = LocalDate.of(2026, 10, 21)
    val result = weeklyConsistency(emptySet(), today, perWeek = 7)

    assertEquals(12, result.size)
    assertEquals(LocalDate.of(2026, 8, 3), result.first().weekStart)
    assertEquals(LocalDate.of(2026, 10, 19), result.last().weekStart)
    assertTrue(result.dropLast(1).all { it.complete })
    assertFalse(result.last().complete)
  }

  @Test
  fun `consistencia ignora dia futuro e normaliza perWeek`() {
    val today = LocalDate.of(2026, 10, 21)
    val done = setOf(LocalDate.of(2026, 10, 21), LocalDate.of(2026, 10, 23))

    val current = weeklyConsistency(done, today, weeks = 1, perWeek = 0).single()
    assertEquals(1, current.count)
    assertTrue(current.hit)
  }

  @Test
  fun `domingo ainda e a semana atual e segunda abre outra`() {
    val sunday = LocalDate.of(2026, 10, 18)
    val monday = LocalDate.of(2026, 10, 19)

    val onSunday = weeklyConsistency(setOf(sunday), sunday, weeks = 1, perWeek = 1).single()
    assertEquals(LocalDate.of(2026, 10, 12), onSunday.weekStart)
    assertFalse(onSunday.complete)

    val onMonday = weeklyConsistency(setOf(sunday), monday, weeks = 2, perWeek = 1)
    assertTrue(onMonday[0].complete)
    assertEquals(1, onMonday[0].count)
    assertEquals(0, onMonday[1].count)
  }

  // phi

  @Test
  fun `phi de cinco dias vale um sexto`() {
    val value = phi(series("11001"), series("11010"), from = day(1), to = day(5), minDays = 5, minEach = 2)

    assertEquals(1.0 / 6.0, value!!, 1e-4)
  }

  @Test
  fun `com os padroes de 14 dias e 3 feitos a mesma serie devolve nulo`() {
    assertNull(phi(series("11001"), series("11010"), from = day(1), to = day(5)))
  }

  @Test
  fun `phi vale um para series identicas e menos um para opostas`() {
    val a = series("1100110011001100")
    val same = phi(a, a, from = day(1), to = day(16))
    val opposite = phi(a, series("0011001100110011"), from = day(1), to = day(16))

    assertEquals(1.0, same!!, 1e-9)
    assertEquals(-1.0, opposite!!, 1e-9)
  }

  @Test
  fun `serie sempre feita nao tem variacao e devolve nulo`() {
    val always = series("1".repeat(20))
    val other = series("10101010101010101010")

    assertNull(phi(always, other, from = day(1), to = day(20)))
  }

  @Test
  fun `menos de minDays em comum devolve nulo`() {
    val a = series("1010101010101")
    val b = series("1100110011001")

    assertNull(phi(a, b, from = day(1), to = day(13)))
    assertNotNull(phi(a, b, from = day(1), to = day(13), minDays = 13))
  }

  @Test
  fun `faixa invertida devolve nulo`() {
    assertNull(phi(series("1010"), series("1100"), from = day(5), to = day(1), minDays = 1, minEach = 1))
  }

  // habitPairs

  @Test
  fun `pares mantem so phi forte e ordenam por modulo com desempate por id`() {
    val today = day(31)
    val a = series("101010101010101010101010101010")
    val b = series("101010101010101010101010101010")
    val c = series("010101010101010101010101010101")
    val d = series("110011001100110011001100110011")

    val pairs = habitPairs(mapOf("d" to d, "c" to c, "b" to b, "a" to a), today)

    assertEquals(listOf("a" to "b", "a" to "c", "b" to "c"), pairs.map { it.firstId to it.secondId })
    assertEquals(1.0, pairs[0].phi, 1e-9)
    assertEquals(-1.0, pairs[1].phi, 1e-9)
    assertEquals(-1.0, pairs[2].phi, 1e-9)
  }

  @Test
  fun `pares ficam em ordem decrescente de modulo`() {
    val today = day(31)
    val a = series("110011001100110011001100110011")
    val perfect = series("110011001100110011001100110011")
    val strong = series("110011001100110011001100110010")

    val pairs = habitPairs(mapOf("a" to a, "perfect" to perfect, "strong" to strong), today)

    assertEquals(3, pairs.size)
    assertTrue(pairs.zipWithNext().all { (x, y) -> abs(x.phi) >= abs(y.phi) })
    assertTrue(pairs.all { abs(it.phi) >= 0.3 })
    assertEquals(1.0, abs(pairs.first().phi), 1e-9)
    assertTrue(abs(pairs.last().phi) < 1.0)
  }

  @Test
  fun `par sem dias suficientes em comum fica de fora`() {
    val today = day(31)
    val a = series("101010101010101010101010101010")
    val late = setOf(day(25), day(27), day(29))

    assertTrue(habitPairs(mapOf("a" to a, "late" to late), today).isEmpty())
  }

  @Test
  fun `habito sem nenhum dia feito fica de fora dos pares`() {
    val today = day(31)
    val a = series("101010101010101010101010101010")

    assertTrue(habitPairs(mapOf("a" to a, "vazio" to emptySet()), today).isEmpty())
  }

  @Test
  fun `par comeca no primeiro dia do mais novo e termina ontem`() {
    val today = day(31)
    // b nasce no dia 11, a janela comum e 11..30: so o dia 11 difere, n11 10, n00 9, n01 1
    val a = series("111111111100110011001100110011")
    val b = series("000000000010110011001100110011")

    val pairs = habitPairs(mapOf("a" to a, "b" to b), today)

    assertEquals(1, pairs.size)
    assertEquals(90.0 / Math.sqrt(9900.0), pairs[0].phi, 1e-9)
  }

  @Test
  fun `hoje nao entra na correlacao`() {
    val today = day(31)
    val a = series("1010101010101010101010101010101")
    val b = series("1010101010101010101010101010100")

    val pairs = habitPairs(mapOf("a" to a, "b" to b), today)

    assertEquals(1.0, pairs.single().phi, 1e-9)
  }
}
