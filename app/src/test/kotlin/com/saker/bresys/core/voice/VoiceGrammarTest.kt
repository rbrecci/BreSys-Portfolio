package com.saker.bresys.core.voice

import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.voice.recognizers.MoodRecognizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Relogio fixo em quinta, 8 de outubro de 2026, 15h30 em Sao Paulo. Nenhum teste
 * aqui chama `Instant.now()`: data relativa resolvida contra o relogio da maquina
 * passa hoje e falha amanha.
 */
class VoiceGrammarTest {

  private val zone = ZoneId.of("America/Sao_Paulo")

  private val quinta = at(2026, 10, 8, 15, 30)

  private val grammar = VoiceGrammar()

  private val ctx = ParseContext(now = quinta, zone = zone)

  private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int): Instant =
    LocalDateTime.of(year, month, day, hour, minute).atZone(zone).toInstant()

  private fun parse(phrase: String, context: ParseContext = ctx): ParsedEvent? = grammar.parse(phrase, context)

  private fun event(phrase: String, type: EventType, context: ParseContext = ctx): ParsedEvent {
    val parsed = parse(phrase, context)
    assertTrue("nada reconhecido em '$phrase'", parsed != null)
    assertEquals("intencao errada em '$phrase'", type, parsed!!.type)
    return parsed
  }

  @Test
  fun `gasto com valor em reais e estabelecimento`() {
    val parsed = event("gastei 32 reais no mercado", EventType.EXPENSE)
    assertEquals(3200L, parsed.amountCents)
    assertEquals("mercado", parsed.title)
    assertNull(parsed.occurredAt)
  }

  @Test
  fun `gasto com centavos falados e sem a palavra reais`() {
    val parsed = event("paguei quinze e cinquenta de busao", EventType.EXPENSE)
    assertEquals(1550L, parsed.amountCents)
    assertEquals("busao", parsed.title)
  }

  @Test
  fun `gasto com torrei e estabelecimento`() {
    val parsed = event("torrei 50 reais na padaria", EventType.EXPENSE)
    assertEquals(5000L, parsed.amountCents)
    assertEquals("padaria", parsed.title)
  }

  @Test
  fun `gasto sem valor guarda a data e marca o valor como fraco`() {
    val parsed = event("comprei pao ontem de manha", EventType.EXPENSE)
    assertEquals("pao", parsed.title)
    assertNull(parsed.amountCents)
    assertEquals(at(2026, 10, 7, 8, 0), parsed.occurredAt)
    assertTrue("valor ausente devia abrir o campo", ParsedField.AMOUNT in parsed.weakFields)
  }

  @Test
  fun `receita com numero digitado e origem`() {
    val parsed = event("recebi 200 do freela", EventType.INCOME)
    assertEquals(20000L, parsed.amountCents)
    assertEquals("freela", parsed.title)
  }

  @Test
  fun `receita com numero falado e origem`() {
    val parsed = event("recebi duzentos do freela", EventType.INCOME)
    assertEquals(20000L, parsed.amountCents)
    assertEquals("freela", parsed.title)
  }

  @Test
  fun `receita com caiu e data de hoje`() {
    val parsed = event("caiu 1500 reais na conta hoje", EventType.INCOME)
    assertEquals(150000L, parsed.amountCents)
    assertEquals("conta", parsed.title)
    assertEquals(quinta, parsed.occurredAt)
  }

  @Test
  fun `receita com ganhei e sem complemento`() {
    val parsed = event("ganhei 50 reais", EventType.INCOME)
    assertEquals(5000L, parsed.amountCents)
    assertNull(parsed.title)
  }

  @Test
  fun `um copo resolve pelo tamanho de copo do contexto`() {
    val parsed = event("bebi um copo", EventType.WATER)
    assertEquals(500.0, parsed.quantity!!, 0.0)
    assertEquals("ml", parsed.unit)
  }

  @Test
  fun `copo usa o cupMl configurado e nao um valor fixo`() {
    val parsed = event("bebi um copo", EventType.WATER, ctx.copy(cupMl = 250.0))
    assertEquals(250.0, parsed.quantity!!, 0.0)
  }

  @Test
  fun `mililitro falado entra direto sem multiplicar`() {
    val parsed = event("tomei 500 ml de agua", EventType.WATER)
    assertEquals(500.0, parsed.quantity!!, 0.0)
    assertEquals("ml", parsed.unit)
  }

  @Test
  fun `dois copos multiplicam o tamanho do copo`() {
    val parsed = event("bebi dois copos de agua", EventType.WATER)
    assertEquals(1000.0, parsed.quantity!!, 0.0)
  }

  @Test
  fun `agua sem quantidade assume um copo e marca o campo como fraco`() {
    val parsed = event("bebi agua", EventType.WATER)
    assertEquals(500.0, parsed.quantity!!, 0.0)
    assertTrue("quantidade chutada devia abrir o campo", ParsedField.QUANTITY in parsed.weakFields)
  }

  @Test
  fun `humor com bem vale quatro na escala de cinco`() {
    val parsed = event("to bem hoje", EventType.MOOD)
    assertEquals(4.0, parsed.quantity!!, 0.0)
    assertEquals("scale5", parsed.unit)
    assertEquals(quinta, parsed.occurredAt)
  }

  @Test
  fun `humor com dia ruim vale dois`() {
    val parsed = event("dia ruim", EventType.MOOD)
    assertEquals(2.0, parsed.quantity!!, 0.0)
  }

  @Test
  fun `humor com otimo vale cinco`() {
    val parsed = event("estou otimo", EventType.MOOD)
    assertEquals(5.0, parsed.quantity!!, 0.0)
  }

  @Test
  fun `humor com pessimo no passado vale um e guarda a data`() {
    val parsed = event("tava pessimo ontem", EventType.MOOD)
    assertEquals(1.0, parsed.quantity!!, 0.0)
    assertEquals(at(2026, 10, 7, 15, 30), parsed.occurredAt)
  }

  @Test
  fun `de boa vale tres e muito bem vale cinco`() {
    assertEquals(3.0, event("to de boa", EventType.MOOD).quantity!!, 0.0)
    assertEquals(5.0, event("to muito bem", EventType.MOOD).quantity!!, 0.0)
  }

  @Test
  fun `sono com horas em digito vale a duracao em horas`() {
    val parsed = event("dormi 7 horas", EventType.SLEEP)
    assertEquals(7.0, parsed.quantity!!, 0.0)
    assertEquals("hour", parsed.unit)
    assertTrue(parsed.weakFields.isEmpty())
  }

  @Test
  fun `sono com sete horas e meia vale sete e meio`() {
    val parsed = event("dormi sete horas e meia", EventType.SLEEP)
    assertEquals(7.5, parsed.quantity!!, 0.0)
    assertEquals("hour", parsed.unit)
  }

  @Test
  fun `sono com horas e minutos em digitos soma a fracao da hora`() {
    val parsed = event("dormi 7 horas e 30 minutos", EventType.SLEEP)
    assertEquals(7.5, parsed.quantity!!, 0.0)
    assertTrue(parsed.weakFields.isEmpty())
    assertEquals(event("dormi 7 horas", EventType.SLEEP).confidence, parsed.confidence, 0.0)
  }

  @Test
  fun `sono com minutos falados soma a fracao da hora`() {
    val parsed = event("dormi sete horas e quinze minutos", EventType.SLEEP)
    assertEquals(7.25, parsed.quantity!!, 0.0)
  }

  @Test
  fun `sono com minutos acima de 59 abre o campo sem somar`() {
    val parsed = event("dormi sete horas e 90 minutos", EventType.SLEEP)
    assertEquals(7.0, parsed.quantity!!, 0.0)
    assertTrue(ParsedField.QUANTITY in parsed.weakFields)
  }

  @Test
  fun `meia hora depois da duracao nao acrescenta meia hora ao sono`() {
    val parsed = event("dormi sete horas e meia hora depois fui trabalhar", EventType.SLEEP)
    assertEquals(7.0, parsed.quantity!!, 0.0)
  }

  @Test
  fun `meia seguida de bloqueador do NumberParser nao acrescenta ao sono`() {
    listOf("horas", "noite", "duzia", "duzias").forEach { blocker ->
      val parsed = event("dormi sete horas e meia $blocker", EventType.SLEEP)
      assertEquals(7.0, parsed.quantity!!, 0.0)
    }
  }

  @Test
  fun `sono com sete horas e meia ontem mantem a fracao e a data`() {
    val parsed = event("dormi sete horas e meia ontem", EventType.SLEEP)
    assertEquals(7.5, parsed.quantity!!, 0.0)
    assertEquals(at(2026, 10, 7, 15, 30), parsed.occurredAt)
  }

  @Test
  fun `sono usa somente o primeiro complemento depois das horas`() {
    assertEquals(7.5, event("dormi sete horas e meia e quinze minutos", EventType.SLEEP).quantity!!, 0.0)
    assertEquals(7.25, event("dormi sete horas e quinze minutos e meia", EventType.SLEEP).quantity!!, 0.0)
  }

  @Test
  fun `sono aceita minuto no singular e o limite de 59 minutos`() {
    assertEquals(7.0 + 1.0 / 60.0, event("dormi sete horas e um minuto", EventType.SLEEP).quantity!!, 0.0)
    val parsed = event("dormi sete horas e 59 minutos", EventType.SLEEP)
    assertEquals(7.0 + 59.0 / 60.0, parsed.quantity!!, 0.0)
    assertTrue(parsed.weakFields.isEmpty())
  }

  @Test
  fun `sono com seis horas ontem guarda a data`() {
    val parsed = event("dormi 6 horas ontem", EventType.SLEEP)
    assertEquals(6.0, parsed.quantity!!, 0.0)
    assertEquals(at(2026, 10, 7, 15, 30), parsed.occurredAt)
  }

  @Test
  fun `sono com data futura descarta a data e continua sono`() {
    val parsed = event("dormi 6 horas amanha", EventType.SLEEP)
    assertEquals(6.0, parsed.quantity!!, 0.0)
    assertNull(parsed.occurredAt)
  }

  @Test
  fun `dormi mal sem numero cai na nota`() {
    event("dormi mal", EventType.NOTE)
    event("dormi mal ontem", EventType.NOTE)
  }

  @Test
  fun `dormi meia hora nao e noite e cai na nota`() {
    event("dormi meia hora", EventType.NOTE)
  }

  @Test
  fun `hora do dia depois de dormi nao e duracao`() {
    event("dormi as 23h", EventType.NOTE)
    event("dormi as 7 horas", EventType.NOTE)
  }

  @Test
  fun `sono acima de 24 horas abre o card no campo da quantidade`() {
    val parsed = event("dormi 30 horas", EventType.SLEEP)
    assertEquals(30.0, parsed.quantity!!, 0.0)
    assertTrue(ParsedField.QUANTITY in parsed.weakFields)
  }

  @Test
  fun `tarefa mantem o numero que faz parte do titulo`() {
    val parsed = event("lembrar de preparar a sessao 7", EventType.TASK)
    assertEquals("preparar a sessao 7", parsed.title)
  }

  @Test
  fun `tarefa aceita data futura`() {
    val parsed = event("preciso comprar pao amanha", EventType.TASK)
    assertEquals("comprar pao", parsed.title)
    assertEquals(at(2026, 10, 9, 15, 30), parsed.occurredAt)
  }

  @Test
  fun `tarefa com tenho que`() {
    val parsed = event("tenho que ligar pro dentista", EventType.TASK)
    assertEquals("ligar pro dentista", parsed.title)
  }

  @Test
  fun `tarefa com anotar que`() {
    val parsed = event("anotar que a sessao foi otima", EventType.TASK)
    assertEquals("sessao foi otima", parsed.title)
  }

  @Test
  fun `nota guarda o texto cru como titulo`() {
    val parsed = event("Conversei com a Jamilly sobre a viagem", EventType.NOTE)
    assertEquals("Conversei com a Jamilly sobre a viagem", parsed.title)
  }

  @Test
  fun `nota pega verbo no passado que nao e gatilho de ninguem`() {
    val parsed = event("fui na casa da jamilly", EventType.NOTE)
    assertEquals("fui na casa da jamilly", parsed.title)
  }

  @Test
  fun `nota fica abaixo de qualquer intencao que casou de verdade`() {
    val nota = event("fui na casa da jamilly", EventType.NOTE)
    val gasto = event("gastei 32 reais no mercado", EventType.EXPENSE)
    assertTrue("nota nao pode empatar para cima", nota.confidence < gasto.confidence)
  }

  @Test
  fun `tomei um remedio nao e agua porque falta copo e agua no texto`() {
    val parsed = event("tomei um remedio", EventType.NOTE)
    assertEquals("tomei um remedio", parsed.title)
  }

  @Test
  fun `numero orfao derruba a confianca do gasto e marca o valor como fraco`() {
    val parsed = event("gastei 200 e recebi 50", EventType.EXPENSE)
    assertEquals(20000L, parsed.amountCents)
    assertTrue("valor duvidoso devia abrir o campo", ParsedField.AMOUNT in parsed.weakFields)
    // Gatilho 0,6 mais valor 0,2 menos orfao 0,3, sem complemento nenhum.
    assertEquals(0.5, parsed.confidence, 1e-9)
    val semOrfao = event("gastei 200 e recebi", EventType.EXPENSE)
    assertEquals(0.8, semOrfao.confidence, 1e-9)
  }

  @Test
  fun `humor sem escala reconhecida devolve nulo em vez de chutar neutro`() {
    assertNull(MoodRecognizer.recognize(NormalizedText.of("to meio esquisito hoje"), ctx))
    assertNull(parse("to meio esquisito hoje"))
  }

  @Test
  fun `fala vazia devolve nulo`() {
    assertNull(parse(""))
    assertNull(parse("   "))
  }

  @Test
  fun `fala so com ruido devolve nulo`() {
    assertNull(parse("ahn"))
    assertNull(parse("hmm ta"))
  }

  @Test
  fun `hora falada nao vira valor de gasto`() {
    val parsed = event("gastei as 3 da tarde", EventType.EXPENSE)
    assertNull(parsed.amountCents)
    assertEquals(at(2026, 10, 8, 15, 0), parsed.occurredAt)
  }

  @Test
  fun `data futura e ignorada fora de tarefa`() {
    val parsed = event("gastei 32 reais no mercado amanha", EventType.EXPENSE)
    assertEquals(3200L, parsed.amountCents)
    assertNull("gasto futuro nao existe", parsed.occurredAt)
  }

  @Test
  fun `hora sem periodo do dia marca a data como fraca`() {
    val parsed = event("gastei 32 reais no mercado as 10", EventType.EXPENSE)
    assertTrue("hora chutada devia abrir o campo", ParsedField.WHEN in parsed.weakFields)
  }

  @Test
  fun `empate resolve pela ordem da lista com nota em ultimo`() {
    val tentativas = grammar.explain(NormalizedText.of("gastei 200 e recebi 50"), ctx)
    assertTrue("faltou tentativa na explicacao", tentativas.size >= 3)
    assertEquals(EventType.EXPENSE, tentativas.first().type)
    assertEquals(EventType.NOTE, tentativas.last().type)
  }

  @Test
  fun `explain mostra a tentativa que o roteador recusou`() {
    val fraco =
      object : Recognizer {
        override val type = EventType.NOTE

        override fun recognize(text: NormalizedText, ctx: ParseContext): ParsedEvent =
          ParsedEvent(type = EventType.NOTE, confidence = 0.4, title = text.value)
      }
    val recusado = VoiceGrammar(listOf(fraco))
    val text = NormalizedText.of("qualquer coisa")
    assertNull(recusado.parse(text, ctx))
    assertEquals(1, recusado.explain(text, ctx).size)
  }

  @Test
  fun `a formula de confianca vale gatilho mais obrigatorio mais complemento`() {
    assertEquals(0.9, event("gastei 32 reais no mercado", EventType.EXPENSE).confidence, 1e-9)
    assertEquals(0.8, event("ganhei 50 reais", EventType.INCOME).confidence, 1e-9)
    assertEquals(0.5, event("comprei pao ontem de manha", EventType.EXPENSE).confidence, 1e-9)
    assertEquals(0.8, event("bebi agua", EventType.WATER).confidence, 1e-9)
    assertEquals(VoiceGrammar.MIN_CONFIDENCE, event("fui na casa da jamilly", EventType.NOTE).confidence, 1e-9)
  }

  @Test
  fun `confianca fica dentro de zero e um`() {
    val frases =
      listOf(
        "gastei 32 reais no mercado",
        "recebi 200 do freela",
        "bebi um copo",
        "dia ruim",
        "lembrar de preparar a sessao 7",
        "fui na casa da jamilly",
      )
    frases.forEach { frase ->
      val parsed = parse(frase)
      assertTrue("nada reconhecido em '$frase'", parsed != null)
      assertTrue("confianca fora da faixa em '$frase'", parsed!!.confidence in 0.0..1.0)
    }
  }

  @Test
  fun `agua em litro vira mililitro`() {
    assertEquals(1000.0, event("bebi um litro de agua", EventType.WATER).quantity!!, 0.001)
    assertEquals(2000.0, event("bebi dois litros de agua", EventType.WATER).quantity!!, 0.001)
    assertEquals(1500.0, event("bebi 1,5 litro de agua", EventType.WATER).quantity!!, 0.001)
    val half = event("bebi meio litro de agua", EventType.WATER, ParseContext(now = quinta, zone = zone, cupMl = 250.0))
    assertEquals(500.0, half.quantity!!, 0.001)
    assertTrue(ParsedField.QUANTITY !in half.weakFields)
  }

  @Test
  fun `copo com e meio usa a fracao`() {
    assertEquals(1250.0, event("bebi dois e meio copos", EventType.WATER).quantity!!, 0.001)
    assertEquals(750.0, event("bebi um copo e meio", EventType.WATER).quantity!!, 0.001)
  }

  @Test
  fun `numero entre a data e a hora continua sendo a quantidade de agua`() {
    val parsed = event("ontem bebi 250 ml de agua as nove", EventType.WATER)
    assertEquals(250.0, parsed.quantity!!, 0.001)
    assertEquals(at(2026, 10, 7, 9, 0), parsed.occurredAt)
    assertTrue(ParsedField.QUANTITY !in parsed.weakFields)
  }

  @Test
  fun `gasto sem valor perde 0,2 e cai abaixo do piso`() {
    val gasto = grammar.explain(NormalizedText.of("gastei"), ctx).first { it.type == EventType.EXPENSE }
    assertEquals(0.4, gasto.confidence, 1e-9)
    assertTrue("o gasto sem valor devia ficar abaixo do piso", gasto.confidence < VoiceGrammar.MIN_CONFIDENCE)
    assertTrue("o gasto recusado nao pode ser o escolhido", parse("gastei")?.type != EventType.EXPENSE)
  }

  @Test
  fun `empate entre receita e gasto resolve pela posicao do gatilho`() {
    val receita = event("ganhei 50 e gastei 200", EventType.INCOME)
    assertEquals(5000L, receita.amountCents)
    val gasto = event("gastei 200 e ganhei 50", EventType.EXPENSE)
    assertEquals(20000L, gasto.amountCents)
  }

  @Test
  fun `agua sem numero continua agua e um copo continua salvando direto`() {
    val copo = event("bebi um copo", EventType.WATER)
    assertTrue("copo resolvido pelo cupMl nao e campo fraco", copo.weakFields.isEmpty())
    val agua = event("bebi agua", EventType.WATER)
    assertTrue(agua.confidence >= VoiceGrammar.MIN_CONFIDENCE)
  }

  @Test
  fun `nota segue com a confianca fixa no piso e sem posicao de gatilho`() {
    val nota = event("fui na casa da jamilly", EventType.NOTE)
    assertEquals(VoiceGrammar.MIN_CONFIDENCE, nota.confidence, 1e-9)
    assertNull(nota.triggerStart)
  }

  @Test
  fun `todo reconhecedor com gatilho guarda a posicao dele na fala`() {
    assertEquals(0, event("gastei 32 reais no mercado", EventType.EXPENSE).triggerStart)
    assertEquals(0, event("recebi 200 do freela", EventType.INCOME).triggerStart)
    assertEquals(5, event("hoje bebi um copo", EventType.WATER).triggerStart)
    assertEquals(0, event("dia ruim", EventType.MOOD).triggerStart)
    assertEquals(0, event("dormi 7 horas", EventType.SLEEP).triggerStart)
    assertEquals(0, event("preciso comprar pao amanha", EventType.TASK).triggerStart)
  }

  @Test
  fun `gasto com centavos falados depois da palavra real`() {
    assertEquals(150L, event("gastei um real e cinquenta", EventType.EXPENSE).amountCents)
  }
}
