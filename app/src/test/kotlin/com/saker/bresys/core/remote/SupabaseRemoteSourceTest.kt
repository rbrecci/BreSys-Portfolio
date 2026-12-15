package com.saker.bresys.core.remote

import java.io.IOException
import java.net.URLDecoder
import java.time.Clock
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class SupabaseRemoteSourceTest {
  private val now = Instant.parse("2026-10-17T12:00:00Z")
  private val owner = "966d9302-dc43-47c3-89ff-a3b94b9195b6"
  private val client = SourceClient()
  private val auth = SourceAuth()
  private val store = SourceStore(StoredSession("old-access", "refresh", now.plusSeconds(3600), owner))
  private val credentials = SupabaseCredentials("https://example.invalid", "anon", "test@example.invalid", "fixture")

  private fun source(config: SupabaseCredentials = credentials): SupabaseRemoteSource {
    val session = SupabaseSession(config, auth, store, Clock.fixed(now, ZoneOffset.UTC))
    return SupabaseRemoteSource(session, SupabaseRemoteReader(session, client))
  }

  private fun event(id: Int = 1): JsonObject = Json.parseToJsonElement(
    """{"id":"${eventId(id)}","user_id":"$owner","occurred_at":"2026-10-17T09:00:00-03:00",
      "type":"sleep","source":"voice","title":"Sono","amount_cents":null,"quantity":7.5,"unit":"h",
      "tags":["descanso"],"raw_text":"dormi","confidence":0.9,"status":"pending","external_id":null,
      "dedupe_key":null,"metadata":{"quality":"boa"},"created_at":"2026-10-17T12:00:00Z",
      "updated_at":"2026-10-17T12:00:00.000900Z"}""",
  ).jsonObject

  private fun eventId(id: Int) = "00000000-0000-0000-0000-${id.toString().padStart(12, '0')}"

  private fun reminder(id: String = "water"): JsonObject = buildJsonObject {
    put("id", id)
    put("user_id", owner)
    put("name", "Água")
    put("kind", "water")
    put("enabled", true)
    put("schedule", Json.parseToJsonElement("""{"everyMinutes":45,"from":"08:00","to":"22:00","atTimes":["10:30"]}"""))
    put("vibration_pattern", JsonArray(listOf(0, 180, 120, 180).map { JsonPrimitive(it) }))
    put("silent_windows", Json.parseToJsonElement("""[{"from":"12:00","to":"13:00"}]"""))
    put("escalate", true)
    put("skip_after_ignored", 3)
    put("step_quantity", 250.0)
    put("step_unit", "ml")
    put("daily_target", 2000.0)
    put("channel_id", "water_v3")
    put("updated_at", "2026-10-17T12:00:00Z")
  }

  private fun log(): JsonObject = Json.parseToJsonElement(
    """{"id":"${eventId(2)}","user_id":"$owner","reminder_id":"water",
      "scheduled_at":"2026-10-17T09:00:00-03:00","fired_at":"2026-10-17T12:00:01Z",
      "acted_at":"2026-10-17T12:00:10Z","outcome":"acted","event_id":"${eventId(1)}",
      "updated_at":"2026-10-17T12:00:10.123456Z"}""",
  ).jsonObject

  private fun item(id: Int = 3): JsonObject = Json.parseToJsonElement(
    """{"id":"${eventId(id)}","user_id":"$owner","kind":"tipo_futuro","title":"Passaporte",
      "data":{"numero":"001"},"due_on":"2030-05-01","repeat":"none","repeat_every":null,
      "notify_days_before":30,"project_slug":null,"archived_at":"2026-10-17T12:00:00Z",
      "created_at":"2026-10-17T12:00:00Z","updated_at":"2026-10-17T12:00:00.000900Z"}""",
  ).jsonObject

  private fun rule(id: Int = 5): JsonObject = Json.parseToJsonElement(
    """{"id":"${eventId(id)}","user_id":"$owner","name":"Estabelecimento Mercado X","enabled":false,
      "priority":100,"match":{"merchant_equals":"mercado x","direction":"expense"},
      "action":{"set_category":"mercado"},"created_at":"2026-10-17T12:00:00Z",
      "updated_at":"2026-10-17T12:00:00.000900Z"}""",
  ).jsonObject

  private fun respond(vararg rows: JsonObject) {
    client.results.addLast(SelectResult.Success(JsonArray(rows.toList()).toString()))
  }

  private fun query(call: SourceCall = client.calls.last()): Map<String, String> =
    call.query.split('&').associate {
      URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
    }

  @Test
  fun `configuracao reflete credenciais sem tocar rede`() {
    assertTrue(source().isConfigured)
    assertFalse(source(credentials.copy(anonKey = "")).isConfigured)
    assertTrue(client.calls.isEmpty())
  }

  @Test
  fun `201 linhas percorrem paginas de 200 uma e vazia por id`() = runTest {
    respond(*(1..200).map { event(it) }.toTypedArray())
    respond(event(201))
    respond()
    val source = source()

    val first = source.readPage(RestoreTable.EVENTS, null, owner) as RestorePageResult.Page
    val second = source.readPage(RestoreTable.EVENTS, first.lastRemoteId, owner) as RestorePageResult.Page
    val end = source.readPage(RestoreTable.EVENTS, second.lastRemoteId, owner) as RestorePageResult.Page

    assertEquals((1..201).map { eventId(it) }, (first.rows + second.rows).map { it.id })
    assertEquals(eventId(200), first.lastRemoteId)
    assertEquals(eventId(201), second.lastRemoteId)
    assertTrue(end.rows.isEmpty())
    assertNull(end.lastRemoteId)
    assertFalse(query(client.calls[0]).containsKey("id"))
    assertEquals("gt.${eventId(200)}", query(client.calls[1])["id"]?.replace("\"", ""))
    assertEquals("gt.${eventId(201)}", query(client.calls[2])["id"]?.replace("\"", ""))
    client.calls.forEach {
      assertEquals("events", it.table)
      assertEquals("200", query(it)["limit"])
      assertEquals("id.asc", query(it)["order"])
      assertEquals("eq.$owner", query(it)["user_id"]?.replace("\"", ""))
      assertFalse(query(it).containsKey("offset"))
      assertFalse(query(it).containsKey("updated_at"))
    }
  }

  @Test
  fun `pagina curta nao impede proxima leitura e timestamps iguais nao perdem linhas`() = runTest {
    respond(event(1))
    respond(event(2), event(3))
    respond()
    val source = source()
    val first = source.readPage(RestoreTable.EVENTS, null, owner) as RestorePageResult.Page
    val next = source.readPage(RestoreTable.EVENTS, first.lastRemoteId, owner) as RestorePageResult.Page
    val end = source.readPage(RestoreTable.EVENTS, next.lastRemoteId, owner) as RestorePageResult.Page

    assertEquals(listOf(eventId(1), eventId(2), eventId(3)), (first.rows + next.rows).map { it.id })
    assertEquals(1, (first.rows + next.rows).map { (it as RestoreEventPayload).updatedAt }.distinct().size)
    assertTrue(end.rows.isEmpty())
    assertEquals(3, client.calls.size)
  }

  @Test
  fun `id textual unicode e reservado usa literal escapado e percent encoding`() = runTest {
    val cursor = "água,&()\"\\?#+%"
    respond(reminder("último"))

    val page = source().readPage(RestoreTable.REMINDERS, cursor, owner) as RestorePageResult.Page

    assertEquals("gt.\"água,&()\\\"\\\\?#+%\"", query()["id"])
    assertFalse(client.calls.single().query.contains("água"))
    assertFalse(client.calls.single().query.contains("#"))
    assertFalse(client.calls.single().query.contains("?"))
    assertEquals(5, query().size)
    assertEquals("último", page.lastRemoteId)
  }

  @Test
  fun `selecao explicita usa todas e somente as colunas do contrato`() = runTest {
    val columns = mapOf(
      RestoreTable.EVENTS to "id,user_id,occurred_at,type,source,title,amount_cents,quantity,unit,tags,raw_text,confidence,status,external_id,dedupe_key,metadata,created_at,updated_at",
      RestoreTable.REMINDERS to "id,user_id,name,kind,enabled,schedule,vibration_pattern,silent_windows,escalate,skip_after_ignored,step_quantity,step_unit,daily_target,channel_id,updated_at",
      RestoreTable.REMINDER_LOGS to "id,user_id,reminder_id,scheduled_at,fired_at,acted_at,outcome,event_id,updated_at",
      RestoreTable.ITEMS to "id,user_id,kind,title,data,due_on,repeat,repeat_every,notify_days_before,project_slug,archived_at,created_at,updated_at",
      RestoreTable.RULES to "id,user_id,name,enabled,priority,match,action,created_at,updated_at",
    )
    for ((table, expected) in columns) {
      respond()
      val page = source().readPage(table, null, owner) as RestorePageResult.Page
      assertEquals(expected, query()["select"])
      assertEquals(table.wire, client.calls.last().table)
      assertTrue(page.rows.isEmpty())
    }
  }

  @Test
  fun `agenda camelCase janelas campos personalizados e extras sao preservados`() = runTest {
    respond(JsonObject(reminder() + ("future_field" to JsonPrimitive("ignorado"))))

    val row = (source().readPage(RestoreTable.REMINDERS, null, owner) as RestorePageResult.Page)
      .rows.single() as RestoreReminderPayload

    assertEquals(45, row.schedule.everyMinutes)
    assertEquals(listOf(LocalTime.of(10, 30)), row.schedule.atTimes)
    assertEquals(LocalTime.NOON, row.silentWindows.single().from)
    assertEquals(listOf(0L, 180L, 120L, 180L), row.vibrationPattern)
    assertEquals(250.0, row.stepQuantity, 0.0)
    assertEquals(2000.0, row.dailyTarget!!, 0.0)
    assertEquals("water_v3", row.channelId)
    assertTrue(row.escalate)
  }

  @Test
  fun `instantes com offset e precisao submilissegundo nao sao truncados na leitura`() = runTest {
    respond(event())
    respond(log())
    val source = source()
    val event = (source.readPage(RestoreTable.EVENTS, null, owner) as RestorePageResult.Page)
      .rows.single() as RestoreEventPayload
    val log = (source.readPage(RestoreTable.REMINDER_LOGS, null, owner) as RestorePageResult.Page)
      .rows.single() as RestoreLogPayload

    assertEquals(now, java.time.OffsetDateTime.parse(event.occurredAt).toInstant())
    assertEquals(now.plusNanos(900000), Instant.parse(event.updatedAt))
    assertEquals(now, java.time.OffsetDateTime.parse(log.scheduledAt).toInstant())
    assertEquals(now.plusSeconds(10).plusNanos(123456000), Instant.parse(log.updatedAt))
    assertEquals(event.id, log.eventId)
    assertEquals("acted", log.outcome)
  }

  @Test
  fun `item com kind desconhecido e arquivado chega inteiro`() = runTest {
    respond(item())

    val page = source().readPage(RestoreTable.ITEMS, null, owner) as RestorePageResult.Page
    val row = page.rows.single() as RestoreItemPayload

    assertEquals("items", client.calls.single().table)
    assertEquals("tipo_futuro", row.kind)
    assertEquals(mapOf("numero" to "001"), row.data)
    assertEquals("2030-05-01", row.dueOn)
    assertEquals(30, row.notifyDaysBefore)
    assertNull(row.repeatEvery)
    assertEquals(now, java.time.OffsetDateTime.parse(row.archivedAt).toInstant())
    assertEquals(now.plusNanos(900000), Instant.parse(row.updatedAt))
  }

  @Test
  fun `data de item que nao e objeto de textos vira pendencia identificavel`() = runTest {
    for (data in listOf("""{"x":{"nested":"v"}}""", """{"x":7}""", """{"x":true}""", """{"x":null}""", """["a"]""", "\"texto\"", "null")) {
      respond(JsonObject(item() + ("data" to Json.parseToJsonElement(data))), item(4))
      val page = source().readPage(RestoreTable.ITEMS, null, owner) as RestorePageResult.Page
      assertEquals(data, eventId(3), (page.rows[0] as RestoreRow.Invalid).id)
      assertTrue((page.rows[0] as RestoreRow.Invalid).reason.isNotBlank())
      assertTrue(page.rows[1] is RestoreItemPayload)
      assertEquals(eventId(4), page.lastRemoteId)
    }
  }

  @Test
  fun `regra desabilitada chega inteira com match e action como mapas de texto`() = runTest {
    respond(rule())

    val page = source().readPage(RestoreTable.RULES, null, owner) as RestorePageResult.Page
    val row = page.rows.single() as RestoreRulePayload

    assertEquals("rules", client.calls.single().table)
    assertFalse(row.enabled)
    assertEquals(100, row.priority)
    assertEquals(mapOf("merchant_equals" to "mercado x", "direction" to "expense"), row.match)
    assertEquals(mapOf("set_category" to "mercado"), row.action)
    assertEquals(now.plusNanos(900000), Instant.parse(row.updatedAt))
  }

  @Test
  fun `match ou action que nao e objeto de textos vira pendencia identificavel`() = runTest {
    for (column in listOf("match", "action")) {
      for (value in listOf("""{"x":{"nested":"v"}}""", """{"x":7}""", """{"x":true}""", """{"x":null}""", """["a"]""", "\"texto\"", "null")) {
        respond(JsonObject(rule() + (column to Json.parseToJsonElement(value))), rule(6))
        val page = source().readPage(RestoreTable.RULES, null, owner) as RestorePageResult.Page
        val label = "$column $value"
        assertEquals(label, eventId(5), (page.rows[0] as RestoreRow.Invalid).id)
        assertTrue(label, (page.rows[0] as RestoreRow.Invalid).reason.isNotBlank())
        assertTrue(label, page.rows[1] is RestoreRulePayload)
        assertEquals(label, eventId(6), page.lastRemoteId)
      }
    }
  }

  @Test
  fun `regra com enabled ou priority fora do tipo vira pendencia`() = runTest {
    for ((column, value) in listOf("enabled" to "\"true\"", "enabled" to "1", "priority" to "\"100\"", "priority" to "1.5", "priority" to "null")) {
      respond(JsonObject(rule() + (column to Json.parseToJsonElement(value))))
      val page = source().readPage(RestoreTable.RULES, null, owner) as RestorePageResult.Page
      assertTrue("$column $value", page.rows.single() is RestoreRow.Invalid)
    }
  }

  @Test
  fun `status pending confirmed e dismissed nao sao convertidos`() = runTest {
    for (status in listOf("pending", "confirmed", "dismissed")) {
      respond(JsonObject(event() + ("status" to JsonPrimitive(status))))
      val row = (source().readPage(RestoreTable.EVENTS, null, owner) as RestorePageResult.Page).rows.single()
      assertEquals(status, (row as RestoreEventPayload).status)
    }
  }

  @Test
  fun `peso sem medida com medidas e so cintura chegam sem converter metadata ou pendencia`() = runTest {
    val weight = JsonObject(event() + mapOf(
      "type" to JsonPrimitive("weight"), "source" to JsonPrimitive("manual"),
      "status" to JsonPrimitive("confirmed"), "title" to JsonPrimitive("Peso e medidas"),
      "quantity" to JsonPrimitive(82.5), "unit" to JsonPrimitive("kg"), "metadata" to JsonObject(emptyMap()),
    ))
    val metadata = mapOf("waist_cm" to "82.5", "hip_cm" to "95.25", "chest_cm" to "100.75", "future_measure" to "001.50")
    val measurements = JsonObject(weight + mapOf(
      "id" to JsonPrimitive(eventId(2)), "source" to JsonPrimitive("voice"), "status" to JsonPrimitive("pending"),
      "metadata" to JsonObject(metadata.mapValues { JsonPrimitive(it.value) }),
    ))
    val waistOnly = JsonObject(weight + mapOf(
      "id" to JsonPrimitive(eventId(3)), "quantity" to JsonNull, "unit" to JsonNull,
      "metadata" to JsonObject(mapOf("waist_cm" to JsonPrimitive("82.5"))),
    ))
    respond(weight, measurements, waistOnly)

    val page = source().readPage(RestoreTable.EVENTS, null, owner) as RestorePageResult.Page
    val rows = page.rows.map { it as RestoreEventPayload }

    assertEquals((1..3).map(::eventId), rows.map { it.id })
    assertEquals(eventId(3), page.lastRemoteId)
    rows.forEach {
      assertEquals("weight", it.type)
      assertEquals("Peso e medidas", it.title)
      assertNull(it.amountCents)
      assertNull(it.dedupeKey)
    }
    assertEquals(82.5, rows[0].quantity!!, 0.0)
    assertEquals("kg", rows[0].unit)
    assertTrue(rows[0].metadata.isEmpty())
    assertEquals("manual", rows[0].source)
    assertEquals("confirmed", rows[0].status)
    assertEquals(82.5, rows[1].quantity!!, 0.0)
    assertEquals("kg", rows[1].unit)
    assertEquals(metadata, rows[1].metadata)
    assertEquals("voice", rows[1].source)
    assertEquals("pending", rows[1].status)
    assertNull(rows[2].quantity)
    assertNull(rows[2].unit)
    assertEquals(mapOf("waist_cm" to "82.5"), rows[2].metadata)
  }

  @Test
  fun `refeicoes iguais chegam com ids distintos descricao livre nulos e pendencia preservada`() = runTest {
    val title = "Arroz, feijão e \"salada\""
    val meal = JsonObject(event() + mapOf(
      "type" to JsonPrimitive("meal"), "title" to JsonPrimitive(title), "quantity" to JsonNull,
      "unit" to JsonNull, "amount_cents" to JsonNull, "metadata" to JsonObject(emptyMap()),
    ))
    respond(meal, JsonObject(meal + ("id" to JsonPrimitive(eventId(2)))))

    val page = source().readPage(RestoreTable.EVENTS, null, owner) as RestorePageResult.Page
    val rows = page.rows.map { it as RestoreEventPayload }

    assertEquals(listOf(eventId(1), eventId(2)), rows.map { it.id })
    assertEquals(eventId(2), page.lastRemoteId)
    rows.forEach {
      assertEquals("meal", it.type)
      assertEquals(title, it.title)
      assertEquals("voice", it.source)
      assertEquals("pending", it.status)
      assertNull(it.quantity)
      assertNull(it.unit)
      assertNull(it.amountCents)
      assertNull(it.dedupeKey)
      assertTrue(it.metadata.isEmpty())
    }
  }

  @Test
  fun `401 renova uma vez e repete a mesma consulta com novo token`() = runTest {
    client.results.addLast(SelectResult.Unauthorized)
    respond(event())

    val result = source().readPage(RestoreTable.EVENTS, null, owner)

    assertTrue(result is RestorePageResult.Page)
    assertEquals(1, auth.refreshes)
    assertEquals(0, auth.signIns)
    assertEquals(listOf("old-access", "new-access"), client.calls.map { it.token })
    assertEquals(client.calls[0].query, client.calls[1].query)
  }

  @Test
  fun `segunda recusa encerra sem terceira requisicao`() = runTest {
    repeat(2) { client.results.addLast(SelectResult.Unauthorized) }

    assertSame(RestorePageResult.Unauthorized, source().readPage(RestoreTable.EVENTS, "cursor", owner))
    assertEquals(2, client.calls.size)
    assertEquals(1, auth.refreshes)
  }

  @Test
  fun `403 com 42501 e recusa sem renovar sessao`() = runTest {
    client.results.addLast(SelectResult.Rejected(403, """{"code":"42501"}"""))

    val result = source().readPage(RestoreTable.EVENTS, null, owner) as RestorePageResult.Rejected

    assertEquals(403, result.status)
    assertTrue(result.message.isNotBlank())
    assertEquals(0, auth.refreshes)
    assertEquals(1, client.calls.size)
  }

  @Test
  fun `429 vira indisponibilidade para retry e nunca pagina vazia`() = runTest {
    client.results.addLast(SelectResult.Rejected(429, "rate limit"))

    assertTrue(source().readPage(RestoreTable.EVENTS, "cursor", owner) is RestorePageResult.Unavailable)
    assertEquals(1, client.calls.size)
  }

  @Test
  fun `5xx e falha de rede preservam causa sem produzir dados`() = runTest {
    val failure = IOException("HTTP 503")
    client.results.addLast(SelectResult.Unavailable(failure))

    val result = source().readPage(RestoreTable.EVENTS, "cursor", owner) as RestorePageResult.Unavailable

    assertSame(failure, result.cause)
    assertEquals(0, auth.refreshes)
  }

  @Test
  fun `timeout preserva causa e nao renova sessao`() = runTest {
    val failure = java.net.SocketTimeoutException("Tempo esgotado")
    client.results.addLast(SelectResult.Unavailable(failure))

    val result = source().readPage(RestoreTable.EVENTS, "cursor", owner) as RestorePageResult.Unavailable

    assertSame(failure, result.cause)
    assertEquals(1, client.calls.size)
    assertEquals(0, auth.refreshes)
  }

  @Test
  fun `400 de coluna ausente permanece erro visivel sem retry automatico`() = runTest {
    client.results.addLast(SelectResult.Rejected(400, "updated_at ausente"))

    val result = source().readPage(RestoreTable.REMINDER_LOGS, null, owner) as RestorePageResult.Rejected

    assertEquals(400, result.status)
    assertTrue(result.message.isNotBlank())
    assertEquals(1, client.calls.size)
  }

  @Test
  fun `JSON invalido ou corpo fora de array rejeita pagina inteira`() = runTest {
    for (body in listOf("[", "{}", "null")) {
      client.results.addLast(SelectResult.Success(body))
      val result = source().readPage(RestoreTable.EVENTS, "cursor", owner)
      assertTrue(body, result is RestorePageResult.Rejected)
      assertTrue((result as RestorePageResult.Rejected).message.isNotBlank())
    }
  }

  @Test
  fun `metadata aninhada numerica booleana ou nula vira pendencia identificavel`() = runTest {
    for (metadata in listOf("""{"x":{"nested":"v"}}""", """{"x":7}""", """{"x":true}""", """{"x":null}""")) {
      respond(JsonObject(event() + ("metadata" to Json.parseToJsonElement(metadata))))
      val page = source().readPage(RestoreTable.EVENTS, null, owner) as RestorePageResult.Page
      val row = page.rows.single() as RestoreRow.Invalid
      assertEquals(eventId(1), row.id)
      assertTrue(row.reason.isNotBlank())
      assertEquals(eventId(1), page.lastRemoteId)
    }
  }

  @Test
  fun `dono divergente enum desconhecido e campo obrigatorio invalido viram pendencia`() = runTest {
    val invalid = listOf(
      JsonObject(event() + ("user_id" to JsonPrimitive("outro"))),
      JsonObject(event() + ("type" to JsonPrimitive("unknown"))),
      JsonObject(event() + ("source" to JsonPrimitive("unknown"))),
      JsonObject(event() + ("status" to JsonPrimitive("unknown"))),
      JsonObject(event() + ("updated_at" to JsonPrimitive("ontem"))),
      JsonObject(event() - "occurred_at"),
      JsonObject(event() + ("quantity" to JsonPrimitive("invalida"))),
    )
    for (fixture in invalid) {
      respond(fixture, event(2))
      val page = source().readPage(RestoreTable.EVENTS, null, owner) as RestorePageResult.Page
      assertEquals(eventId(1), (page.rows[0] as RestoreRow.Invalid).id)
      assertTrue((page.rows[0] as RestoreRow.Invalid).reason.isNotBlank())
      assertTrue(page.rows[1] is RestoreEventPayload)
      assertEquals(eventId(2), page.lastRemoteId)
    }
  }

  @Test
  fun `id repetido fora de ordem ou sem avanco rejeita pagina`() = runTest {
    for ((rows, after) in listOf(
      listOf(event(1), event(1)) to null,
      listOf(event(2), event(1)) to null,
      listOf(event(1)) to eventId(1),
      listOf(event(1)) to eventId(2),
    )) {
      respond(*rows.toTypedArray())
      assertTrue(source().readPage(RestoreTable.EVENTS, after, owner) is RestorePageResult.Rejected)
    }
  }

  @Test
  fun `id ausente vazio ou nao textual rejeita pagina sem cursor`() = runTest {
    for (row in listOf(JsonObject(event() - "id"), JsonObject(event() + ("id" to JsonNull)),
      JsonObject(event() + ("id" to JsonPrimitive(""))), JsonObject(event() + ("id" to JsonPrimitive(7))))) {
      respond(row)
      assertTrue(source().readPage(RestoreTable.EVENTS, null, owner) is RestorePageResult.Rejected)
    }
  }

  @Test
  fun `cancelamento propaga em vez de virar indisponibilidade`() = runTest {
    val cancelled = CancellationException("Cancelado")
    client.failure = cancelled

    assertSame(cancelled, runCatching { source().readPage(RestoreTable.EVENTS, null, owner) }.exceptionOrNull())
  }

  private data class SourceCall(val table: String, val query: String, val token: String)

  private class SourceClient : PostgrestClient {
    val results = ArrayDeque<SelectResult>()
    val calls = mutableListOf<SourceCall>()
    var failure: Throwable? = null

    override suspend fun select(table: String, query: String, accessToken: String): SelectResult {
      calls += SourceCall(table, query, accessToken)
      failure?.let { throw it }
      return results.removeFirst()
    }

    override suspend fun upsert(table: String, body: String, accessToken: String): RemoteResult = error("Fonte não escreve")
    override suspend fun delete(table: String, id: String, accessToken: String): RemoteResult = error("Fonte não apaga")
    override suspend fun patchTransactionCategory(id: String, userId: String, body: String, accessToken: String): RemoteResult =
      error("Fonte não altera categoria")
  }

  private inner class SourceAuth : AuthApi {
    var refreshes = 0
    var signIns = 0
    override suspend fun refresh(refreshToken: String): AuthResult {
      refreshes++
      return AuthResult.Granted("new-access", "new-refresh", 3600, owner)
    }
    override suspend fun signIn(email: String, password: String): AuthResult {
      signIns++
      return AuthResult.Granted("new-access", "new-refresh", 3600, owner)
    }
  }

  private class SourceStore(private var current: StoredSession?) : SessionStore {
    override suspend fun read(): StoredSession? = current
    override suspend fun write(session: StoredSession) { current = session }
    override suspend fun clear() { current = null }
  }
}
