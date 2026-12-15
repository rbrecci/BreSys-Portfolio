package com.saker.bresys.core.voice

import com.saker.bresys.core.events.EventType
import java.time.Instant
import java.time.ZoneId

/**
 * O que a gramatica entendeu de uma fala, antes de virar `Event`. E um tipo de
 * `core/voice` e nao de `core/events` de proposito: quem monta o evento final e o
 * mapeador, que aplica fuso e origem.
 */
data class ParsedEvent(
  val type: EventType,
  val confidence: Double,
  /** Nulo significa agora. O fuso e aplicado por quem monta o `Event`. */
  val occurredAt: Instant? = null,
  val title: String? = null,
  val amountCents: Long? = null,
  val quantity: Double? = null,
  val unit: String? = null,
  val tags: List<String> = emptyList(),
  /** Campo que o card de confirmacao abre em foco, por ter vindo fraco. */
  val weakFields: Set<ParsedField> = emptySet(),
  /** Onde o gatilho caiu na fala normalizada, para desempatar. Nulo na nota, que nao tem gatilho. */
  val triggerStart: Int? = null,
)

enum class ParsedField { AMOUNT, QUANTITY, TITLE, WHEN }

/**
 * Um reconhecedor por intencao, todos sem estado, para a lista do `VoiceGrammar`
 * poder ser montada uma vez e compartilhada entre tela, tile e laboratorio.
 */
interface Recognizer {
  val type: EventType

  /** Nulo quando a intencao nao casa. Nunca lanca. */
  fun recognize(text: NormalizedText, ctx: ParseContext): ParsedEvent?
}

/**
 * `now` e `zone` vem do `AppContainer.clock`, nunca de `Instant.now()`, senao teste
 * de data relativa depende do relogio da maquina. `cupMl` vem do `stepQuantity` do
 * lembrete de agua, porque "um copo" nao tem tamanho fixo.
 */
data class ParseContext(
  val now: Instant,
  val zone: ZoneId = ZoneId.systemDefault(),
  val cupMl: Double = 500.0,
)
