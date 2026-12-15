package com.saker.bresys.core.remote

import java.io.IOException

/**
 * Resposta do PostgREST ja traduzida em decisao, para o sink nao ficar olhando numero de
 * HTTP. As quatro variantes existem porque cada uma leva a fila para um lugar diferente:
 * aceite sai da fila, sessao pede renovacao e segunda tentativa, recusa de conteudo vira
 * conflito e indisponibilidade encerra o ciclo sem marcar nada.
 */
sealed interface RemoteResult {
  data object Accepted : RemoteResult

  data object Unauthorized : RemoteResult

  data class Rejected(val status: Int, val body: String?) : RemoteResult

  data class Unavailable(val cause: Throwable) : RemoteResult
}

sealed interface SelectResult {
  data class Success(val body: String) : SelectResult

  data object Unauthorized : SelectResult

  data class Rejected(val status: Int, val body: String?) : SelectResult

  data class Unavailable(val cause: Throwable) : SelectResult
}

/**
 * Traducao de status em decisao.
 *
 * As duas fronteiras que importam: `401` e sessao e nunca conteudo, porque token vencido
 * nao diz nada sobre a linha; e `5xx` e indisponibilidade e nunca recusa, porque
 * manutencao do Supabase nao pode fazer o app descartar dado.
 *
 * O `403` e o caso que enganou: o PostgREST o usa para a politica de linha recusando
 * (`42501`), e a politica de `reminder_logs` olha o `event_id` da propria linha, entao esse
 * 403 diz exatamente qual linha esta errada. Como sessao, ele encerrava o ciclo inteiro e
 * uma referencia solta travava todas as outras. Um 403 sem esse codigo segue como sessao.
 */
internal fun remoteResultFor(status: Int, body: String?): RemoteResult =
  when {
    status in 200..299 -> RemoteResult.Accepted
    status == 403 && body.orEmpty().contains("42501") -> RemoteResult.Rejected(status, body)
    status == 401 || status == 403 -> RemoteResult.Unauthorized
    status in 400..499 -> RemoteResult.Rejected(status, body)
    else -> RemoteResult.Unavailable(IOException("HTTP $status: ${body.orEmpty().take(200)}"))
  }

/**
 * Transporte do `/rest/v1`. O token chega por parametro, e nao por campo, para o cliente
 * continuar sem estado: quem sabe renovar sessao e a `SupabaseSession`, e passar o token
 * na chamada evita o cliente depender dela e fechar um ciclo entre os dois.
 */
interface PostgrestClient {
  /**
   * Insere ou atualiza um lote inteiro de uma tabela so. O `body` e um array JSON pronto,
   * e o conflito e resolvido pela chave primaria, porque o id e UUID gerado no aparelho e
   * igual nos dois lados.
   */
  suspend fun upsert(table: String, body: String, accessToken: String): RemoteResult

  suspend fun delete(table: String, id: String, accessToken: String): RemoteResult

  suspend fun patchTransactionCategory(id: String, userId: String, body: String, accessToken: String): RemoteResult

  suspend fun select(table: String, query: String, accessToken: String): SelectResult
}

class SupabaseRemoteReader(
  private val session: SupabaseSession,
  private val client: PostgrestClient,
) {
  suspend fun select(table: String, query: String): SelectResult {
    val token =
      session.accessToken()
        ?: return SelectResult.Unavailable(
          IllegalStateException(session.lastFailure ?: "Sem sessao autenticada"),
        )
    val first = client.select(table, query, token)
    if (first !is SelectResult.Unauthorized) return first

    val renewed = session.forceRenew()
      ?: return if (session.credentialsRejected) {
        SelectResult.Unauthorized
      } else {
        // Renovação perdida para a rede não é sessão recusada: quem lê deve tentar de novo.
        SelectResult.Unavailable(IllegalStateException(session.lastFailure ?: "Sem sessao autenticada"))
      }
    return client.select(table, query, renewed)
  }
}
