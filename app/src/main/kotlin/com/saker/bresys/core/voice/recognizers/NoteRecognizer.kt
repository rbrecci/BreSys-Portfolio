package com.saker.bresys.core.voice.recognizers

import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.voice.NormalizedText
import com.saker.bresys.core.voice.ParseContext
import com.saker.bresys.core.voice.ParsedEvent
import com.saker.bresys.core.voice.ParsedField
import com.saker.bresys.core.voice.Recognizer
import com.saker.bresys.core.voice.VoiceGrammar
import com.saker.bresys.core.voice.WhenParser

/**
 * O guarda-chuva: fala que relata algo que aconteceu e nao casou com nenhuma
 * intencao especifica ainda merece registro. A confianca e fixa no piso do roteador
 * de proposito, porque nota tem que perder todo empate para intencao que casou de
 * verdade e, ao mesmo tempo, nunca ser recusada por falta de confianca.
 */
object NoteRecognizer : Recognizer {

  override val type = EventType.NOTE

  private val pastVerbs =
    setOf(
      "fui", "foi", "fiz", "tive", "teve", "vi", "deu", "rolou", "aconteceu", "tava", "estava",
      "era", "veio", "saiu", "sai", "li", "bebi", "dormi", "caiu", "entrou", "pus", "quis",
      "disse", "fez", "pude", "vim", "ficou", "fiquei", "houve",
    )

  private val token = Regex("[\\p{L}]+")

  override fun recognize(text: NormalizedText, ctx: ParseContext): ParsedEvent? {
    if (text.isBlank) return null
    if (!hasPastVerb(text)) return null

    val whenMatch = WhenParser.parse(text, ctx)
    val accepted = whenMatch?.takeIf { !it.isFuture }

    return ParsedEvent(
      type = type,
      confidence = VoiceGrammar.MIN_CONFIDENCE,
      occurredAt = accepted?.instant,
      // O texto cru, com acento e caixa, porque a nota e lida por gente.
      title = text.raw.trim(),
      weakFields = if (accepted?.weak == true) setOf(ParsedField.WHEN) else emptySet(),
    )
  }

  /**
   * Lista curta mais o sufixo "ei" do preterito de primeira pessoa, que e como a
   * fala de registro quase sempre comeca ("comprei", "falei", "terminei"). O
   * tamanho minimo tira "sei", "lei" e "rei", que nao sao passado.
   */
  private fun hasPastVerb(text: NormalizedText): Boolean =
    token.findAll(text.value).any { match ->
      val word = match.value
      word in pastVerbs || (word.length >= 5 && word.endsWith("ei"))
    }
}
