package com.saker.bresys.core.voice.recognizers

import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.voice.Confidence
import com.saker.bresys.core.voice.NormalizedText
import com.saker.bresys.core.voice.NumberMatch
import com.saker.bresys.core.voice.NumberParser
import com.saker.bresys.core.voice.ParseContext
import com.saker.bresys.core.voice.ParsedEvent
import com.saker.bresys.core.voice.ParsedField
import com.saker.bresys.core.voice.WhenMatch
import com.saker.bresys.core.voice.WhenParser

/**
 * O que os sete reconhecedores compartilham: achar o gatilho, cortar o titulo do
 * que sobrou da frase e, no caso das duas intencoes de dinheiro, o corpo inteiro,
 * que e identico e so troca o gatilho e o tipo.
 */

internal fun NumberMatch.span(): IntRange = start until end

internal fun WhenMatch.touches(range: IntRange): Boolean = parts.any { it.touches(range) }

internal fun IntRange.touches(other: IntRange): Boolean = first <= other.last && other.first <= last

internal class TriggerHit(val word: String, val span: IntRange)

internal object Triggers {

  val EXPENSE = listOf("gastei", "paguei", "comprei", "torrei")
  val INCOME = listOf("recebi", "ganhei", "caiu", "entrou")
  val WATER = listOf("bebi", "tomei")
  val MOOD = listOf("to", "estou", "tava", "dia")
  val SLEEP = listOf("dormi")
  val TASK = listOf("lembrar de", "preciso", "tenho que", "anotar que")

  /**
   * Gatilho de outra intencao no meio da frase nao e nome de estabelecimento, entao
   * sai do titulo. Os de humor ficam fora desta lista porque "dia" e "to" sao
   * palavra comum e levariam parte do titulo embora.
   */
  val verbs: Set<String> = (EXPENSE + INCOME + WATER + TASK).flatMap { it.split(" ") }.toSet()

  /** O gatilho mais a esquerda, porque e ele que ancora o corte do titulo. */
  fun find(text: NormalizedText, words: List<String>): TriggerHit? =
    words
      .mapNotNull { word ->
        val start = text.indexOfWord(word) ?: return@mapNotNull null
        val end = text.endOfWord(word) ?: return@mapNotNull null
        TriggerHit(word, start until end)
      }
      .minByOrNull { it.span.first }
}

internal object TitleExtractor {

  private val fillers =
    setOf(
      "no", "na", "nos", "nas", "do", "da", "dos", "das", "de", "em", "pra", "para", "pro",
      "e", "a", "o", "os", "as", "um", "uma", "com", "que", "meu", "minha",
    )

  private val token = Regex("[\\p{L}\\p{N}]+(?:[.,][\\p{L}\\p{N}]+)*")

  /**
   * Preposicao de ligacao so cai quando sobra na borda: no meio ela e parte do nome
   * ("casa da jamilly"), na borda e lixo de corte ("de busao" vira "busao").
   */
  fun extract(text: NormalizedText, consumed: List<IntRange>, drop: Set<String> = emptySet()): String? {
    val kept =
      token
        .findAll(text.value)
        .filterNot { match -> consumed.any { it.touches(match.range) } }
        .map { it.value }
        .toMutableList()

    val removable = fillers + drop
    while (kept.isNotEmpty() && kept.first() in removable) kept.removeAt(0)
    while (kept.isNotEmpty() && kept.last() in removable) kept.removeAt(kept.size - 1)

    return kept.joinToString(" ").ifBlank { null }
  }
}

/**
 * Gasto e receita diferem no gatilho e no sinal, que vem do verbo e nunca do valor,
 * entao o corpo e um so. Data futura e descartada aqui: gasto que ainda nao
 * aconteceu nao e gasto, e virar tarefa seria a gramatica decidindo pelo usuario.
 */
internal object MoneyIntent {

  fun recognize(
    type: EventType,
    words: List<String>,
    text: NormalizedText,
    ctx: ParseContext,
  ): ParsedEvent? {
    val trigger = Triggers.find(text, words) ?: return null

    val whenMatch = WhenParser.parse(text, ctx)
    val accepted = whenMatch?.takeIf { !it.isFuture }
    val numbers = NumberParser.parse(text)

    // Numero dentro da expressao de tempo e hora, nao preco: "as 3 da tarde" nao
    // pode virar tres reais.
    val candidates = numbers.filterNot { number -> whenMatch?.touches(number.span()) == true }
    val amount = candidates.firstOrNull { it.start >= trigger.span.last } ?: candidates.firstOrNull()

    val consumed = listOfNotNull(trigger.span, amount?.span()) + whenMatch?.parts.orEmpty()
    val title = TitleExtractor.extract(text, consumed + numbers.map { it.span() }, Triggers.verbs)
    val orphan = numbers.any { number -> consumed.none { it.touches(number.span()) } }

    val weak = mutableSetOf<ParsedField>()
    if (amount == null || orphan) weak += ParsedField.AMOUNT
    if (accepted?.weak == true) weak += ParsedField.WHEN

    return ParsedEvent(
      type = type,
      confidence = Confidence.score(required = amount != null, complement = title != null || accepted != null, orphan = orphan),
      occurredAt = accepted?.instant,
      title = title,
      amountCents = amount?.cents,
      weakFields = weak,
      triggerStart = trigger.span.first,
    )
  }
}
