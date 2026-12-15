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
 * A unica intencao que aceita data futura, porque e a unica em que o fato ainda nao
 * aconteceu. O numero da frase fica no titulo e nao vira valor: "preparar a sessao
 * 7" sem o 7 e outro recado.
 */
object TaskRecognizer : Recognizer {

  override val type = EventType.TASK

  override fun recognize(text: NormalizedText, ctx: ParseContext): ParsedEvent? {
    val trigger = Triggers.find(text, Triggers.TASK) ?: return null

    val whenMatch = WhenParser.parse(text, ctx)
    val title = TitleExtractor.extract(text, listOf(trigger.span) + whenMatch?.parts.orEmpty())

    val weak = mutableSetOf<ParsedField>()
    if (title == null) weak += ParsedField.TITLE
    if (whenMatch?.weak == true) weak += ParsedField.WHEN

    return ParsedEvent(
      type = type,
      confidence =
        Confidence.score(required = title != null, complement = whenMatch != null, orphan = false),
      occurredAt = whenMatch?.instant,
      title = title,
      weakFields = weak,
      triggerStart = trigger.span.first,
    )
  }
}
