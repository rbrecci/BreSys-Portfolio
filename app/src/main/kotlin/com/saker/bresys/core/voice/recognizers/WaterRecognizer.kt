package com.saker.bresys.core.voice.recognizers

import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.voice.Confidence
import com.saker.bresys.core.voice.NormalizedText
import com.saker.bresys.core.voice.NumberParser
import com.saker.bresys.core.voice.ParseContext
import com.saker.bresys.core.voice.ParsedEvent
import com.saker.bresys.core.voice.ParsedField
import com.saker.bresys.core.voice.Recognizer
import com.saker.bresys.core.voice.WhenParser

/**
 * Agua sempre em ml, porque duas unidades no mesmo campo forcam camada de conversao
 * em tudo que le o historico. "Um copo" nao tem tamanho fixo: resolve pelo `cupMl`
 * do contexto, que vem do lembrete de agua.
 */
object WaterRecognizer : Recognizer {

  override val type = EventType.WATER

  private val cups = setOf("copo", "copos")
  private val litres = setOf("litro", "litros")
  private val halfSuffix = Regex("^e meio(?![\\p{L}\\p{N}])")
  private const val LITRE_ML = 1000.0

  override fun recognize(text: NormalizedText, ctx: ParseContext): ParsedEvent? {
    val trigger = Triggers.find(text, Triggers.WATER) ?: return null
    // "tomei um remedio" tem o verbo e nao e agua. Sem "copo" nem "agua", nao casa.
    if (!text.containsWord("copo", "copos", "agua")) return null

    val whenMatch = WhenParser.parse(text, ctx)
    val accepted = whenMatch?.takeIf { !it.isFuture }
    val numbers = NumberParser.parse(text)
    val spoken = numbers.firstOrNull { whenMatch?.touches(it.span()) != true }
    val hasCup = text.containsWord("copo", "copos")
    val halfLitre = text.containsWord("meio litro")

    val unit = spoken?.let { unitAfter(text, it.end) }
    val quantity =
      when {
        spoken == null && halfLitre -> LITRE_ML / 2
        spoken == null -> ctx.cupMl
        unit in cups -> (spoken.value + if (halfAfterUnit(text, spoken.end, unit!!)) 0.5 else 0.0) * ctx.cupMl
        // "um litro" gravava 1 ml direto, sem card.
        unit in litres -> spoken.value * LITRE_ML
        // Numero solto e volume falado direto, com ou sem a palavra "ml".
        else -> spoken.value
      }

    val consumed = listOfNotNull(spoken?.span()) + whenMatch?.parts.orEmpty()
    val weak = mutableSetOf<ParsedField>()
    // Sem numero e sem copo a quantidade e chute: o card abre no campo.
    if (spoken == null && !hasCup && !halfLitre) weak += ParsedField.QUANTITY
    if (accepted?.weak == true) weak += ParsedField.WHEN

    return ParsedEvent(
      type = type,
      confidence =
        Confidence.score(
          // A quantidade sempre sai resolvida (falada ou o copo do contexto). Se
          // "agua" sem numero contasse como ausente, cairia abaixo do piso e a nota
          // ficaria com a fala, quebrando a D28.
          required = true,
          complement = accepted != null,
          orphan = numbers.any { number -> consumed.none { it.touches(number.span()) } },
        ),
      occurredAt = accepted?.instant,
      quantity = quantity,
      unit = "ml",
      weakFields = weak,
      triggerStart = trigger.span.first,
    )
  }

  /** "um copo e meio": a fracao vem depois da unidade, onde o `NumberParser` nao olha. */
  private fun halfAfterUnit(text: NormalizedText, end: Int, unit: String): Boolean {
    val afterUnit = text.value.substring(end).trimStart().removePrefix(unit).trimStart()
    return halfSuffix.containsMatchIn(afterUnit)
  }

  /** A palavra colada depois do numero, que e quem diz se e copo ou volume. */
  private fun unitAfter(text: NormalizedText, end: Int): String {
    if (end >= text.value.length) return ""
    return text.value.substring(end).trimStart().takeWhile { it.isLetter() }
  }
}
