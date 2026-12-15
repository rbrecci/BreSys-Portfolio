package com.saker.bresys.core.remote

import com.saker.bresys.core.data.ConflictedEntry
import com.saker.bresys.core.data.PushOutcome
import com.saker.bresys.core.data.RemoteSink
import com.saker.bresys.core.data.SyncEntry
import com.saker.bresys.core.data.SyncOperation
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * Sobe a fila local para o PostgREST.
 *
 * Tres coisas acontecem aqui e em nenhum outro lugar:
 *
 * 1. **Carimbo do `user_id`.** O Room nao guarda dono, porque local tem um usuario so, e
 *    o Postgres exige a coluna e compara com `auth.uid()` na politica de RLS. Carimbar
 *    aqui, e nao nos montadores de payload, mantem o formato gravado na fila estavel e
 *    testado pelo `SyncPayloadTest`.
 * 2. **Ordem entre tabelas.** A fila e FIFO, e agrupar por tabela destroi essa ordem.
 *    `reminder_logs` tem chave estrangeira para `reminders` e para `events`, entao a
 *    ordem volta imposta: pai antes de filho na subida, filho antes de pai na remocao.
 * 3. **Colapso por linha.** Gravar e editar o mesmo evento antes do ciclo gera duas
 *    entradas com o mesmo id, e o Postgres recusa um array com id repetido em upsert
 *    ("ON CONFLICT DO UPDATE command cannot affect row a second time"). Vale a ultima
 *    versao, e as entradas superadas saem da fila junto, porque elas nao se perderam: o
 *    payload mais novo ja carrega a linha inteira.
 */
