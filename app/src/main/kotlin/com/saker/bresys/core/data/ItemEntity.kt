package com.saker.bresys.core.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate

/**
 * Espelho local de `items`, com os mesmos nomes do Postgres. `user_id` fica de fora
 * pelo mesmo motivo de `events`: quem conhece a sessao e o destino remoto.
 *
 * `data` e `Map<String, String>` como `events.metadata`, e a tipagem de cada campo
 * fica com quem le o tipo de item. `due_on` vai em TEXT ISO porque e dia de calendario,
 * sem fuso.
 */
@Entity(
  tableName = "items",
  indices = [Index(value = ["kind"])],
)
data class ItemEntity(
  @PrimaryKey @ColumnInfo(name = "id") val id: String,
  @ColumnInfo(name = "kind") val kind: String,
  @ColumnInfo(name = "title") val title: String,
  @ColumnInfo(name = "data") val data: Map<String, String>,
  @ColumnInfo(name = "due_on") val dueOn: LocalDate?,
  @ColumnInfo(name = "repeat") val repeat: String,
  @ColumnInfo(name = "repeat_every") val repeatEvery: Int?,
  @ColumnInfo(name = "notify_days_before") val notifyDaysBefore: Int?,
  @ColumnInfo(name = "project_slug") val projectSlug: String?,
  @ColumnInfo(name = "archived_at") val archivedAt: Instant?,
  @ColumnInfo(name = "created_at") val createdAt: Instant,
  @ColumnInfo(name = "updated_at") val updatedAt: Instant,
)

fun ItemEntity.toDomain(): Item = Item(
  id = id,
  kind = kind,
  title = title,
  data = data,
  dueOn = dueOn,
  repeat = ItemRepeat.fromWire(repeat),
  repeatEvery = repeatEvery,
  notifyDaysBefore = notifyDaysBefore,
  projectSlug = projectSlug,
  archivedAt = archivedAt,
  createdAt = createdAt,
)

fun Item.toEntity(createdAt: Instant, updatedAt: Instant): ItemEntity = ItemEntity(
  id = id,
  kind = kind,
  title = title,
  data = data,
  dueOn = dueOn,
  repeat = repeat.wire,
  repeatEvery = repeatEvery,
  notifyDaysBefore = notifyDaysBefore,
  projectSlug = projectSlug,
  archivedAt = archivedAt,
  createdAt = createdAt,
  updatedAt = updatedAt,
)

/**
 * Payload da fila. Sem `updated_at`, porque o trigger do Postgres carimba. As
 * colunas anulaveis viajam como nulo em vez de sumir, porque campo omitido no
 * PostgREST e campo nao enviado: sem isso desarquivar ou limpar a data nunca
 * chegaria ao servidor.
 */
@Serializable
internal data class ItemPayload(
  val id: String,
  val kind: String,
  val title: String,
  val data: Map<String, String>,
  @SerialName("due_on") val dueOn: String?,
  val repeat: String,
  @SerialName("repeat_every") val repeatEvery: Int?,
  @SerialName("notify_days_before") val notifyDaysBefore: Int?,
  @SerialName("project_slug") val projectSlug: String?,
  @SerialName("archived_at") val archivedAt: String?,
  @SerialName("created_at") val createdAt: String,
)

internal fun ItemEntity.toSyncPayload(): String = dataJson.encodeToString(
  ItemPayload(
    id = id,
    kind = kind,
    title = title,
    data = data,
    dueOn = dueOn?.toString(),
    repeat = repeat,
    repeatEvery = repeatEvery,
    notifyDaysBefore = notifyDaysBefore,
    projectSlug = projectSlug,
    archivedAt = archivedAt?.toString(),
    createdAt = createdAt.toString(),
  ),
)
