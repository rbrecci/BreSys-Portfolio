package com.saker.bresys.core.remote

import com.saker.bresys.core.data.SyncEntry
import com.saker.bresys.core.data.SyncOperation
import com.saker.bresys.core.data.SyncState
import java.io.IOException
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.junit.Assert.assertSame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * O sink nao tem logica de negocio: o que ele tem e ordem, agrupamento e carimbo, e e
 * exatamente isso que quebra em silencio. Um erro de ordem aparece como recusa de chave
 * estrangeira no aparelho do usuario, meses depois, e nao em desenvolvimento.
 */
class SupabaseRemoteSinkTest {

  private val agora = Instant.parse("2026-10-07T12:00:00Z")
  private val usuario = "966d9302-dc43-47c3-89ff-a3b94b9195b6"
  private val transactionId = "a3a7ec6b-158c-4729-83e1-069ce65559f8"
  private val categoryId = "817bb1ae-ae3b-46b7-aaf4-7a2cb79d548c"
  private val categoryBody =
    """{"category_id":"$categoryId","category_source":"manual","essential":true}"""

  @Test
  fun `lote vazio nao toca a rede`() = runTest {
    val client = FakePostgrestClient()
    val outcome = sink(client).push(emptyList())

    assertEquals(emptyList<Long>(), outcome.accepted)
    assertEquals(0, client.chamadas.size)
  }

  @Test
  fun `select envia GET com query e cabecalhos e devolve o JSON`() = runTest {
    val request = CompletableFuture<String>()
    val server = mockHttpServer(200, "[{\"day\":\"2026-10-12\",\"count\":3}]", request)
    server.use {
      val api = OkHttpSupabaseApi(SupabaseCredentials("http://127.0.0.1:${server.localPort}", "anon-key", "", ""))

      val result = api.select("github_days", "select=day,count&order=day.asc", "user-token")
      val received = request.get()

      assertEquals(SelectResult.Success("[{\"day\":\"2026-10-12\",\"count\":3}]"), result)
      assertTrue(received, received.startsWith("GET /rest/v1/github_days?select=day,count&order=day.asc HTTP/1.1"))
      assertTrue(received, received.contains("apikey: anon-key"))
      assertTrue(received, received.contains("Authorization: Bearer user-token"))
    }
  }

  @Test
  fun `select renova sessao depois de 401 e repete com token novo`() = runTest {
    val client = FakePostgrestClient()
    client.selectUnauthorizedFirst = true

    val result = SupabaseRemoteReader(sessao(), client).select("github_days", "select=day,count")

    assertEquals(SelectResult.Success("[]"), result)
    assertEquals(listOf("access-velho", "access-novo"), client.selectCalls.map { it.token })
  }

  @Test
  fun `select traduz queda de rede em indisponibilidade`() = runTest {
    val api = OkHttpSupabaseApi(SupabaseCredentials("http://127.0.0.1:1", "anon-key", "", ""))

    val result = api.select("github_days", "select=day,count", "user-token")

    assertTrue(result is SelectResult.Unavailable)
  }

  @Test
  fun `PATCH aceita uma linha e envia filtros cabecalhos e somente tres campos`() = runTest {
    val request = CompletableFuture<String>()
    val server = mockHttpServer(200, """[{"id":"$transactionId"}]""", request)
    server.use {
      val api = OkHttpSupabaseApi(
        SupabaseCredentials("http://127.0.0.1:${server.localPort}", "anon-key", "", ""),
      )

      val result = api.patchTransactionCategory(transactionId, usuario, categoryBody, "user-token")
      val received = request.get(5, TimeUnit.SECONDS)
      val headers = received.substringBefore("\n\n").lines()
      val target = headers.first().split(' ')[1]
      val query = target.substringAfter('?').split('&').associate {
        it.substringBefore('=') to it.substringAfter('=')
      }

      assertEquals(RemoteResult.Accepted, result)
      assertTrue(received, headers.first().startsWith("PATCH /rest/v1/transactions?"))
      assertEquals(
        mapOf("id" to "eq.$transactionId", "user_id" to "eq.$usuario", "pending" to "is.false", "select" to "id"),
        query,
      )
      assertTrue(received, headers.any { it.equals("apikey: anon-key", ignoreCase = true) })
      assertTrue(received, headers.any { it.equals("Authorization: Bearer user-token", ignoreCase = true) })
      assertTrue(received, headers.any { it.equals("Prefer: return=representation", ignoreCase = true) })
      assertTrue(received, headers.any { it.startsWith("Content-Type: application/json", ignoreCase = true) })
      assertEquals(Json.parseToJsonElement(categoryBody), Json.parseToJsonElement(received.substringAfter("\n\n")))
      assertEquals(
        setOf("category_id", "category_source", "essential"),
        Json.parseToJsonElement(received.substringAfter("\n\n")).jsonObject.keys,
      )
    }
  }

