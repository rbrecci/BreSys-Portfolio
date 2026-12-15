package com.saker.bresys.core.remote

import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * O que esta classe tem que provar nao e "autentica": e que ela nao perde o refresh
 * token e nao transforma queda de rede em credencial apagada. Nenhum teste daqui toca
 * a rede, porque o transporte e injetado.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SupabaseSessionTest {

  private val agora = Instant.parse("2026-10-07T12:00:00Z")

  @Test
  fun `token ainda valido e devolvido sem renovar`() = runTest {
    val api = FakeAuthApi()
    val store = InMemorySessionStore(sessaoValida())
    val session = sessao(api, store)

    assertEquals("access-velho", session.accessToken())
    assertEquals(0, api.refreshes)
    assertEquals(0, api.signIns)
  }

  @Test
  fun `token dentro da margem de um minuto e renovado antes de vencer`() = runTest {
    // Vence em 30 segundos: ainda e valido pelo relogio, e nao serve, porque a
    // requisicao que ele vai assinar demora mais que isso em rede ruim.
    val api = FakeAuthApi()
    val store = InMemorySessionStore(sessaoValida(expiraEm = 30))
    val session = sessao(api, store)

    assertEquals("access-novo", session.accessToken())
    assertEquals(1, api.refreshes)
  }

  @Test
  fun `renovacao grava o refresh token rotacionado`() = runTest {
    // O Supabase rotaciona o refresh token a cada uso. Guardar so o access token
    // deixaria a renovacao seguinte com um refresh ja queimado.
    val api = FakeAuthApi()
    val store = InMemorySessionStore(sessaoValida(expiraEm = -10))
    val session = sessao(api, store)

    session.accessToken()

    assertEquals("refresh-novo", store.read()?.refreshToken)
    assertEquals("access-novo", store.read()?.accessToken)
    assertEquals(agora.plusSeconds(3600), store.read()?.expiresAt)
  }

  @Test
  fun `refresh recusado cai no login por senha`() = runTest {
    val api = FakeAuthApi(refreshResult = AuthResult.Rejected(400, "invalid_grant"))
    val store = InMemorySessionStore(sessaoValida(expiraEm = -10))
    val session = sessao(api, store)

    assertEquals("access-novo", session.accessToken())
    assertEquals(1, api.refreshes)
    assertEquals(1, api.signIns)
  }

  @Test
  fun `sem sessao guardada entra direto pelo login por senha`() = runTest {
    val api = FakeAuthApi()
    val store = InMemorySessionStore(null)
    val session = sessao(api, store)

    assertEquals("access-novo", session.accessToken())
    assertEquals(0, api.refreshes)
    assertEquals(1, api.signIns)
  }

  @Test
  fun `credencial vazia devolve nulo sem tocar a rede`() = runTest {
    val api = FakeAuthApi()
    val session = sessao(api, InMemorySessionStore(null), credenciais = credenciaisVazias())

    assertNull(session.accessToken())
    assertFalse(session.isConfigured)
    assertEquals(0, api.signIns)
    assertEquals(0, api.refreshes)
  }

  @Test
  fun `queda de rede devolve nulo e preserva a sessao guardada`() = runTest {
    // O refresh token e o que permite voltar sem senha. Apagar a sessao numa falha de
    // rede trocaria uma indisponibilidade de minutos por um login a mais.
    val api = FakeAuthApi(refreshResult = AuthResult.Unavailable(java.io.IOException("sem rede")))
    val store = InMemorySessionStore(sessaoValida(expiraEm = -10))
    val session = sessao(api, store)

    assertNull(session.accessToken())
    assertEquals("refresh-velho", store.read()?.refreshToken)
  }

  @Test
  fun `login recusado apaga a sessao guardada`() = runTest {
    // Aqui e diferente da queda de rede: o servidor respondeu, e a resposta e que a
    // credencial nao vale. Manter token velho so faria o proximo ciclo repetir tudo.
    val api =
      FakeAuthApi(
        refreshResult = AuthResult.Rejected(400, "invalid_grant"),
        signInResult = AuthResult.Rejected(400, "invalid_credentials"),
      )
    val store = InMemorySessionStore(sessaoValida(expiraEm = -10))
    val session = sessao(api, store)

    assertNull(session.accessToken())
    assertNull(store.read())
  }

  @Test
  fun `login recusado deixa o motivo legivel para a tela de diagnostico`() = runTest {
    val api = FakeAuthApi(signInResult = AuthResult.Rejected(400, "invalid_credentials"))
    val session = sessao(api, InMemorySessionStore(null))

    assertNull(session.accessToken())
    val motivo = session.lastFailure
    assertTrue(motivo.toString(), motivo!!.contains("400"))
    assertTrue(motivo.toString(), motivo.contains("invalid_credentials"))
  }

  @Test
  fun `queda de rede deixa o motivo e e diferente de credencial recusada`() = runTest {
    val api = FakeAuthApi(signInResult = AuthResult.Unavailable(java.io.IOException("sem rede")))
    val session = sessao(api, InMemorySessionStore(null))

    assertNull(session.accessToken())
    val motivo = session.lastFailure
    assertTrue(motivo.toString(), motivo!!.contains("sem rede"))
    assertFalse(motivo.toString(), motivo.contains("recusad"))
  }

  @Test
  fun `login que da certo limpa o motivo anterior`() = runTest {
    val api = FakeAuthApi(signInResult = AuthResult.Rejected(400, "invalid_credentials"))
    val session = sessao(api, InMemorySessionStore(null))
    session.accessToken()

    api.signInResult = FakeAuthApi.granted()
    assertEquals("access-novo", session.accessToken())
    assertNull(session.lastFailure)
  }

  @Test
  fun `duas chamadas simultaneas renovam uma vez so`() = runTest {
    // Sem a guarda, o segundo refresh usaria o token que o primeiro acabou de queimar,
    // e a sessao morreria exatamente quando o app tem trabalho para fazer.
    val portao = CompletableDeferred<Unit>()
    val api = FakeAuthApi(portao = portao)
    val store = InMemorySessionStore(sessaoValida(expiraEm = -10))
    val session = sessao(api, store)

    val primeira = launch { session.accessToken() }
    val segunda = launch { session.accessToken() }
    // Deixar as duas chegarem ate onde elas param antes de abrir o portao. Sem este
    // avanco, a primeira ja encontraria o portao aberto, correria inteira sozinha e a
    // segunda acharia a sessao renovada por releitura: o teste passaria sem Mutex
    // nenhum e nao estaria provando a exclusao.
    advanceUntilIdle()
    portao.complete(Unit)
    primeira.join()
    segunda.join()

    assertEquals(1, api.refreshes)
  }

  @Test
  fun `forceRenew renova mesmo com token dentro da validade`() = runTest {
    // Caminho do 401: o servidor disse que o token nao vale, e a validade pelo relogio
    // nao vale mais que a resposta dele.
    val api = FakeAuthApi()
    val store = InMemorySessionStore(sessaoValida())
    val session = sessao(api, store)

    assertEquals("access-novo", session.forceRenew())
    assertEquals(1, api.refreshes)
  }

  @Test
  fun `userId vem da sessao e e o que a RLS vai comparar`() = runTest {
    val session = sessao(FakeAuthApi(), InMemorySessionStore(sessaoValida()))

    assertEquals("966d9302-dc43-47c3-89ff-a3b94b9195b6", session.userId())
  }

  @Test
  fun `isConfigured exige url chave e credencial`() {
    assertTrue(credenciais().isComplete)
    assertFalse(credenciais(url = "").isComplete)
    assertFalse(credenciais(anonKey = "").isComplete)
    assertFalse(credenciais(email = "").isComplete)
    assertFalse(credenciais(password = "").isComplete)
  }

  private fun sessao(
    api: FakeAuthApi,
    store: InMemorySessionStore,
    credenciais: SupabaseCredentials = credenciais(),
  ) = SupabaseSession(credenciais, api, store, Clock.fixed(agora, ZoneId.of("UTC")))

  private fun credenciais(
    url: String = "https://api.example.com",
    anonKey: String = "anon-123",
    email: String = "saker@example.com",
    password: String = "senha-dedicada",
  ) = SupabaseCredentials(url, anonKey, email, password)

  private fun credenciaisVazias() = credenciais(anonKey = "", email = "", password = "")

  private fun sessaoValida(expiraEm: Long = 3600) =
    StoredSession(
      accessToken = "access-velho",
      refreshToken = "refresh-velho",
      expiresAt = agora.plusSeconds(expiraEm),
      userId = "966d9302-dc43-47c3-89ff-a3b94b9195b6",
    )
}

private class InMemorySessionStore(inicial: StoredSession?) : SessionStore {
  private var atual: StoredSession? = inicial

  override suspend fun read(): StoredSession? = atual

  override suspend fun write(session: StoredSession) {
    atual = session
  }

  override suspend fun clear() {
    atual = null
  }
}

/**
 * Transporte de mentira. O `portao` existe para segurar a renovacao aberta e provar
 * que a segunda chamada espera em vez de disparar a sua.
 */
private class FakeAuthApi(
  var signInResult: AuthResult = granted(),
  private val refreshResult: AuthResult = granted(),
  private val portao: CompletableDeferred<Unit>? = null,
) : AuthApi {

  var signIns: Int = 0
    private set

  var refreshes: Int = 0
    private set

  override suspend fun signIn(email: String, password: String): AuthResult {
    signIns++
    return signInResult
  }

  override suspend fun refresh(refreshToken: String): AuthResult {
    refreshes++
    portao?.await()
    return refreshResult
  }

  companion object {
    fun granted() =
      AuthResult.Granted(
        accessToken = "access-novo",
        refreshToken = "refresh-novo",
        expiresInSeconds = 3600,
        userId = "966d9302-dc43-47c3-89ff-a3b94b9195b6",
      )
  }
}
