package com.saker.bresys.core.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant

/**
 * Espelho local de `events`. Mesmos nomes de tabela e de coluna do Postgres, para
 * nao existir traducao mental entre as duas pontas.
 *
 * `user_id` fica de fora: a base local tem um usuario so, e quem conhece a sessao
 * autenticada e o destino remoto, que preenche a coluna ao enviar o payload.
 *
 * Tipo, origem e status ficam gravados como o texto do contrato, `water` e
 * `confirmed` por exemplo, em vez de ordinal de enum, porque e isso que o
 * Postgres guarda e porque as consultas de filtro ficam legiveis.
 */
@Entity(
  tableName = "events",
  indices = [
    // Unico sem clausula where, diferente do Postgres, porque no SQLite dois NULL
    // nao colidem num indice unico. O efeito pratico e o mesmo do indice parcial
    // de la: idempotencia para quem tem dedupe_key e nenhuma restricao para quem
    // nao tem.
    Index(value = ["dedupe_key"], unique = true),
    Index(value = ["occurred_at"]),
    Index(value = ["type", "occurred_at"]),
    Index(value = ["status"]),
  ],
)
data class EventEntity(
  @PrimaryKey @ColumnInfo(name = "id") val id: String,
  @ColumnInfo(name = "occurred_at") val occurredAt: Instant,
  @ColumnInfo(name = "type") val type: String,
  @ColumnInfo(name = "source") val source: String,
  @ColumnInfo(name = "title") val title: String?,
  @ColumnInfo(name = "amount_cents") val amountCents: Long?,
  @ColumnInfo(name = "quantity") val quantity: Double?,
  @ColumnInfo(name = "unit") val unit: String?,
  @ColumnInfo(name = "tags") val tags: List<String>,
  @ColumnInfo(name = "raw_text") val rawText: String?,
  @ColumnInfo(name = "confidence") val confidence: Double?,
  @ColumnInfo(name = "status") val status: String,
  @ColumnInfo(name = "external_id") val externalId: String?,
  @ColumnInfo(name = "dedupe_key") val dedupeKey: String?,
  @ColumnInfo(name = "metadata") val metadata: Map<String, String>,
  @ColumnInfo(name = "created_at") val createdAt: Instant,
  @ColumnInfo(name = "updated_at") val updatedAt: Instant,
)

fun EventEntity.toDomain(): Event = Event(
  id = id,
  occurredAt = occurredAt,
  type = EventType.fromWire(type),
  source = EventSource.fromWire(source),
  title = title,
  amountCents = amountCents,
  quantity = quantity,
  unit = unit,
  tags = tags,
  rawText = rawText,
  confidence = confidence,
  status = EventStatus.fromWire(status),
  externalId = externalId,
  dedupeKey = dedupeKey,
  metadata = metadata,
  createdAt = createdAt,
  updatedAt = updatedAt,
)

fun Event.toEntity(): EventEntity = EventEntity(
  id = id,
  occurredAt = occurredAt,
  type = type.wire,
  source = source.wire,
  title = title,
  amountCents = amountCents,
  quantity = quantity,
  unit = unit,
  tags = tags,
  rawText = rawText,
  confidence = confidence,
  status = status.wire,
  externalId = externalId,
  dedupeKey = dedupeKey,
  metadata = metadata,
  createdAt = createdAt,
  updatedAt = updatedAt,
)

/**
 * Payload que vai na fila. As chaves sao as colunas do Postgres e o tempo vai em
 * ISO-8601, nao em millis, porque o destino e `timestamptz` e nao um inteiro.
 */
@Serializable
internal data class EventPayload(
  val id: String,
  @SerialName("occurred_at") val occurredAt: String,
  val type: String,
  val source: String,
  val title: String? = null,
  @SerialName("amount_cents") val amountCents: Long? = null,
  val quantity: Double? = null,
  val unit: String? = null,
  val tags: List<String> = emptyList(),
  @SerialName("raw_text") val rawText: String? = null,
  val confidence: Double? = null,
  val status: String,
  @SerialName("external_id") val externalId: String? = null,
  @SerialName("dedupe_key") val dedupeKey: String? = null,
  val metadata: Map<String, String> = emptyMap(),
  @SerialName("created_at") val createdAt: String,
  @SerialName("updated_at") val updatedAt: String,
)

internal fun EventEntity.toSyncPayload(): String = dataJson.encodeToString(
  EventPayload(
    id = id,
    occurredAt = occurredAt.toString(),
    type = type,
    source = source,
    title = title,
    amountCents = amountCents,
    quantity = quantity,
    unit = unit,
    tags = tags,
    rawText = rawText,
    confidence = confidence,
    status = status,
    externalId = externalId,
    dedupeKey = dedupeKey,
    metadata = metadata,
    createdAt = createdAt.toString(),
    updatedAt = updatedAt.toString(),
  ),
)