  @Test
  fun `PATCH preserva essential false no corpo`() = runTest {
    val body = """{"category_id":"$categoryId","category_source":"manual","essential":false}"""
    val request = CompletableFuture<String>()
    val server = mockHttpServer(200, """[{"id":"$transactionId"}]""", request)
    server.use {
      val api = OkHttpSupabaseApi(
        SupabaseCredentials("http://127.0.0.1:${server.localPort}", "anon-key", "", ""),
      )

      val result = api.patchTransactionCategory(transactionId, usuario, body, "user-token")

      assertEquals(RemoteResult.Accepted, result)
      assertEquals(Json.parseToJsonElement(body), Json.parseToJsonElement(request.get(5, TimeUnit.SECONDS).substringAfter("\n\n")))
    }
  }

  @Test
  fun `PATCH com array vazio e recusa com motivo e nunca aceite`() = runTest {
    val result = patchResponse(200, "[]")

    assertTrue(result.toString(), result is RemoteResult.Rejected)
    assertTrue((result as RemoteResult.Rejected).body.orEmpty().isNotBlank())
  }

  @Test
  fun `PATCH com id diferente e indisponibilidade`() = runTest {
    val result = patchResponse(200, """[{"id":"5bdc67fb-2ff0-41d3-9ee0-fbce7001ffce"}]""")

    assertTrue(result.toString(), result is RemoteResult.Unavailable)
  }

  @Test
  fun `PATCH com JSON de resposta invalido e indisponibilidade`() = runTest {
    val result = patchResponse(200, "{invalido")

    assertTrue(result.toString(), result is RemoteResult.Unavailable)
  }

  @Test
  fun `PATCH com corpo inesperado ou mais de uma linha e indisponibilidade`() = runTest {
    val bodies = listOf(
      "",
      "null",
      """{"id":"$transactionId"}""",
      "[{}]",
      "[{\"id\":null}]",
      "[\"$transactionId\"]",
      """[{"id":"$transactionId"},{"id":"$transactionId"}]""",
      """[{"id":"$transactionId"},{"id":"5bdc67fb-2ff0-41d3-9ee0-fbce7001ffce"}]""",
    )
    for (body in bodies) {
      val result = patchResponse(200, body)

      assertTrue("body=$body result=$result", result is RemoteResult.Unavailable)
    }
  }

  @Test
  fun `PATCH com 204 sem representacao nao e aceite`() = runTest {
    val result = patchResponse(204, "")

    assertTrue(result.toString(), result is RemoteResult.Unavailable)
  }

  @Test
  fun `PATCH com 401 devolve sessao recusada`() = runTest {
    assertEquals(RemoteResult.Unauthorized, patchResponse(401, "token expirado"))
  }

  @Test
  fun `PATCH com 403 e 42501 devolve recusa da linha`() = runTest {
    val body = """{"code":"42501","message":"new row violates row-level security policy"}"""

    assertEquals(RemoteResult.Rejected(403, body), patchResponse(403, body))
  }

  @Test
  fun `PATCH com 403 sem 42501 continua sendo sessao`() = runTest {
    assertEquals(RemoteResult.Unauthorized, patchResponse(403, "sem permissao de sessao"))
  }

  @Test
  fun `PATCH com 400 preserva status e motivo como recusa`() = runTest {
    val body = """{"code":"23503","message":"categoria inexistente"}"""

    assertEquals(RemoteResult.Rejected(400, body), patchResponse(400, body))
  }