class SupabaseRemoteSink(
  private val session: SupabaseSession,
  private val client: PostgrestClient,
) : RemoteSink {

  override val isConfigured: Boolean
    get() = session.isConfigured

  override suspend fun push(entries: List<SyncEntry>): PushOutcome {
    if (entries.isEmpty()) return PushOutcome()

    val (unsupported, supported) = entries.partition {
      it.entity !in UPSERT_ORDER || (it.entity == "transactions" && it.operation != SyncOperation.UPDATE)
    }
    val conflicts = unsupported.map {
      ConflictedEntry(it.id, "Entidade ou operação sem suporte: ${it.entity}/${it.operation}")
    }
    if (supported.isEmpty()) return PushOutcome(conflicted = conflicts)

    val token =
      session.accessToken()
        ?: return PushOutcome(
          conflicted = conflicts,
          stoppedBy = IllegalStateException(session.lastFailure ?: "Sem sessao autenticada"),
        )
    val userId =
      session.userId()
        ?: return PushOutcome(conflicted = conflicts, stoppedBy = IllegalStateException("Sessao sem dono"))

    val state = CycleState(token)
    state.conflicted += conflicts
    val (removals, writes) = supported.partition { it.operation == SyncOperation.DELETE }

    for (table in UPSERT_ORDER) {
      val group = writes.filter { it.entity == table }
      if (group.isEmpty()) continue
      if (table == "transactions") patchCategories(group, userId, state)
      else upsertGroup(table, group, userId, state)
      if (state.stoppedBy != null) return state.toOutcome()
    }

    for (table in UPSERT_ORDER.reversed()) {
      val group = removals.filter { it.entity == table }
      for (entry in group) {
        deleteOne(table, entry, state)
        if (state.stoppedBy != null) return state.toOutcome()
      }
    }

    return state.toOutcome()
  }

  private suspend fun patchCategories(group: List<SyncEntry>, userId: String, state: CycleState) {
    for (versions in group.groupBy { it.entityId }.values) {
      val latest = versions.last()
      when (val result = send(state) { token ->
        client.patchTransactionCategory(latest.entityId, userId, latest.payload, token)
      }) {
        RemoteResult.Accepted -> state.accepted += versions.map { it.id }
        is RemoteResult.Rejected -> versions.forEach {
          state.conflicted += ConflictedEntry(it.id, "${result.status}: ${result.body.orEmpty()}")
        }
        is RemoteResult.Unavailable -> state.stoppedBy = result.cause
        RemoteResult.Unauthorized -> state.stoppedBy = SESSION_REFUSED
      }
      if (state.stoppedBy != null) return
    }
  }

  private suspend fun upsertGroup(
    table: String,
    group: List<SyncEntry>,
    userId: String,
    state: CycleState,
  ) {
    // A ultima entrada de cada linha vence, e as anteriores viajam junto como aceitas.
    val latest = LinkedHashMap<String, SyncEntry>()
    val superseded = LinkedHashMap<String, MutableList<Long>>()
    group.forEach { entry ->
      latest.put(entry.entityId, entry)?.let { anterior ->
        superseded.getOrPut(entry.entityId) { mutableListOf() } += anterior.id
      }
    }

    val body = encodeBatch(latest.values.map { stamp(it.payload, userId) })
    when (val result = sendUpsert(table, body, state)) {
      is RemoteResult.Accepted ->
        latest.values.forEach { entry ->
          state.accepted += entry.id
          state.accepted += superseded[entry.entityId].orEmpty()
        }
      // Lote recusado nao diz qual linha e a culpada, entao ele e refeito entrada por
      // entrada: o preco e uma chamada por linha, e so quando algo ja deu errado.
      is RemoteResult.Rejected ->
        latest.values.forEach { entry ->
          if (state.stoppedBy != null) return@forEach
          val single = encodeBatch(listOf(stamp(entry.payload, userId)))
          when (val individual = sendUpsert(table, single, state)) {
            is RemoteResult.Accepted -> {
              state.accepted += entry.id
              state.accepted += superseded[entry.entityId].orEmpty()
            }
            // As versoes antigas da mesma linha seguem a recusada: sozinhas elas voltariam
            // como "ultima versao" no ciclo seguinte e o ciclo nunca fecharia por inteiro.
            is RemoteResult.Rejected -> {
              val reason = "${individual.status}: ${individual.body.orEmpty()}"
              state.conflicted += ConflictedEntry(entry.id, reason)
              superseded[entry.entityId].orEmpty().forEach { state.conflicted += ConflictedEntry(it, reason) }
            }
            is RemoteResult.Unavailable -> state.stoppedBy = individual.cause
            RemoteResult.Unauthorized -> state.stoppedBy = SESSION_REFUSED
          }
        }
      is RemoteResult.Unavailable -> state.stoppedBy = result.cause
      RemoteResult.Unauthorized -> state.stoppedBy = SESSION_REFUSED
    }
  }

  private suspend fun deleteOne(table: String, entry: SyncEntry, state: CycleState) {
    when (val result = send(state) { token -> client.delete(table, entry.entityId, token) }) {
      is RemoteResult.Accepted -> state.accepted += entry.id
      is RemoteResult.Rejected ->
        state.conflicted += ConflictedEntry(entry.id, "${result.status}: ${result.body.orEmpty()}")
      is RemoteResult.Unavailable -> state.stoppedBy = result.cause
      RemoteResult.Unauthorized -> state.stoppedBy = SESSION_REFUSED
    }
  }

  private suspend fun sendUpsert(table: String, body: String, state: CycleState): RemoteResult =
    send(state) { token -> client.upsert(table, body, token) }

  /**
   * Faz a chamada e, se o servidor recusar a sessao, renova uma vez e repete. Uma vez so:
   * a opiniao do servidor sobre o token vale mais que o relogio do aparelho, mas insistir
   * depois de um token recem emitido seria laco.
   */
  private suspend fun send(
    state: CycleState,
    call: suspend (String) -> RemoteResult,
  ): RemoteResult {
    val first = call(state.token)
    if (first !is RemoteResult.Unauthorized) return first
    val renewed = session.forceRenew() ?: return RemoteResult.Unauthorized
    state.token = renewed
    return call(renewed)
  }

  /** Acrescenta o dono ao objeto ja serializado, sem reabrir o montador de payload. */
  private fun stamp(payload: String, userId: String): JsonObject {
    val original = json.parseToJsonElement(payload).jsonObject
    return JsonObject(original + ("user_id" to JsonPrimitive(userId)))
  }

  private fun encodeBatch(rows: List<JsonObject>): String = json.encodeToString(JsonArray(rows))

  private class CycleState(var token: String) {
    val accepted = mutableListOf<Long>()
    val conflicted = mutableListOf<ConflictedEntry>()
    var stoppedBy: Throwable? = null

    fun toOutcome() = PushOutcome(accepted.toList(), conflicted.toList(), stoppedBy)
  }

  private companion object {
    /** Pai antes de filho. A remocao percorre esta mesma lista ao contrario. */
    val UPSERT_ORDER = listOf("reminders", "events", "reminder_logs", "transactions", "rules", "items")

    val SESSION_REFUSED = IllegalStateException("Sessao recusada pelo servidor")

    val json = Json { encodeDefaults = true }
  }
}
