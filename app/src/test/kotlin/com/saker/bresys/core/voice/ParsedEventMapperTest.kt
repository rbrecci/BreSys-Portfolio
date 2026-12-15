package com.saker.bresys.core.voice

import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class ParsedEventMapperTest {

  private val ctx =
    ParseContext(now = Instant.parse("2026-10-08T18:30:00Z"), zone = ZoneId.of("America/Sao_Paulo"), cupMl = 500.0)

  private val expense =
    ParsedEvent(type = EventType.EXPENSE, confidence = 0.9, title = "mercado", amountCents = 3200)

  private val water =
    ParsedEvent(type = EventType.WATER, confidence = 0.8, quantity = 500.0, unit = "ml")

  @Test
  fun `gasto nasce pendente e agua nasce confirmada no mesmo mapeador`() {
    assertEquals(EventStatus.PENDING, expense.toEvent("Gastei 32 reais no mercado", ctx).status)
    assertEquals(EventStatus.CONFIRMED, water.toEvent("Bebi um copo", ctx).status)
  }

  @Test
  fun `todo evento de voz tem a origem voz`() {
    assertEquals(EventSource.VOICE, expense.toEvent("Gastei 32 no mercado", ctx).source)
  }

  @Test
  fun `o texto cru fica com acento e maiuscula, nunca normalizado`() {
    val raw = "Gastei trinta e dois reais no Mercado Público"

    assertEquals(raw, expense.toEvent(raw, ctx).rawText)
  }

  @Test
  fun `hora nula significa agora`() {
    assertEquals(ctx.now, expense.toEvent("Gastei 32", ctx).occurredAt)
  }

  @Test
  fun `hora reconhecida e preservada, e o registro nasce agora`() {
    val ontem = Instant.parse("2026-10-07T18:30:00Z")
    val event = expense.copy(occurredAt = ontem).toEvent("Gastei 32 ontem", ctx)

    assertEquals(ontem, event.occurredAt)
    assertEquals("o evento aconteceu ontem, mas o registro nasceu agora", ctx.now, event.createdAt)
  }

  @Test
  fun `confianca e campos extraidos atravessam sem mudanca`() {
    val event = expense.toEvent("Gastei 32 reais no mercado", ctx)

    assertEquals(0.9, event.confidence!!, 0.0001)
    assertEquals("mercado", event.title)
    assertEquals(3200L, event.amountCents)
    assertEquals(500.0, water.toEvent("Bebi um copo", ctx).quantity!!, 0.0001)
    assertEquals("ml", water.toEvent("Bebi um copo", ctx).unit)
  }

  @Test
  fun `fala repetida e registro repetido, entao nao existe chave de dedupe`() {
    assertNull(water.toEvent("Bebi um copo", ctx).dedupeKey)
  }

  @Test
  fun `cada fala vira um evento com id proprio`() {
    val primeiro = water.toEvent("Bebi um copo", ctx)
    val segundo = water.toEvent("Bebi um copo", ctx)

    assertNotEquals(primeiro.id, segundo.id)
  }

  @Test
  fun `tags atravessam para o evento`() {
    val nota = ParsedEvent(type = EventType.NOTE, confidence = 0.5, title = "avancei no canon", tags = listOf("canon"))

    assertEquals(listOf("canon"), nota.toEvent("Avancei no canon", ctx).tags)
  }
}