  @Test
  fun `PATCH com 500 e indisponibilidade`() = runTest {
    val result = patchResponse(500, "servidor indisponivel")

    assertTrue(result.toString(), result is RemoteResult.Unavailable)
    assertTrue((result as RemoteResult.Unavailable).cause is IOException)
  }

  @Test
  fun `PATCH traduz IOException em indisponibilidade sem perder a causa`() = runTest {
    val failure = IOException("rede interrompida")
    val client = OkHttpClient.Builder().addInterceptor { throw failure }.build()
    val api = OkHttpSupabaseApi(SupabaseCredentials("http://127.0.0.1:1", "anon-key", "", ""), client)

    val result = api.patchTransactionCategory(transactionId, usuario, categoryBody, "user-token")

    assertTrue(result.toString(), result is RemoteResult.Unavailable)
    assertSame(failure, (result as RemoteResult.Unavailable).cause)
  }

  @Test
  fun `PATCH recusa UUID invalido de transacao dono ou categoria antes da rede`() = runTest {
    val networkCalls = AtomicInteger()
    val api = patchApiWithoutNetwork(networkCalls)
    val calls = listOf(
      Triple("invalido", usuario, categoryBody),
      Triple("", usuario, categoryBody),
      Triple("$transactionId&pending=is.true", usuario, categoryBody),
      Triple(transactionId, "invalido", categoryBody),
      Triple(transactionId, "", categoryBody),
      Triple(transactionId, "$usuario&user_id=neq.$usuario", categoryBody),
      Triple(transactionId, usuario, categoryBody.replace(categoryId, "invalido")),
      Triple(transactionId, usuario, categoryBody.replace(categoryId, "")),
    )
    for ((id, owner, body) in calls) {
      val result = api.patchTransactionCategory(id, owner, body, "user-token")

      assertTrue("id=$id owner=$owner body=$body result=$result", result is RemoteResult.Rejected)
    }
    assertEquals(0, networkCalls.get())
  }

  @Test
  fun `PATCH recusa payload invalido campos ausentes e tipos errados antes da rede`() = runTest {
    val networkCalls = AtomicInteger()
    val api = patchApiWithoutNetwork(networkCalls)
    val bodies = listOf(
      "{invalido",
      "[]",
      "null",
      "{}",
      """{"category_source":"manual","essential":true}""",
      """{"category_id":"$categoryId","essential":true}""",
      """{"category_id":"$categoryId","category_source":"manual"}""",
      """{"category_id":null,"category_source":"manual","essential":true}""",
      """{"category_id":42,"category_source":"manual","essential":true}""",
      """{"category_id":"$categoryId","category_source":"rule","essential":true}""",
      """{"category_id":"$categoryId","category_source":null,"essential":true}""",
      """{"category_id":"$categoryId","category_source":"manual","essential":null}""",
      """{"category_id":"$categoryId","category_source":"manual","essential":"true"}""",
      """{"category_id":"$categoryId","category_source":"manual","essential":1}""",
    )
    for (body in bodies) {
      val result = api.patchTransactionCategory(transactionId, usuario, body, "user-token")

      assertTrue("body=$body result=$result", result is RemoteResult.Rejected)
    }
    assertEquals(0, networkCalls.get())
  }

  @Test
  fun `PATCH recusa campos bancarios dono e chaves desconhecidas antes da rede`() = runTest {
    val networkCalls = AtomicInteger()
    val api = patchApiWithoutNetwork(networkCalls)
    val extras = listOf(
      "\"user_id\":\"5bdc67fb-2ff0-41d3-9ee0-fbce7001ffce\"",
      "\"amount_cents\":-99999",
      "\"id\":\"$transactionId\"",
      "\"pending\":true",
      "\"description\":\"alterada\"",
      "\"unknown\":true",
    )
    for (extra in extras) {
      val body = categoryBody.dropLast(1) + ",$extra}"
      val result = api.patchTransactionCategory(transactionId, usuario, body, "user-token")

      assertTrue("extra=$extra result=$result", result is RemoteResult.Rejected)
    }
    assertEquals(0, networkCalls.get())
  }

