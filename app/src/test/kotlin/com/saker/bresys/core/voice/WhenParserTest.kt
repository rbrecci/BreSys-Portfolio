package com.saker.bresys.core.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Relogio fixo em dois dias diferentes de proposito: a regra de "sexta passada" so
 * se prova quando hoje tambem e sexta, e nenhum teste aqui pode chamar
 * `Instant.now()`, senao a suite passa hoje e falha na semana que vem.
 */
class WhenParserTest {

  private val zone = ZoneId.of("America/Sao_Paulo")

  /** Quinta, 8 de outubro de 2026, 15h30 em Sao Paulo. */
  private val quinta = at(2026, 10, 8, 15, 30)

  /** Sexta, 9 de outubro de 2026, 15h30. */
  private val sexta = at(2026, 10, 9, 15, 30)

  private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int): Instant =
    LocalDateTime.of(year, month, day, hour, minute).atZone(zone).toInstant()

  private fun ctx(now: Instant) = ParseContext(now = now, zone = zone)

  private fun parse(phrase: String, now: Instant = quinta) = WhenParser.parse(NormalizedText.of(phrase), ctx(now))

  private fun assertResolvesTo(expected: Instant, phrase: String, now: Instant = quinta) {
    val match = parse(phrase, now)
    assertTrue("nada reconhecido em '$phrase'", match != null)
    assertEquals("instante errado em '$phrase'", expected, match!!.instant)
  }

  @Test
  fun `ontem e anteontem mantem a hora atual no dia anterior`() {
    assertResolvesTo(at(2026, 10, 7, 15, 30), "gastei 20 reais ontem")
    assertResolvesTo(at(2026, 10, 6, 15, 30), "gastei 20 reais anteontem")
  }

  @Test
  fun `periodo do dia vira hora fixa`() {
    assertResolvesTo(at(2026, 10, 8, 8, 0), "hoje de manha")
    assertResolvesTo(at(2026, 10, 8, 14, 0), "hoje a tarde")
    assertResolvesTo(at(2026, 10, 8, 20, 0), "hoje a noite")
  }

  @Test
  fun `periodo do dia combina com dia anterior`() {
    assertResolvesTo(at(2026, 10, 7, 8, 0), "ontem de manha")
  }

  @Test
  fun `sexta passada e a sexta anterior a hoje`() {
    assertResolvesTo(at(2026, 10, 2, 15, 30), "paguei o aluguel sexta passada", now = quinta)
  }

  @Test
  fun `sexta passada em uma sexta recua sete dias, nunca e hoje`() {
    assertResolvesTo(at(2026, 10, 2, 15, 30), "paguei o aluguel sexta passada", now = sexta)
  }

  @Test
  fun `dia da semana sem passada e a ocorrencia mais recente, inclusive hoje`() {
    assertResolvesTo(at(2026, 10, 9, 15, 30), "paguei na sexta", now = sexta)
    assertResolvesTo(at(2026, 10, 2, 15, 30), "paguei na sexta", now = quinta)
  }

  @Test
  fun `semana passada cai na segunda daquela semana`() {
    assertResolvesTo(at(2026, 9, 28, 15, 30), "gastei muito semana passada")
  }

  @Test
  fun `hora sem periodo assume a tarde e marca o campo como fraco`() {
    val match = parse("comprei as duas")

    assertEquals(at(2026, 10, 8, 14, 0), match!!.instant)
    assertTrue("hora sem periodo precisa abrir o card em foco", match.weak)
  }

  @Test
  fun `hora com periodo declarado nao e fraca`() {
    val match = parse("comprei as duas da manha")

    assertEquals(at(2026, 10, 8, 2, 0), match!!.instant)
    assertFalse(match.weak)
  }

  @Test
  fun `hora da manha fica na manha mesmo sem periodo`() {
    assertResolvesTo(at(2026, 10, 8, 9, 0), "acordei as nove")
  }

  @Test
  fun `sem expressao de tempo devolve nulo`() {
    assertNull(parse("gastei trinta e dois reais no mercado"))
    assertNull(parse(""))
  }

  @Test
  fun `data futura e reconhecida e marcada como futura`() {
    val match = parse("lembrar de pagar amanha")

    assertEquals(at(2026, 10, 9, 15, 30), match!!.instant)
    assertTrue("quem aceita futuro e a intencao, e ela precisa do sinal", match.isFuture)
  }

  @Test
  fun `data no passado nao e marcada como futura`() {
    assertFalse(parse("gastei ontem")!!.isFuture)
  }

  @Test
  fun `o trecho consumido cobre a expressao inteira`() {
    val text = NormalizedText.of("gastei 20 reais ontem de manha")
    val match = WhenParser.parse(text, ctx(quinta))!!

    assertEquals("ontem de manha", text.value.substring(match.start, match.end))
  }

  @Test
  fun `dia da semana com que vem ou proxima e a proxima ocorrencia, nunca hoje`() {
    assertResolvesTo(at(2026, 10, 12, 15, 30), "preciso pagar segunda que vem")
    assertResolvesTo(at(2026, 10, 12, 15, 30), "preciso pagar na proxima segunda")
    assertResolvesTo(at(2026, 10, 16, 15, 30), "entregar sexta que vem", now = sexta)
  }

  @Test
  fun `meio dia e meia noite sao horas exatas e nao fracas`() {
    assertResolvesTo(at(2026, 10, 8, 12, 0), "almocei ao meio dia")
    assertResolvesTo(at(2026, 10, 8, 12, 0), "almocei ao meio-dia")
    // Meia noite e a que abre o dia citado: para prazo, avisar antes e o erro barato.
    assertResolvesTo(at(2026, 10, 9, 0, 0), "pagar amanha a meia noite")
    assertFalse(parse("pagar amanha a meia noite")!!.weak)
  }

  @Test
  fun `data e hora com fala no meio ficam em trechos separados`() {
    val text = NormalizedText.of("ontem bebi 250 ml de agua as nove")
    val match = WhenParser.parse(text, ctx(quinta))!!

    assertEquals(listOf("ontem", "as nove"), match.parts.map { text.value.substring(it.first, it.last + 1) })
  }
}
