package com.saker.bresys.core.events

import java.time.Instant

/**
 * Tipo do evento. O nome em minusculas e o valor gravado na coluna `type` do
 * Postgres, por isso o mapeamento e explicito e nao depende de `name`.
 */
enum class EventType(val wire: String) {
  WATER("water"),
  EXPENSE("expense"),
  INCOME("income"),
  MOOD("mood"),
  ENERGY("energy"),
  SLEEP("sleep"),
  WEIGHT("weight"),
  MEAL("meal"),
  HABIT_CHECK("habit_check"),
  /** Tarefa falada e tarefa criada, nao concluida, e por isso nao e o `TASK_DONE`. */
  TASK("task"),
  TASK_DONE("task_done"),
  COMMIT("commit"),
  FOCUS("focus"),
  /** Tempo de editor do dia por projeto, gravado pelo script do ActivityWatch. */
  CODING_TIME("coding_time"),
  NOTE("note");

  companion object {
    fun fromWire(value: String): EventType =
      entries.firstOrNull { it.wire == value } ?: error("Tipo de evento desconhecido: $value")
  }
}

/** De onde o evento veio. Serve para auditoria e para a tela de diagnostico. */
enum class EventSource(val wire: String) {
  MANUAL("manual"),
  VOICE("voice"),
  TILE("tile"),
  REMINDER("reminder"),
  PLUGGY("pluggy"),
  GITHUB("github"),
  ACTIVITYWATCH("activitywatch"),
  RULE("rule");

  companion object {
    fun fromWire(value: String): EventSource =
      entries.firstOrNull { it.wire == value } ?: error("Origem de evento desconhecida: $value")
  }
}

/**
 * `PENDING` existe porque nada vindo de voz ou de regra nasce confirmado.
 * Entrada manual e botao de notificacao nascem `CONFIRMED`.
 */
enum class EventStatus(val wire: String) {
  PENDING("pending"),
  CONFIRMED("confirmed"),
  DISMISSED("dismissed");

  companion object {
    fun fromWire(value: String): EventStatus =
      entries.firstOrNull { it.wire == value } ?: error("Status de evento desconhecido: $value")
  }
}

/**
 * Uma linha da timeline unica. Todo registro do sistema vira um destes, venha de
 * onde vier, porque o relatorio cruzado e o produto e ele morre em modelo
 * fragmentado por modulo.
 *
 * Dinheiro em centavos inteiros, tempo sempre em `Instant`, e o fuso aplicado so
 * na apresentacao.
 */
data class Event(
  val id: String,
  val occurredAt: Instant,
  val type: EventType,
  val source: EventSource,
  val title: String? = null,
  val amountCents: Long? = null,
  val quantity: Double? = null,
  val unit: String? = null,
  val tags: List<String> = emptyList(),
  val rawText: String? = null,
  val confidence: Double? = null,
  val status: EventStatus = EventStatus.CONFIRMED,
  val externalId: String? = null,
  val dedupeKey: String? = null,
  val metadata: Map<String, String> = emptyMap(),
  val createdAt: Instant = occurredAt,
  val updatedAt: Instant = createdAt,
)

/** Filtro da timeline. Campo nulo significa que aquele eixo nao filtra nada. */
data class TimelineFilter(
  val types: Set<EventType> = emptySet(),
  val sources: Set<EventSource> = emptySet(),
  val statuses: Set<EventStatus> = setOf(EventStatus.CONFIRMED, EventStatus.PENDING),
  val from: Instant? = null,
  val to: Instant? = null,
  val query: String? = null,
  val tag: String? = null,
)