  @Test
  fun `upsert sobe uma tabela por chamada, na ordem que a chave estrangeira exige`() = runTest {
    // reminder_logs aponta para reminders e para events. Subir na ordem errada faz o
    // Postgres recusar por FK, e o agrupamento por tabela e justamente o que destroi a
    // ordem FIFO da fila, entao a ordem tem que ser imposta aqui.
    val client = FakePostgrestClient()
    val entradas =
      listOf(
        entrada(1, "reminder_logs", "log-1"),
        entrada(2, "events", "evt-1"),
        entrada(3, "reminders", "rem-1"),
      )

    sink(client).push(entradas)

    assertEquals(listOf("reminders", "events", "reminder_logs"), client.chamadas.map { it.table })
  }

  @Test
  fun `entrada de regra e despachada por upsert com user_id e antes dos itens, sem virar conflito`() = runTest {
    val client = FakePostgrestClient()
    val entradas =
      listOf(
        entrada(1, "items", "item-1"),
        entrada(2, "rules", "rule-1"),
      )

    val outcome = sink(client).push(entradas)

    assertEquals(listOf(1L, 2L), outcome.accepted.sorted())
    assertTrue(outcome.conflicted.isEmpty())
    assertEquals(listOf("rules" to "upsert", "items" to "upsert"), client.chamadas.map { it.table to it.kind })
    val corpo = Json.parseToJsonElement(client.chamadas.first().body!!).jsonArray.single().jsonObject
    assertEquals(usuario, corpo.getValue("user_id").jsonPrimitive.content)
    assertEquals("rule-1", corpo.getValue("id").jsonPrimitive.content)
  }

  @Test
  fun `remocao vai depois do upsert e na ordem inversa`() = runTest {
    val client = FakePostgrestClient()
    val entradas =
      listOf(
        entrada(1, "events", "evt-1", SyncOperation.DELETE),
        entrada(2, "reminders", "rem-1", SyncOperation.DELETE),
        entrada(3, "events", "evt-2", SyncOperation.INSERT),
      )

    sink(client).push(entradas)

    assertEquals(
      listOf("events" to "upsert", "events" to "delete", "reminders" to "delete"),
      client.chamadas.map { it.table to it.kind },
    )
  }

  @Test
  fun `todo objeto enviado leva o user_id da sessao`() = runTest {
    // O Room nao tem user_id e o Postgres exige, e a RLS compara com auth.uid(). Sem o
    // carimbo, toda linha e recusada pela politica.
    val client = FakePostgrestClient()

    sink(client).push(listOf(entrada(1, "events", "evt-1")))

    val corpo = Json.parseToJsonElement(client.chamadas.single().body!!).jsonArray
    assertEquals(usuario, corpo.single().jsonObject["user_id"]!!.jsonPrimitive.content)
    assertEquals("evt-1", corpo.single().jsonObject["id"]!!.jsonPrimitive.content)
  }

  @Test
  fun `duas escritas da mesma linha viram uma so, com o payload mais novo`() = runTest {
    // Gravar e editar o mesmo evento antes do ciclo gera duas entradas com o mesmo id.
    // Mandar as duas no mesmo array faz o Postgres recusar o lote inteiro com
    // "ON CONFLICT DO UPDATE command cannot affect row a second time".
    val client = FakePostgrestClient()
    val entradas =
      listOf(
        entrada(1, "events", "evt-1", payload = """{"id":"evt-1","title":"velho"}"""),
        entrada(2, "events", "evt-1", SyncOperation.UPDATE, """{"id":"evt-1","title":"novo"}"""),
      )

    val outcome = sink(client).push(entradas)

    val corpo = Json.parseToJsonElement(client.chamadas.single().body!!).jsonArray
    assertEquals(1, corpo.size)
    assertEquals("novo", corpo.single().jsonObject["title"]!!.jsonPrimitive.content)
    // As duas saem da fila: a antiga foi superada pela nova, nao perdida.
    assertEquals(listOf(1L, 2L), outcome.accepted.sorted())
  }

