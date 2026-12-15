package com.saker.bresys.core.voice.recognizers

import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.voice.Confidence
import com.saker.bresys.core.voice.NormalizedText
import com.saker.bresys.core.voice.ParseContext
import com.saker.bresys.core.voice.ParsedEvent
import com.saker.bresys.core.voice.ParsedField
import com.saker.bresys.core.voice.Recognizer
import com.saker.bresys.core.voice.WhenParser

/**
 * Escala de 1 a 5 gravada em `quantity`, nunca texto livre, senao nao da para
 * cruzar humor com sono depois. Sem adjetivo reconhecido o reconhecedor devolve
 * nulo: chutar neutro enche o historico de 3 que ninguem disse.
 */
object MoodRecognizer : Recognizer {

  override val type = EventType.MOOD

  /** Ordem importa: "muito bem" tem que ser testado antes de "bem". */
  private val scale =
    listOf(
      "muito bem" to 5.0,
      "de boa" to 3.0,
      "pessimo" to 1.0,
      "horrivel" to 1.0,
      "otimo" to 5.0,
      "ruim" to 2.0,
      "normal" to 3.0,
      "bem" to 4.0,
      "bom" to 4.0,
    )

  override fun recognize(text: NormalizedText, ctx: ParseContext): ParsedEvent? {
    val trigger = Triggers.find(text, Triggers.MOOD) ?: return null
    val level = scale.firstOrNull { text.containsWord(it.first) }?.second ?: return null

    val whenMatch = WhenParser.parse(text, ctx)
    val accepted = whenMatch?.takeIf { !it.isFuture }

    return ParsedEvent(
      type = type,
      confidence = Confidence.score(required = true, complement = accepted != null, orphan = false),
      occurredAt = accepted?.instant,
      quantity = level,
      unit = "scale5",
      weakFields = if (accepted?.weak == true) setOf(ParsedField.WHEN) else emptySet(),
      triggerStart = trigger.span.first,
    )
  }
}
