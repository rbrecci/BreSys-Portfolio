package com.saker.bresys.core.focus

import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class FocusSessionTest {
  // 10:00:00 em Sao Paulo, quarta 2026-10-21.
  private val start = Instant.parse("2026-10-21T13:00:00Z")
  private val session = FocusSession(startedAt = start, plannedMinutes = 25)

  private fun saoPaulo(hms: String): Instant {
    val (h, m, s) = hms.split(":").map { it.toInt() }
    return Instant.parse("2026-10-21T00:00:00Z").plusSeconds(((h + 3) * 3600 + m * 60 + s).toLong())
  }

  @Test
  fun `endsAt soma os minutos planejados`() {
    assertEquals(saoPaulo("10:25:00"), session.endsAt)
  }

  @Test
  fun `os presets sao 15, 25 e 50 e o padrao e 25`() {
    assertEquals(listOf(15, 25, 50), FOCUS_PRESETS)
    assertEquals(25, FOCUS_DEFAULT_MINUTES)
  }

  @Test
  fun `minutos decorridos sao inteiros`() {
    assertEquals(12, elapsedMinutes(session, saoPaulo("10:12:40")))
    assertEquals(0, elapsedMinutes(session, saoPaulo("10:00:59")))
    assertEquals(1, elapsedMinutes(session, saoPaulo("10:01:00")))
  }

  @Test
  fun `minutos decorridos param no fim planejado`() {
    assertEquals(25, elapsedMinutes(session, saoPaulo("10:40:00")))
  }

  @Test
  fun `relogio que andou para tras da zero`() {
    assertEquals(0, elapsedMinutes(session, saoPaulo("09:30:00")))
  }

  @Test
  fun `parar com 12 minutos e 40 segundos grava 12`() {
    val event = focusEvent(session, saoPaulo("10:12:40"), FocusOutcome.STOPPED, "e1")
    assertNotNull(event)
    assertEquals(12.0, event!!.quantity!!, 0.0)
  }

  @Test
  fun `parar com 59 segundos nao grava evento`() {
    assertNull(focusEvent(session, saoPaulo("10:00:59"), FocusOutcome.STOPPED, "e1"))
  }

  @Test
  fun `parar com o relogio no passado nao grava evento`() {
    assertNull(focusEvent(session, saoPaulo("09:30:00"), FocusOutcome.STOPPED, "e1"))
  }

  @Test
  fun `terminar grava o planejado e nao o decorrido`() {
    val event = focusEvent(session, saoPaulo("10:25:20"), FocusOutcome.COMPLETED, "e1")
    assertEquals(25.0, event!!.quantity!!, 0.0)
  }

  @Test
  fun `terminar com o relogio no passado ainda grava o planejado`() {
    val event = focusEvent(session, saoPaulo("09:30:00"), FocusOutcome.COMPLETED, "e1")
    assertEquals(25.0, event!!.quantity!!, 0.0)
  }

  @Test
  fun `o evento de foco tem os campos do plano`() {
    val withItem = session.copy(itemId = "t1", title = "Escrever relatorio")
    val event = focusEvent(withItem, saoPaulo("10:25:00"), FocusOutcome.COMPLETED, "e1")!!

    assertEquals("e1", event.id)
    assertEquals(EventType.FOCUS, event.type)
    assertEquals(EventSource.MANUAL, event.source)
    assertEquals(EventStatus.CONFIRMED, event.status)
    assertEquals(start, event.occurredAt)
    assertEquals("min", event.unit)
    assertEquals("Escrever relatorio", event.title)
    assertEquals("focus:${start.toEpochMilli()}", event.dedupeKey)
    assertEquals(mapOf("planned_min" to "25", "outcome" to "completed", "item_id" to "t1"), event.metadata)
  }

  @Test
  fun `sem titulo o evento se chama Foco e sem item nao leva item_id`() {
    val event = focusEvent(session, saoPaulo("10:20:00"), FocusOutcome.STOPPED, "e1")!!

    assertEquals("Foco", event.title)
    assertEquals(mapOf("planned_min" to "25", "outcome" to "stopped"), event.metadata)
  }

  @Test
  fun `sem sessao o estado e IDLE`() {
    assertEquals(FocusStatus.IDLE, focusStatus(null, saoPaulo("10:10:00"), serviceAlive = true))
  }

  @Test
  fun `antes do fim o estado depende do servico`() {
    assertEquals(FocusStatus.RUNNING, focusStatus(session, saoPaulo("10:10:00"), serviceAlive = true))
    assertEquals(FocusStatus.INTERRUPTED, focusStatus(session, saoPaulo("10:10:00"), serviceAlive = false))
  }

  @Test
  fun `ate 30 segundos depois do fim com servico vivo ainda corre`() {
    assertEquals(FocusStatus.RUNNING, focusStatus(session, saoPaulo("10:25:20"), serviceAlive = true))
    assertEquals(FocusStatus.RUNNING, focusStatus(session, saoPaulo("10:25:30"), serviceAlive = true))
  }

  @Test
  fun `passada a folga o estado e ENDED_UNRECORDED`() {
    assertEquals(FocusStatus.ENDED_UNRECORDED, focusStatus(session, saoPaulo("10:25:31"), serviceAlive = true))
    assertEquals(FocusStatus.ENDED_UNRECORDED, focusStatus(session, saoPaulo("10:40:00"), serviceAlive = false))
  }

  @Test
  fun `no instante do fim com servico morto ja e ENDED_UNRECORDED`() {
    assertEquals(FocusStatus.ENDED_UNRECORDED, focusStatus(session, saoPaulo("10:25:00"), serviceAlive = false))
  }

  @Test
  fun `o resumo do dia soma so foco confirmado`() {
    val done = focusEvent(session, saoPaulo("10:25:00"), FocusOutcome.COMPLETED, "a")!!
    val stopped = focusEvent(FocusSession(saoPaulo("11:00:00"), 25), saoPaulo("11:12:40"), FocusOutcome.STOPPED, "b")!!
    val pending = done.copy(id = "c", status = EventStatus.PENDING)
    val water = done.copy(id = "d", type = EventType.WATER)

    assertEquals(FocusDaySummary(sessions = 2, minutes = 37), focusDaySummary(listOf(done, stopped, pending, water)))
  }

  @Test
  fun `o resumo do dia sem foco e zero`() {
    assertEquals(FocusDaySummary(sessions = 0, minutes = 0), focusDaySummary(emptyList()))
  }
}