  @Test
  fun `recusa de conteudo isola a linha culpada e deixa o resto subir`() = runTest {
    // Sem isolar, uma linha malformada derruba o lote inteiro em todo ciclo e a fila
    // nunca mais anda.
    val client = FakePostgrestClient()
    client.rejeitarLoteDe("events")
    client.rejeitarIndividual("evt-2")
    val entradas =
      listOf(entrada(1, "events", "evt-1"), entrada(2, "events", "evt-2"), entrada(3, "events", "evt-3"))

    val outcome = sink(client).push(entradas)

    assertEquals(listOf(1L, 3L), outcome.accepted.sorted())
    assertEquals(listOf(2L), outcome.conflicted.map { it.id })
    assertTrue(outcome.conflicted.single().reason.contains("400"))
    assertNull(outcome.stoppedBy)
  }

  @Test
  fun `linha recusada leva as entradas superadas dela para o conflito`() = runTest {
    // Sem isto as entradas antigas da mesma linha ficavam esperando, voltavam como a
    // "ultima versao" no ciclo seguinte e o ciclo nunca fechava por inteiro.
    val client = FakePostgrestClient()
    client.rejeitarIndividual("evt-1")
    val entradas = listOf(entrada(1, "events", "evt-1"), entrada(2, "events", "evt-1"))

    val outcome = sink(client).push(entradas)

    assertEquals(emptyList<Long>(), outcome.accepted)
    assertEquals(listOf(1L, 2L), outcome.conflicted.map { it.id }.sorted())
    assertNull(outcome.stoppedBy)
  }

  @Test
  fun `sessao recusada renova uma vez e repete o grupo`() = runTest {
    val client = FakePostgrestClient()
    client.naoAutorizarPrimeiraChamada()
    val session = sessao()

    val outcome = SupabaseRemoteSink(session, client).push(listOf(entrada(1, "events", "evt-1")))

    assertEquals(listOf(1L), outcome.accepted)
    assertEquals(2, client.chamadas.size)
    assertEquals("access-novo", client.chamadas.last().token)
  }

  @Test
  fun `sessao recusada duas vezes encerra o ciclo sem marcar conflito`() = runTest {
    // Token que o servidor nao aceita nao e culpa da entrada. Marcar conflito aqui
    // jogaria dado bom fora.
    val client = FakePostgrestClient()
    client.naoAutorizarSempre()

    val outcome = sink(client).push(listOf(entrada(1, "events", "evt-1")))

    assertEquals(emptyList<Long>(), outcome.accepted)
    assertEquals(emptyList<Long>(), outcome.conflicted.map { it.id })
    assertNotNull(outcome.stoppedBy)
  }

  @Test
  fun `queda de rede encerra o ciclo preservando o que ja subiu`() = runTest {
    val client = FakePostgrestClient()
    client.indisponivelA_partirDe(2)
    val entradas = listOf(entrada(1, "reminders", "rem-1"), entrada(2, "events", "evt-1"))

    val outcome = sink(client).push(entradas)

    assertEquals(listOf(1L), outcome.accepted)
    assertNotNull(outcome.stoppedBy)
  }

  @Test
  fun `sem sessao o ciclo nao comeca`() = runTest {
    val client = FakePostgrestClient()
    val session = sessao(credenciaisCompletas = false)

    val outcome = SupabaseRemoteSink(session, client).push(listOf(entrada(1, "events", "evt-1")))

    assertEquals(0, client.chamadas.size)
    assertNotNull(outcome.stoppedBy)
  }

  @Test
  fun `login recusado aparece no motivo da parada e nao como sessao ausente`() = runTest {
    val api = object : AuthApi {
      override suspend fun signIn(email: String, password: String): AuthResult =
        AuthResult.Rejected(400, "invalid_credentials")

      override suspend fun refresh(refreshToken: String): AuthResult =
        AuthResult.Rejected(400, "invalid_grant")
    }
    val session =
      SupabaseSession(
        SupabaseCredentials("https://api.example.com", "anon", "demo@example.com", "senha"),
        api,
        SinkSessionStore(null),
        Clock.fixed(agora, ZoneId.of("UTC")),
      )

    val outcome = SupabaseRemoteSink(session, FakePostgrestClient()).push(
      listOf(entrada(1, "events", "evt-1")),
    )

    val mensagem = outcome.stoppedBy?.message.orEmpty()
    assertTrue(mensagem, mensagem.contains("invalid_credentials"))
  }

