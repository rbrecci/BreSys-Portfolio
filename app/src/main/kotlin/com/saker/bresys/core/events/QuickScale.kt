package com.saker.bresys.core.events

import java.time.Instant

/** Humor e energia de um toque na Hoje. So esses dois tipos usam a escala de 1 a 5. */
fun quickScaleEvent(type: EventType, value: Int, now: Instant, id: String): Event {
  require(type == EventType.MOOD || type == EventType.ENERGY) { "Tipo fora da escala: ${type.wire}" }
  require(value in 1..5) { "Valor fora de 1 a 5: $value" }
  val name = if (type == EventType.MOOD) "Humor" else "Energia"
  return Event(
    id = id,
    occurredAt = now,
    type = type,
    source = EventSource.MANUAL,
    status = EventStatus.CONFIRMED,
    title = "$name $value de 5",
    quantity = value.toDouble(),
    unit = "scale5",
  )
}
