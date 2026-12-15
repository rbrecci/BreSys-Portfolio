package com.saker.bresys.core.remote

import java.time.Clock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Configuracao que vem do `BuildConfig`, preenchida pelo `local.properties`.
 *
 * Chave faltando nao e erro: o projeto compila em maquina limpa e a sincronizacao
 * simplesmente nasce desligada. Quem le `isComplete` e quem decide isso.
 */
data class SupabaseCredentials(
  val url: String,
  val anonKey: String,
  val email: String,
  val password: String,
) {
  val isComplete: Boolean
    get() =
      url.isNotBlank() && anonKey.isNotBlank() && email.isNotBlank() && password.isNotBlank()
}

/**
 * Resposta do servidor de autenticacao, ja traduzida em decisao.
 *
 * A separacao entre `Rejected` e `Unavailable` e o ponto do tipo: recusa e resposta do
 * servidor e significa que a credencial atual nao serve, enquanto indisponibilidade nao
 * diz nada sobre ela. Tratar as duas igual faria queda de rede apagar a sessao.
 */
sealed interface AuthResult {
  data class Granted(
    val accessToken: String,
    val refreshToken: String,
    val expiresInSeconds: Long,
    val userId: String,
  ) : AuthResult

  data class Rejected(val status: Int, val body: String?) : AuthResult

  data class Unavailable(val cause: Throwable) : AuthResult
}

/** Transporte do `/auth/v1`. A implementacao sobre HTTP entra com o cliente do PostgREST. */
interface AuthApi {
  suspend fun signIn(email: String, password: String): AuthResult

  suspend fun refresh(refreshToken: String): AuthResult
}

/**
 * Dona da sessao autenticada. Sem tela de login (D33), a credencial vem do build e o
 * primeiro acesso troca ela por um par de tokens que sobrevive a reinicio.
 *
 * As duas regras que o resto do app depende:
 *
 * 1. O refresh token rotaciona a cada uso no Supabase, entao gravar o par novo faz parte
 *    da mesma operacao de renovar. Guardar so o access token deixaria a renovacao
 *    seguinte com um refresh ja queimado.
 * 2. Renovacao acontece uma de cada vez. Duas corrotinas renovando em paralelo usariam o
 *    mesmo refresh token, e a segunda chamada derrubaria a sessao que a primeira acabou
 *    de criar.
 */
class SupabaseSession(
  val credentials: SupabaseCredentials,
  private val api: AuthApi,
  private val store: SessionStore,
  private val clock: Clock,
) {

  private val mutex = Mutex()

  /**
   * Por que a ultima tentativa de obter token falhou, ou nulo se deu certo. Sem isso o
   * nulo de `accessToken` mistura credencial recusada com rede fora do ar, e quem le a
   * tela de diagnostico nao sabe se o conserto e a senha ou o sinal.
   */
  @Volatile
  var lastFailure: String? = null
    private set

  @Volatile
  var credentialsRejected: Boolean = false
    private set

  val isConfigured: Boolean
    get() = credentials.isComplete

  /**
   * Token pronto para assinar uma requisicao, renovando quando for preciso. Devolve nulo
   * quando nao da para ter um agora: credencial ausente, servidor fora do ar ou credencial
   * recusada. Nulo aqui significa "nao sincroniza neste ciclo", nunca "desista".
   */
  suspend fun accessToken(): String? {
    if (!isConfigured) return null
    val current = store.read()
    if (current != null && !isExpiring(current)) return current.accessToken

    return mutex.withLock {
      // Reler dentro do lock: quem ficou esperando pode estar esperando justamente a
      // renovacao que ja aconteceu, e renovar de novo queimaria o token recem gravado.
      val fresh = store.read()
      if (fresh != null && !isExpiring(fresh)) fresh.accessToken else renew(fresh)
    }
  }

  /**
   * Renova sem olhar a validade. Existe para o caminho do 401: quando o servidor recusa o
   * token, a opiniao dele vale mais que o relogio do aparelho, que pode estar atrasado.
   */
  suspend fun forceRenew(): String? {
    if (!isConfigured) return null
    return mutex.withLock { renew(store.read()) }
  }

  /** Dono das linhas que vao subir. Nulo enquanto nao houver sessao. */
  suspend fun userId(): String? = store.read()?.userId

  private suspend fun renew(stored: StoredSession?): String? {
    if (stored != null) {
      when (val result = api.refresh(stored.refreshToken)) {
        is AuthResult.Granted -> return persist(result)
        // Sem rede nao se conclui nada sobre a credencial, e o refresh token guardado e o
        // que permite voltar sem senha depois.
        is AuthResult.Unavailable -> {
          lastFailure = unavailable(result)
          return null
        }
        // Refresh queimado ou vencido. A senha ainda pode valer, entao vale tentar.
        is AuthResult.Rejected -> Unit
      }
    }

    return when (val result = api.signIn(credentials.email, credentials.password)) {
      is AuthResult.Granted -> persist(result)
      is AuthResult.Unavailable -> {
        credentialsRejected = false
        lastFailure = unavailable(result)
        null
      }
      is AuthResult.Rejected -> {
        credentialsRejected = true
        lastFailure = "Login recusado pelo servidor (HTTP ${result.status}): ${result.body.orEmpty()}"
        store.clear()
        null
      }
    }
  }

  private fun unavailable(result: AuthResult.Unavailable): String =
    "Sem rede para entrar: ${result.cause.message ?: result.cause::class.java.simpleName}"

  private suspend fun persist(granted: AuthResult.Granted): String {
    credentialsRejected = false
    lastFailure = null
    store.write(
      StoredSession(
        accessToken = granted.accessToken,
        refreshToken = granted.refreshToken,
        expiresAt = clock.instant().plusSeconds(granted.expiresInSeconds),
        userId = granted.userId,
      )
    )
    return granted.accessToken
  }

  /**
   * Margem de um minuto porque o token precisa valer ate o fim da requisicao que ele
   * assina, nao ate o momento em que foi lido. Em rede ruim um lote demora mais que os
   * segundos que sobraram.
   */
  private fun isExpiring(session: StoredSession): Boolean =
    !session.expiresAt.isAfter(clock.instant().plusSeconds(EXPIRY_MARGIN_SECONDS))

  private companion object {
    const val EXPIRY_MARGIN_SECONDS = 60L
  }
}