  @Test
  fun `UPDATE financeiro usa PATCH individual com dono sem carimbo no payload`() = runTest {
    val client = FakePostgrestClient()
    val outcome = sink(client).push(listOf(categoryEntry(1)))

    assertEquals(listOf(1L), outcome.accepted)
    val call = client.patchCalls.single()
    assertEquals(transactionId, call.id)
    assertEquals(usuario, call.userId)
    assertEquals(Json.parseToJsonElement(categoryBody), Json.parseToJsonElement(call.body))
    assertTrue(client.chamadas.isEmpty())
    assertNull(outcome.stoppedBy)
  }

  @Test
  fun `UPDATE financeiro colapsa versoes e aceita tambem a superada`() = runTest {
    val client = FakePostgrestClient()
    val newest = categoryBody.replace("true", "false")
    val outcome = sink(client).push(listOf(categoryEntry(1), categoryEntry(2, body = newest)))

    assertEquals(listOf(1L, 2L), outcome.accepted.sorted())
    assertEquals(newest, client.patchCalls.single().body)
    assertTrue(outcome.conflicted.isEmpty())
  }

  @Test
  fun `recusa financeira leva versao superada ao conflito e deixa outra subir`() = runTest {
    val client = FakePostgrestClient()
    client.patchResults += listOf(RemoteResult.Rejected(400, "categoria recusada"), RemoteResult.Accepted)
    val outcome = sink(client).push(listOf(categoryEntry(1), categoryEntry(2), categoryEntry(3, "other")))

    assertEquals(listOf(3L), outcome.accepted)
    assertEquals(listOf(1L, 2L), outcome.conflicted.map { it.id }.sorted())
    assertTrue(outcome.conflicted.all { it.reason.contains("400") && it.reason.contains("categoria recusada") })
    assertEquals(listOf(transactionId, "other"), client.patchCalls.map { it.id })
    assertNull(outcome.stoppedBy)
  }

  @Test
  fun `PATCH financeiro renova uma vez e repete o mesmo comando com token novo`() = runTest {
    val client = FakePostgrestClient()
    client.patchResults += listOf(RemoteResult.Unauthorized, RemoteResult.Accepted)
    val outcome = sink(client).push(listOf(categoryEntry(1)))

    assertEquals(listOf(1L), outcome.accepted)
    assertEquals(listOf("access-velho", "access-novo"), client.patchCalls.map { it.token })
    assertEquals(1, client.patchCalls.map { it.copy(token = "") }.distinct().size)
  }

  @Test
  fun `segunda recusa de sessao no PATCH interrompe sem conflito`() = runTest {
    val client = FakePostgrestClient()
    client.patchResults += listOf(RemoteResult.Unauthorized, RemoteResult.Unauthorized)
    val outcome = sink(client).push(listOf(categoryEntry(1), categoryEntry(2, "other")))

    assertTrue(outcome.accepted.isEmpty())
    assertTrue(outcome.conflicted.isEmpty())
    assertNotNull(outcome.stoppedBy)
    assertEquals(2, client.patchCalls.size)
  }

  @Test
  fun `rede no PATCH preserva aceite parcial e nao tenta a proxima escolha`() = runTest {
    val client = FakePostgrestClient()
    val failure = IOException("offline")
    client.patchResults += listOf(RemoteResult.Accepted, RemoteResult.Unavailable(failure))
    val outcome = sink(client).push(listOf(categoryEntry(1), categoryEntry(2, "second"), categoryEntry(3, "third")))

    assertEquals(listOf(1L), outcome.accepted)
    assertTrue(outcome.conflicted.isEmpty())
    assertSame(failure, outcome.stoppedBy)
    assertEquals(listOf(transactionId, "second"), client.patchCalls.map { it.id })
  }

  @Test
  fun `sessao no PATCH conserva progresso de escolhas anteriores`() = runTest {
    val client = FakePostgrestClient()
    client.patchResults += listOf(RemoteResult.Accepted, RemoteResult.Unauthorized, RemoteResult.Unauthorized)
    val outcome = sink(client).push(listOf(categoryEntry(1), categoryEntry(2, "second"), categoryEntry(3, "third")))

    assertEquals(listOf(1L), outcome.accepted)
    assertTrue(outcome.conflicted.isEmpty())
    assertNotNull(outcome.stoppedBy)
    assertEquals(listOf(transactionId, "second", "second"), client.patchCalls.map { it.id })
  }

