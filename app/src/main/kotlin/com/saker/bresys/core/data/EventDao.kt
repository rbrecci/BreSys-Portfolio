package com.saker.bresys.core.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow
import java.time.Instant

/** Horario e `metadata` de um evento, para filtrar por `reminder_id` em Kotlin. */
data class OccurrenceRow(
  @ColumnInfo(name = "occurred_at") val occurredAt: Instant,
  @ColumnInfo(name = "metadata") val metadata: Map<String, String>,
)

/** Uma linha so com a coluna `tags`, para o conversor de lista ser aplicado por linha. */
data class TagsRow(@ColumnInfo(name = "tags") val tags: List<String>)

@Dao
interface EventDao {
  /**
   * `IGNORE` em vez de `REPLACE` porque colisao de `dedupe_key` significa que o
   * evento ja esta registrado, e substituir apagaria o id que outras tabelas
   * podem estar apontando. Retorna -1 quando nada foi escrito.
   */
  @Insert(onConflict = OnConflictStrategy.IGNORE)
  suspend fun insertIgnoring(entity: EventEntity): Long

  @Query("select * from events where dedupe_key = :dedupeKey limit 1")
  suspend fun byDedupeKey(dedupeKey: String): EventEntity?

  @Query("select * from events where id = :id limit 1")
  suspend fun byId(id: String): EventEntity?

  @Update
  suspend fun update(entity: EventEntity)

  @Query("update events set status = :status, updated_at = :updatedAt where id = :id")
  suspend fun setStatus(id: String, status: String, updatedAt: Instant)

  @Query("delete from events where id = :id")
  suspend fun delete(id: String)

  /**
   * Conjunto vazio no filtro significa eixo livre, e e isso que os tres
   * parametros `ignore` fazem: desligam a clausula em vez de montar consulta
   * diferente para cada combinacao.
   *
   * `like` no SQLite ja ignora caixa em ASCII. Palavra com acento continua
   * sensivel a caixa, porque a base nao tem ICU e carregar ICU por causa de uma
   * busca de timeline nao se paga.
   */
  @Query(
    """
    select * from events
    where (:ignoreTypes or type in (:types))
      and (:ignoreSources or source in (:sources))
      and (:ignoreStatuses or status in (:statuses))
      and (:from is null or occurred_at >= :from)
      and (:to is null or occurred_at <= :to)
      and (:queryLike is null or title like :queryLike or raw_text like :queryLike)
      and (:tagLike is null or tags like :tagLike)
    order by occurred_at desc
    limit :limit
    """,
  )
  fun observeTimeline(
    ignoreTypes: Boolean,
    types: List<String>,
    ignoreSources: Boolean,
    sources: List<String>,
    ignoreStatuses: Boolean,
    statuses: List<String>,
    from: Instant?,
    to: Instant?,
    queryLike: String?,
    tagLike: String?,
    limit: Int,
  ): Flow<List<EventEntity>>

  @Query(
    "select * from events where occurred_at >= :from and occurred_at < :to " +
      "order by occurred_at desc",
  )
  fun observeRange(from: Instant, to: Instant): Flow<List<EventEntity>>

  @Query(
    "select coalesce(sum(quantity), 0) from events " +
      "where type = :type and status = 'confirmed' " +
      "and occurred_at >= :from and occurred_at < :to",
  )
  fun observeTotal(type: String, from: Instant, to: Instant): Flow<Double>

  @Query(
    "select occurred_at from events where type = :type and status = 'confirmed' " +
      "order by occurred_at desc limit 1",
  )
  suspend fun lastOccurrenceAt(type: String): Instant?

  /**
   * Mais recente primeiro. O `reminder_id` mora dentro de `metadata`, que e texto JSON, e
   * o `json_extract` depende do SQLite do aparelho ter JSON1, entao o filtro fica em Kotlin.
   */
  @Query(
    "select occurred_at, metadata from events where type = :type and status = 'confirmed' " +
      "order by occurred_at desc",
  )
  suspend fun occurrencesOf(type: String): List<OccurrenceRow>

  @Query("select tags from events where tags <> '[]'")
  fun observeTagRows(): Flow<List<TagsRow>>
}
