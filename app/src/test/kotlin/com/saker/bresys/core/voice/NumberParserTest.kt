package com.saker.bresys.core.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Os casos extremos vem nomeados um por um do plano da fase 2, e o criterio de cada
 * um e o valor em centavos, porque dinheiro no app e `Long` e nunca `Double`.
 */
class NumberParserTest {

  private fun centsOf(phrase: String): Long {
    val matches = NumberParser.parse(NormalizedText.of(phrase))
    assertTrue("nenhum numero achado em '$phrase'", matches.isNotEmpty())
    return matches.first().cents
  }

  private fun valueOf(phrase: String): Double = NumberParser.parse(NormalizedText.of(phrase)).first().value

  @Test
  fun `ordem crescente com e nao e composicao, e sim reais e centavos`() {
    assertEquals(250L, centsOf("dois e cinquenta"))
    assertEquals(1550L, centsOf("quinze e cinquenta"))
  }

  @Test
  fun `ordem decrescente com e e composicao aditiva`() {
    assertEquals(3200L, centsOf("trinta e dois"))
    assertEquals(150_000L, centsOf("mil e quinhentos"))
    assertEquals(12_500L, centsOf("cento e vinte e cinco"))
  }

  @Test
  fun `numero falado sozinho sai sem composicao`() {
    assertEquals(5000L, centsOf("cinquenta"))
    assertEquals(20_000L, centsOf("duzentos"))
  }

  @Test
  fun `ponto antes de tres digitos e separador de milhar, nao decimal`() {
    assertEquals(1500.0, valueOf("paguei 1.500 no notebook"), 0.0001)
    assertEquals(150_000L, centsOf("paguei 1.500 no notebook"))
  }

  @Test
  fun `virgula e separador decimal`() {
    assertEquals(3250L, centsOf("gastei 32,50 no mercado"))
  }

  @Test
  fun `digito com e tambem vira reais e centavos`() {
    assertEquals(1550L, centsOf("paguei 15 e 50 de busao"))
  }

  @Test
  fun `meia vale seis so depois de outro numero falado`() {
    // Entra na cadeia pela mesma regra dos outros numeros, entao "vinte e meia"
    // vale o mesmo que "vinte e seis". Concatenacao de digito falado, do tipo
    // telefone, nao e caso de moeda e fica de fora.
    assertEquals(26.0, valueOf("vinte e meia"), 0.0001)

    val sozinha = NumberParser.parse(NormalizedText.of("meia"))
    assertTrue("'meia' sozinha nao e numero de moeda", sozinha.isEmpty())
  }

  @Test
  fun `meia hora nunca e numero`() {
    val matches = NumberParser.parse(NormalizedText.of("corri meia hora"))
    assertTrue("'meia hora' nao e valor", matches.isEmpty())
  }

  @Test
  fun `sufixo e prefixo de moeda sao reconhecidos`() {
    listOf(
        "gastei 32 reais",
        "gastei 32 real",
        "gastei 32 conto",
        "gastei 32 contos",
        "gastei 32 pila",
        "gastei r\$ 32",
      )
      .forEach { phrase ->
        val match = NumberParser.parse(NormalizedText.of(phrase)).first()
        assertEquals("valor errado em '$phrase'", 3200L, match.cents)
        assertTrue("moeda nao marcada em '$phrase'", match.isCurrency)
      }
  }

  @Test
  fun `numero sem marca de moeda nao vira moeda`() {
    assertFalse(NumberParser.parse(NormalizedText.of("bebi 500 ml de agua")).first().isCurrency)
  }

  @Test
  fun `multiplicador mil aceita numero antes`() {
    assertEquals(2500.0, valueOf("recebi dois mil e quinhentos do freela"), 0.0001)
  }

  @Test
  fun `cada numero sai com o trecho que consumiu`() {
    val text = NormalizedText.of("gastei 200 e recebi 50")
    val matches = NumberParser.parse(text)

    assertEquals(2, matches.size)
    assertEquals(200.0, matches[0].value, 0.0001)
    assertEquals(50.0, matches[1].value, 0.0001)
    assertEquals("200", text.value.substring(matches[0].start, matches[0].end))
    assertEquals("50", text.value.substring(matches[1].start, matches[1].end))
  }

  @Test
  fun `texto sem numero devolve lista vazia`() {
    assertTrue(NumberParser.parse(NormalizedText.of("anotar que a sessao atrasou")).isEmpty())
  }

  @Test
  fun `e meio depois do numero soma meia unidade`() {
    assertEquals(2.5, valueOf("dois e meio"), 0.0001)
    assertEquals(1.5, valueOf("um e meio"), 0.0001)
  }

  @Test
  fun `centavos falados depois da palavra real continuam o mesmo valor`() {
    assertEquals(150L, centsOf("um real e cinquenta"))
    assertEquals(1025L, centsOf("dez reais e vinte e cinco"))
    assertEquals(1025L, centsOf("dez reais e vinte e cinco centavos"))
  }
}