  @Test
  fun `INSERT e DELETE financeiros viram conflito sem upsert nem delete`() = runTest {
    val client = FakePostgrestClient()
    val outcome = sink(client).push(listOf(
      categoryEntry(1).copy(operation = SyncOperation.INSERT),
      categoryEntry(2).copy(operation = SyncOperation.DELETE),
      categoryEntry(3, "valid"),
    ))

    assertEquals(listOf(3L), outcome.accepted)
    assertEquals(listOf(1L, 2L), outcome.conflicted.map { it.id }.sorted())
    assertTrue(outcome.conflicted.all { it.reason.isNotBlank() })
    assertTrue(client.chamadas.isEmpty())
    assertEquals(listOf("valid"), client.patchCalls.map { it.id })
  }

  @Test
  fun `entidade desconhecida tem conflito explicito sem rede`() = runTest {
    val client = FakePostgrestClient()
    val outcome = sink(client).push(listOf(
      entrada(1, "unknown", "x"),
      entrada(3, "unknown", "y", SyncOperation.DELETE),
    ))

    assertEquals(listOf(1L, 3L), outcome.conflicted.map { it.id }.sorted())
    assertTrue(outcome.conflicted.all { it.reason.isNotBlank() })
    assertTrue(outcome.accepted.isEmpty())
    assertNull(outcome.stoppedBy)
    assertTrue(client.chamadas.isEmpty())
    assertTrue(client.patchCalls.isEmpty())
  }

  private fun categoryEntry(id: Long, transaction: String = transactionId, body: String = categoryBody) =
    entrada(id, "transactions", transaction, SyncOperation.UPDATE, body)

  private suspend fun patchResponse(status: Int, body: String): RemoteResult {
    val server = mockHttpServer(status, body, CompletableFuture<String>())
    server.use {
      val api = OkHttpSupabaseApi(
        SupabaseCredentials("http://127.0.0.1:${server.localPort}", "anon-key", "", ""),
      )
      return api.patchTransactionCategory(transactionId, usuario, categoryBody, "user-token")
    }
  }

  private fun patchApiWithoutNetwork(networkCalls: AtomicInteger): OkHttpSupabaseApi {
    val client = OkHttpClient.Builder().addInterceptor {
      networkCalls.incrementAndGet()
      throw IOException("a validacao deveria impedir a rede")
    }.build()
    return OkHttpSupabaseApi(SupabaseCredentials("http://127.0.0.1:1", "anon-key", "", ""), client)
  }

  private fun sink(client: FakePostgrestClient) = SupabaseRemoteSink(sessao(), client)

  private fun sessao(credenciaisCompletas: Boolean = true): SupabaseSession {
    val credenciais =
      if (credenciaisCompletas) {
        SupabaseCredentials("https://api.example.com", "anon", "demo@example.com", "senha")
      } else {
        SupabaseCredentials("", "", "", "")
      }
    return SupabaseSession(
      credenciais,
      SinkFakeAuthApi(),
      SinkSessionStore(
        StoredSession("access-velho", "refresh-velho", agora.plusSeconds(3600), usuario)
      ),
      Clock.fixed(agora, ZoneId.of("UTC")),
    )
  }

  private fun entrada(
    id: Long,
    entity: String,
    entityId: String,
    operation: SyncOperation = SyncOperation.INSERT,
    payload: String = """{"id":"$entityId"}""",
  ) =
    SyncEntry(
      id = id,
      entity = entity,
      entityId = entityId,
      operation = operation,
      payload = payload,
      state = SyncState.PENDING,
      attempts = 0,
      lastError = null,
      queuedAt = agora,
    )
}

private data class Chamada(val table: String, val kind: String, val body: String?, val token: String)

private data class SelectCall(val table: String, val query: String, val token: String)
private data class PatchCall(val id: String, val userId: String, val body: String, val token: String)

private class FakePostgrestClient : PostgrestClient {
  val chamadas = mutableListOf<Chamada>()
  val selectCalls = mutableListOf<SelectCall>()
  val patchCalls = mutableListOf<PatchCall>()
  val patchResults = mutableListOf<RemoteResult>()
  var selectUnauthorizedFirst = false
  private var loteRejeitado: String? = null
  private var individualRejeitado: String? = null
  private var naoAutorizarAte = 0
  private var naoAutorizarTudo = false
  private var indisponivelAPartirDe = Int.MAX_VALUE

