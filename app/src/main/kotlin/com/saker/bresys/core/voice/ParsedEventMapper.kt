package com.saker.bresys.core.voice

import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import java.util.UUID

/**
 * A ponte entre o que a gramatica entendeu e a linha da timeline.
 *
 * Funcao pura e sem acesso a repositorio de proposito: assim ela se prova sem Room,
 * e a decisao de o que nasce pendente fica num lugar so, em vez de espalhada entre
 * tela, tile e receiver.
 */
fun ParsedEvent.toEvent(
  rawText: String,
  ctx: ParseContext,
  id: String = UUID.randomUUID().toString(),
): Event {
  val happenedAt = occurredAt ?: ctx.now

  return Event(
    id = id,
    occurredAt = happenedAt,
    type = type,
    source = EventSource.VOICE,
    title = title,
    amountCents = amountCents,
    quantity = quantity,
    unit = unit,
    tags = tags,
    // O texto original, com acento e maiuscula: e por ele que se descobre depois
    // qual frase a gramatica errou, e o normalizado nao serve para isso.
    rawText = rawText,
    confidence = confidence,
    // Nada vindo de voz nasce confirmado, com uma excecao: copo de agua e contagem
    // reversivel, e parar para confirmar cada copo mataria o uso.
    status = if (type == EventType.WATER) EventStatus.CONFIRMED else EventStatus.PENDING,
    // Fala repetida e registro repetido de proposito. Tratar como duplicata apagaria
    // o segundo copo de verdade.
    dedupeKey = null,
    // O fato pode ser de ontem, o registro e de agora.
    createdAt = ctx.now,
    updatedAt = ctx.now,
  )
}
