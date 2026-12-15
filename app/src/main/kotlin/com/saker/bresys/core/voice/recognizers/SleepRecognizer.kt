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
 * Sono sempre em horas em `quantity`, porque o cruzamento com contribuicoes soma
 * duracao por dia. Sem duracao falada o reconhecedor devolve nulo e "dormi mal"
 * cai na nota: chutar oito horas encheria o historico de noite que ninguem disse.
 */
object SleepRecognizer : Recognizer {

  override val type = EventType.SLEEP

  private const val MAX_HOURS = 24.0

  private val hoursWord = Regex("^\\s*horas?(?![\\p{L}\\p{N}])")
  private val minutesWord = Regex("^\\s*minutos?(?![\\p{L}\\p{N}])")
  private val minuteConnector = Regex("\\s+e\\s+")
  // Os bloqueadores repetem os do NumberParser, que nao le "meia" isolada.
  private val halfHourSuffix =
    Regex("^\\s+e\\s+meia(?![\\p{L}\\p{N}])(?![^\\p{L}\\p{N}]*(?:horas?|noite|duzias?)(?![\\p{L}\\p{N}]))")

  override fun recognize(text: NormalizedText, ctx: ParseContext): ParsedEvent? {
    val trigger = Triggers.find(text, Triggers.SLEEP) ?: return null

    val whenMatch = WhenParser.parse(text, ctx)
    val accepted = whenMatch?.takeIf { !it.isFuture }
    val numbers = NumberParser.parse(text)

    // "as 7 horas" e "as 23h" sao hora do dia: o numero que toca a data nao e duracao.
    val (duration, hoursEnd) =
      numbers.firstNotNullOfOrNull { number ->
        if (whenMatch?.touches(number.span()) == true) return@firstNotNullOfOrNull null
        val after = hoursWord.find(text.value.substring(number.end)) ?: return@firstNotNullOfOrNull null
        number to (number.end + after.range.last + 1)
      } ?: return null
    val halfHour = halfHourSuffix.containsMatchIn(text.value.substring(hoursEnd))
    val minutes =
      numbers.firstOrNull { number ->
        number.start >= hoursEnd &&
          minuteConnector.matches(text.value.substring(hoursEnd, number.start)) &&
          minutesWord.containsMatchIn(text.value.substring(number.end))
      }
    val hours =
      duration.value +
        when {
          halfHour -> 0.5
          minutes != null && minutes.value <= 59 -> minutes.value / 60.0
          else -> 0.0
        }

    val weak = mutableSetOf<ParsedField>()
    if (hours > MAX_HOURS || (minutes != null && minutes.value > 59)) weak += ParsedField.QUANTITY
    if (accepted?.weak == true) weak += ParsedField.WHEN

    val consumed = listOfNotNull(duration.span(), minutes?.span()) + whenMatch?.parts.orEmpty()

    return ParsedEvent(
      type = type,
      confidence =
        Confidence.score(
          // Sem duracao falada o reconhecedor ja devolveu nulo acima: aqui a duracao
          // existe, e acima de 24 horas ou com minutos fora de 59 so fica duvidosa.
          required = true,
          complement = accepted != null,
          orphan = numbers.any { number -> consumed.none { it.touches(number.span()) } },
        ),
      occurredAt = accepted?.instant,
      quantity = hours,
      unit = "hour",
      weakFields = weak,
      triggerStart = trigger.span.first,
    )
  }
}