  fun rejeitarLoteDe(table: String) {
    loteRejeitado = table
  }

  fun rejeitarIndividual(entityId: String) {
    individualRejeitado = entityId
  }

  fun naoAutorizarPrimeiraChamada() {
    naoAutorizarAte = 1
  }

  fun naoAutorizarSempre() {
    naoAutorizarTudo = true
  }

  @Suppress("FunctionName")
  fun indisponivelA_partirDe(chamada: Int) {
    indisponivelAPartirDe = chamada
  }

  override suspend fun upsert(table: String, body: String, accessToken: String): RemoteResult {
    chamadas += Chamada(table, "upsert", body, accessToken)
    if (naoAutorizarTudo || chamadas.size <= naoAutorizarAte) return RemoteResult.Unauthorized
    if (chamadas.size >= indisponivelAPartirDe) {
      return RemoteResult.Unavailable(java.io.IOException("sem rede"))
    }
    val individual = individualRejeitado
    if (individual != null && body.contains("\"$individual\"") && !body.contains("},{")) {
      return RemoteResult.Rejected(400, "coluna desconhecida em $individual")
    }
    if (table == loteRejeitado && body.contains("},{")) {
      return RemoteResult.Rejected(400, "lote recusado")
    }
    return RemoteResult.Accepted
  }

  override suspend fun delete(table: String, id: String, accessToken: String): RemoteResult {
    chamadas += Chamada(table, "delete", null, accessToken)
    if (naoAutorizarTudo) return RemoteResult.Unauthorized
    return RemoteResult.Accepted
  }

  override suspend fun patchTransactionCategory(
    id: String,
    userId: String,
    body: String,
    accessToken: String,
  ): RemoteResult {
    patchCalls += PatchCall(id, userId, body, accessToken)
    return if (patchResults.isEmpty()) RemoteResult.Accepted else patchResults.removeAt(0)
  }

  override suspend fun select(table: String, query: String, accessToken: String): SelectResult {
    selectCalls += SelectCall(table, query, accessToken)
    if (selectUnauthorizedFirst && selectCalls.size == 1) return SelectResult.Unauthorized
    return SelectResult.Success("[]")
  }
}

private fun mockHttpServer(status: Int, body: String, received: CompletableFuture<String>): ServerSocket {
  val server = ServerSocket(0)
  thread(isDaemon = true) {
    try {
      server.accept().use { socket ->
        socket.soTimeout = 5000
        val input = socket.getInputStream().bufferedReader(StandardCharsets.US_ASCII)
        val lines = mutableListOf<String>()
        while (true) {
          val line = input.readLine() ?: break
          if (line.isEmpty()) break
          lines += line
        }
        val contentLength = lines.firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
          ?.substringAfter(':')?.trim()?.toInt() ?: 0
        val payload = CharArray(contentLength)
        var read = 0
        while (read < contentLength) {
          val count = input.read(payload, read, contentLength - read)
          if (count == -1) throw IOException("corpo HTTP incompleto")
          read += count
        }
        received.complete(lines.joinToString("\n") + "\n\n" + String(payload))
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        val output = socket.getOutputStream()
        output.write("HTTP/1.1 $status ${if (status == 200) "OK" else "Error"}\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
        output.write(bytes)
        output.flush()
      }
    } catch (e: IOException) {
      received.completeExceptionally(e)
    }
  }
  return server
}

private class SinkSessionStore(private var atual: StoredSession?) : SessionStore {
  override suspend fun read(): StoredSession? = atual

  override suspend fun write(session: StoredSession) {
    atual = session
  }

  override suspend fun clear() {
    atual = null
  }
}

private class SinkFakeAuthApi : AuthApi {
  override suspend fun signIn(email: String, password: String): AuthResult = granted()

  override suspend fun refresh(refreshToken: String): AuthResult = granted()

  private fun granted() =
    AuthResult.Granted("access-novo", "refresh-novo", 3600, "966d9302-dc43-47c3-89ff-a3b94b9195b6")
}
