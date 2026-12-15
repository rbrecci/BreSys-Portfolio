package com.saker.bresys.core.export

import com.saker.bresys.core.data.RemoteCacheEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class CachedExportProjectionTest {
  private val fetchedAt = Instant.parse("2026-10-15T12:00:00Z")
  private val sentinel = "SYNTHETIC_CREDENTIAL_NOT_A_REAL_SECRET"
  private val finance = """{
    "accounts":[{"id":"001","name":"Conta 💰","type":"BANK","balance_cents":9007199254740993,"credit_limit_cents":null,"due_day":null}],
    "transactions":[{"id":"t2","account_id":"001","occurred_at":"2026-09-30T21:15:00-03:00","amount_cents":-9007199254740993,"description":"ação, compra","merchant":null,"category_id":null,"pluggy_category":null,"pending":true},
      {"id":"t1","account_id":null,"occurred_at":"2026-09-01T00:00:00Z","amount_cents":0,"description":null,"merchant":"Loja","category_id":"c","pluggy_category":"FOOD","pending":false}],
    "categories":[{"id":"c","slug":"food","name":"Comida","essential":true}],
    "items":[{"id":"i","institution":null,"status":null,"last_synced_at":null,"error":"$sentinel"}],
    "lastConnectorRun":{"id":"run","connector":"pluggy","started_at":"2026-10-15T08:00:00-03:00","finished_at":null,"status":"failed","error":"$sentinel",
      "stats":{"items":1,"accounts":2,"transactions":3,"events":4,"categorized":5,"deleted":6,"failures":["$sentinel"]}}
  }"""
  private val projects = """{
    "githubDays":[{"day":"2026-01-01","count":2},{"day":"2026-10-14","count":3}],
    "githubRepositories":[{"name_with_owner":"equipe-exemplo/repo-demo","is_private":true,"language":null,"pushed_at":"2026-10-14T09:00:00-03:00","last_commit_at":null}],
    "githubCommitHours":[{"day":"2026-10-13","hour_utc":0,"count":4},{"day":"2026-10-14","hour_utc":23,"count":5}],
    "projects":[{"id":"p","name":"BreSys","slug":"bresys","kind":"app","repo":null,"pinned":true}],
    "projectMetrics":[{"project_id":"p","day":"2026-10-14","metrics":{
      "counters":[{"label":"Feitas","count":7}],
      "pending":[{"label":"Agora","items":[{"text":"B","state":"frozen"},{"text":"A","state":"resolved"},{"text":"C","state":"open"}]}],
      "next":{"label":"Fase","value":8},
      "status":{"state":"active","updated":"ontem","phase":"T","summary":"ação 💧","progress":["B","A"],"next":["C"]},
      "recentCommits":[{"sha":"abc","message":"m","body":"b\nlinha","date":"2026-10-14T09:00:00-03:00",
        "files":[{"path":"z.kt","additions":2,"deletions":1},{"path":"a.kt","additions":3,"deletions":0}],"filesTotal":2,"additions":5,"deletions":1}]
    }}],
    "lastConnectorRun":{"id":"g","connector":"github","started_at":"2026-10-15T09:00:00-03:00","finished_at":"2026-10-15T12:01:00Z","status":"ok","error":"$sentinel",
      "stats":{"days":1,"repos":2,"commits":3,"hours":4,"projects":5,"commitsWithoutAuthor":6,"repoErrors":["$sentinel"]}}
  }"""

  private fun project(key: String, json: String): Pair<List<Pair<String, JsonObject>>, CacheProjectionSummary> {
    val rows = mutableListOf<Pair<String, JsonObject>>()
    val summary = CachedExportProjection.project(RemoteCacheEntity(key, json, fetchedAt)) { dataset, row ->
      rows += dataset to row
    }
    rows.forEach { (name, row) ->
      assertEquals(ExportContract.datasets.single { it.name == name }.columns.map { it.name }, row.keys.toList())
      assertFalse(row.toString().contains(sentinel))
      if (name != "remote_cache") {
        assertEquals(JsonPrimitive(key), row["cache_key"])
        assertEquals(JsonPrimitive(fetchedAt.toString()), row["cache_fetched_at"])
      }
    }
    return rows to summary
  }

  private fun List<Pair<String, JsonObject>>.row(name: String) = single { it.first == name }.second

  @Test
  fun `financas preservam todos campos conhecidos centavos nulos e ordem sem deduplicar meses`() {
    val (september, summary) = project("finance-dashboard-2026-09", finance)
    val (october, _) = project("finance-dashboard-2026-10", finance)
    assertEquals(listOf("accounts", "transactions", "transactions", "categories", "pluggy_items", "connector_runs", "remote_cache"), september.map { it.first })
    assertEquals(september.size, october.size)
    assertEquals(september.row("accounts")["id"], october.row("accounts")["id"])
    assertNotEquals(september.row("accounts")["cache_key"], october.row("accounts")["cache_key"])
    val account = september.row("accounts")
    assertEquals(JsonPrimitive("001"), account["id"])
    assertEquals(JsonPrimitive("Conta 💰"), account["name"])
    assertEquals(JsonPrimitive("BANK"), account["type"])
    assertEquals("9007199254740993", account.getValue("balance_cents").jsonPrimitive.content)
    assertFalse(account.getValue("balance_cents").jsonPrimitive.isString)
    assertEquals(JsonNull, account["credit_limit_cents"])
    assertEquals(JsonNull, account["due_day"])
    val transactions = september.filter { it.first == "transactions" }.map { it.second }
    assertEquals(listOf("t2", "t1"), transactions.map { it.getValue("id").jsonPrimitive.content })
    assertEquals(JsonPrimitive("2026-10-01T00:15:00Z"), transactions[0]["occurred_at"])
    assertEquals("-9007199254740993", transactions[0].getValue("amount_cents").jsonPrimitive.content)
    assertEquals(JsonPrimitive("001"), transactions[0]["account_id"])
    assertEquals(JsonPrimitive("ação, compra"), transactions[0]["description"])
    assertEquals(JsonNull, transactions[0]["merchant"])
    assertEquals(JsonNull, transactions[0]["category_id"])
    assertEquals(JsonNull, transactions[0]["pluggy_category"])
    assertEquals(JsonPrimitive(true), transactions[0]["pending"])
    assertEquals(JsonNull, transactions[1]["account_id"])
    assertEquals(JsonPrimitive("Loja"), transactions[1]["merchant"])
    assertEquals(JsonPrimitive("c"), transactions[1]["category_id"])
    assertEquals(JsonPrimitive("FOOD"), transactions[1]["pluggy_category"])
    assertEquals(JsonPrimitive(false), transactions[1]["pending"])
    assertEquals(JsonPrimitive("Comida"), september.row("categories")["name"])
    assertEquals(JsonPrimitive("food"), september.row("categories")["slug"])
    assertEquals(JsonPrimitive(true), september.row("categories")["essential"])
    assertEquals(JsonPrimitive("i"), september.row("pluggy_items")["id"])
    listOf("institution", "status", "last_synced_at").forEach { assertEquals(JsonNull, september.row("pluggy_items")[it]) }
    assertEquals(JsonPrimitive("exported"), september.row("remote_cache")["status"])
    assertEquals(JsonPrimitive("finance"), september.row("remote_cache")["kind"])
    assertEquals(ObservedRange("2026-09-01T00:00:00Z", "2026-10-01T00:15:00Z"), summary.coverage.observedRanges["transactions"])
    assertEquals(3L, summary.exclusions[ExportExclusion.FREE_DIAGNOSTICS])
    assertEquals(Json.parseToJsonElement("""{"items":1,"accounts":2,"transactions":3,"events":4,"categorized":5,"deleted":6}"""), september.row("connector_runs")["stats"])
    assertEquals(JsonPrimitive("2026-10-15T11:00:00Z"), september.row("connector_runs")["started_at"])
    assertEquals(JsonNull, september.row("connector_runs")["finished_at"])
  }

  @Test
  fun `previousMonth vira linhas de transactions com recurring e snapshot antigo exporta recurring nulo`() {
    val root = Json.parseToJsonElement(finance).jsonObject
    val current = root.getValue("transactions").jsonArray.map { it.jsonObject }
    val previous = Json.parseToJsonElement("""[{"id":"p1","account_id":"001","occurred_at":"2026-08-20T12:00:00Z","amount_cents":-4000,"description":null,"merchant":"Streaming","category_id":null,"pluggy_category":null,"pending":false,"recurring":true}]""")
    val extended = JsonObject(root + mapOf(
      "version" to JsonPrimitive(2),
      "transactions" to JsonArray(listOf(JsonObject(current[0] + ("recurring" to JsonPrimitive(false))), current[1])),
      "previousMonth" to previous,
    ))
    val (rows, summary) = project("finance-dashboard-2026-10", extended.toString())
    val transactions = rows.filter { it.first == "transactions" }.map { it.second }
    assertEquals(listOf("t2", "t1", "p1"), transactions.map { it.getValue("id").jsonPrimitive.content })
    assertEquals(listOf(JsonPrimitive(false), JsonNull, JsonPrimitive(true)), transactions.map { it["recurring"] })
    assertEquals(ObservedRange("2026-08-20T12:00:00Z", "2026-10-01T00:15:00Z"), summary.coverage.observedRanges["transactions"])
    assertEquals(null, summary.exclusions[ExportExclusion.UNKNOWN_FIELDS])

    val emptyPrevious = JsonObject(extended + ("previousMonth" to JsonArray(emptyList())))
    assertEquals(2, project("finance-dashboard-2026-10", emptyPrevious.toString()).first.count { it.first == "transactions" })

    val broken = JsonObject(extended + ("previousMonth" to JsonPrimitive("x")))
    assertThrows(IllegalArgumentException::class.java) {
      CachedExportProjection.project(RemoteCacheEntity("finance-dashboard-2026-10", broken.toString(), fetchedAt)) { _, _ -> }
    }
  }

  @Test
  fun `github e metricas preservam listas aninhadas status textual e normalizam instantes`() {
    val (rows, summary) = project("projects-dashboard", projects)
    assertEquals(listOf("github_days", "github_days", "github_repos", "github_commit_hours", "github_commit_hours", "projects", "project_metrics", "connector_runs", "remote_cache"), rows.map { it.first })
    val repo = rows.row("github_repos")
    assertEquals(JsonPrimitive("equipe-exemplo/repo-demo"), repo["name_with_owner"])
    assertEquals(JsonPrimitive(true), repo["is_private"])
    assertEquals(JsonNull, repo["language"])
    assertEquals(JsonPrimitive("2026-10-14T12:00:00Z"), repo["pushed_at"])
    assertEquals(JsonNull, repo["last_commit_at"])
    assertEquals(listOf(0, 23), rows.filter { it.first == "github_commit_hours" }.map { it.second.getValue("hour_utc").jsonPrimitive.int })
    assertEquals(listOf(4, 5), rows.filter { it.first == "github_commit_hours" }.map { it.second.getValue("count").jsonPrimitive.int })
    val project = rows.row("projects")
    assertEquals(JsonPrimitive("p"), project["id"])
    assertEquals(JsonPrimitive("BreSys"), project["name"])
    assertEquals(JsonPrimitive("bresys"), project["slug"])
    assertEquals(JsonPrimitive("app"), project["kind"])
    assertEquals(JsonNull, project["repo"])
    assertEquals(JsonPrimitive(true), project["pinned"])
    val metric = rows.row("project_metrics")
    assertEquals(JsonPrimitive("p"), metric["project_id"])
    assertEquals(JsonPrimitive("2026-10-14"), metric["day"])
    val expected = Json.parseToJsonElement("""{
      "counters":[{"label":"Feitas","count":7}],
      "pending":[{"label":"Agora","items":[{"text":"B","state":"frozen"},{"text":"A","state":"resolved"},{"text":"C","state":"open"}]}],
      "next":{"label":"Fase","value":8},
      "status":{"state":"active","updated":"ontem","phase":"T","summary":"ação 💧","progress":["B","A"],"next":["C"]},
      "recent_commits":[{"sha":"abc","message":"m","body":"b\nlinha","date":"2026-10-14T12:00:00Z",
        "files":[{"path":"z.kt","additions":2,"deletions":1},{"path":"a.kt","additions":3,"deletions":0}],"files_total":2,"additions":5,"deletions":1}]
    }""")
    assertEquals(expected, metric["metrics"])
    val run = rows.row("connector_runs")
    assertEquals(JsonPrimitive("g"), run["id"])
    assertEquals(JsonPrimitive("github"), run["connector"])
    assertEquals(JsonPrimitive("ok"), run["status"])
    assertEquals(JsonPrimitive("2026-10-15T12:00:00Z"), run["started_at"])
    assertEquals(JsonPrimitive("2026-10-15T12:01:00Z"), run["finished_at"])
    assertEquals(Json.parseToJsonElement("""{"days":1,"repos":2,"commits":3,"hours":4,"projects":5,"commits_without_author":6}"""), run["stats"])
    assertEquals(2L, summary.exclusions[ExportExclusion.FREE_DIAGNOSTICS])
    assertEquals(ObservedRange("2026-01-01", "2026-10-14"), summary.coverage.observedRanges["github_days"])
    assertEquals(ObservedRange("2026-10-13", "2026-10-14"), summary.coverage.observedRanges["github_commit_hours"])
    assertEquals(ObservedRange("2026-10-14", "2026-10-14"), summary.coverage.observedRanges["project_metrics"])
  }

  @Test
  fun `metricas defaults e stats ausentes permanecem vazios ou nulos sem zeros inventados`() {
    val root = Json.parseToJsonElement(projects).jsonObject
    val minimal = JsonObject(root + mapOf(
      "projectMetrics" to Json.parseToJsonElement("""[{"project_id":"p","day":"2026-10-14","metrics":{}}]"""),
      "lastConnectorRun" to Json.parseToJsonElement("""{"id":"g","connector":"github","started_at":"2026-10-15T12:00:00Z","finished_at":null,"status":"ok","error":null}"""),
    ))
    val (rows, _) = project("projects-dashboard", minimal.toString())
    assertEquals(Json.parseToJsonElement("""{"counters":[],"pending":[],"next":null,"status":null,"recent_commits":[]}"""), rows.row("project_metrics")["metrics"])
    assertEquals(JsonObject(emptyMap()), rows.row("connector_runs")["stats"])
  }

  @Test
  fun `campos opcionais preenchidos de conta item repositorio e projeto nao somem`() {
    val filledFinance = finance.replace("\"credit_limit_cents\":null", "\"credit_limit_cents\":9007199254740993")
      .replace("\"due_day\":null", "\"due_day\":5")
      .replace("\"institution\":null", "\"institution\":\"Banco\"")
      .replace("\"status\":null", "\"status\":\"UPDATED\"")
      .replace("\"last_synced_at\":null", "\"last_synced_at\":\"2026-10-15T09:00:00-03:00\"")
    val (financeRows, _) = project("finance-dashboard-2026-10", filledFinance)
    assertEquals("9007199254740993", financeRows.row("accounts").getValue("credit_limit_cents").jsonPrimitive.content)
    assertEquals(JsonPrimitive(5), financeRows.row("accounts")["due_day"])
    assertEquals(JsonPrimitive("Banco"), financeRows.row("pluggy_items")["institution"])
    assertEquals(JsonPrimitive("UPDATED"), financeRows.row("pluggy_items")["status"])
    assertEquals(JsonPrimitive("2026-10-15T12:00:00Z"), financeRows.row("pluggy_items")["last_synced_at"])
    val filledProjects = projects.replace("\"language\":null", "\"language\":\"Kotlin\"")
      .replace("\"last_commit_at\":null", "\"last_commit_at\":\"2026-10-15T09:00:00-03:00\"")
      .replace("\"repo\":null", "\"repo\":\"equipe-exemplo/repo-demo\"")
    val (projectRows, _) = project("projects-dashboard", filledProjects)
    assertEquals(JsonPrimitive("Kotlin"), projectRows.row("github_repos")["language"])
    assertEquals(JsonPrimitive("2026-10-15T12:00:00Z"), projectRows.row("github_repos")["last_commit_at"])
    assertEquals(JsonPrimitive("equipe-exemplo/repo-demo"), projectRows.row("projects")["repo"])
  }

  @Test
  fun `defaults aninhados das metricas e campos extras sensiveis sao projetados sem vazar`() {
    val root = Json.parseToJsonElement(projects).jsonObject
    val fixture = JsonObject(root + ("projectMetrics" to Json.parseToJsonElement("""[{
      "project_id":"p","day":"2026-10-14","metrics":{
        "pending":[{"label":"vazia"},{"label":"aberta","items":[{"text":"fazer","$sentinel":"$sentinel"}]}],
        "status":{"state":"active","updated":"texto","phase":"T","summary":"ok","$sentinel":"$sentinel"},
        "recentCommits":[{"sha":"s","message":"m","date":"2026-10-14T09:00:00-03:00","$sentinel":"$sentinel"}],
        "$sentinel":"$sentinel"
      }}]""")))
    val (rows, summary) = project("projects-dashboard", fixture.toString())
    val metrics = rows.row("project_metrics").getValue("metrics").jsonObject
    assertEquals(Json.parseToJsonElement("""[{"label":"vazia","items":[]},{"label":"aberta","items":[{"text":"fazer","state":"open"}]}]"""), metrics["pending"])
    val status = metrics.getValue("status").jsonObject
    assertEquals(JsonArray(emptyList()), status["progress"])
    assertEquals(JsonArray(emptyList()), status["next"])
    val commit = metrics.getValue("recent_commits").jsonArray.single().jsonObject
    assertEquals(JsonPrimitive(""), commit["body"])
    assertEquals(JsonArray(emptyList()), commit["files"])
    listOf("files_total", "additions", "deletions").forEach { assertEquals(JsonPrimitive(0), commit[it]) }
    assertEquals(4L, summary.exclusions[ExportExclusion.UNKNOWN_FIELDS])
    assertFalse(summary.toString().contains(sentinel))
  }

  @Test
  fun `cache vazio conhecido emite indice exportado e intervalos nulos`() {
    val fixtures = mapOf(
      "finance-dashboard-2026-10" to """{"accounts":[],"transactions":[],"categories":[],"items":[],"lastConnectorRun":null}""",
      "projects-dashboard" to """{"githubDays":[],"githubRepositories":[],"githubCommitHours":[],"projects":[],"projectMetrics":[],"lastConnectorRun":null}""",
    )
    fixtures.forEach { (key, fixture) ->
      val (rows, summary) = project(key, fixture)
      assertEquals(listOf("remote_cache"), rows.map { it.first })
      assertEquals(JsonPrimitive("exported"), rows.single().second["status"])
      assertEquals(key, summary.coverage.key)
      assertEquals(fetchedAt, summary.coverage.fetchedAt)
      assertTrue(summary.coverage.observedRanges.values.all { it == null })
    }
  }

  @Test
  fun `chave desconhecida nao interpreta json e emite somente indice unsupported`() {
    val (rows, summary) = project("future-cache", "not-json-$sentinel")
    assertEquals(listOf("remote_cache"), rows.map { it.first })
    assertEquals(JsonPrimitive("unknown"), rows.single().second["kind"])
    assertEquals(JsonPrimitive("unsupported"), rows.single().second["status"])
    assertEquals(1L, summary.exclusions[ExportExclusion.UNSUPPORTED_CACHES])
  }

  @Test
  fun `campos extras em qualquer nivel e stats nao inteiros sao omitidos com contagem sem valor ou nome livre`() {
    val root = Json.parseToJsonElement(finance).jsonObject
    val account = root.getValue("accounts").jsonArray.single().jsonObject
    val run = root.getValue("lastConnectorRun").jsonObject
    val stats = JsonObject(mapOf("items" to JsonPrimitive(1), "accounts" to JsonPrimitive(sentinel), "deleted" to JsonPrimitive(1.5), sentinel to JsonPrimitive(sentinel)))
    val changed = JsonObject(root + mapOf(
      sentinel to JsonPrimitive(sentinel),
      "accounts" to JsonArray(listOf(JsonObject(account + (sentinel to JsonPrimitive(sentinel))))),
      "lastConnectorRun" to JsonObject(run + ("stats" to stats)),
    ))
    val (rows, summary) = project("finance-dashboard-2026-10", changed.toString())
    assertEquals(Json.parseToJsonElement("""{"items":1}"""), rows.row("connector_runs")["stats"])
    assertEquals(5L, summary.exclusions[ExportExclusion.UNKNOWN_FIELDS])
    assertFalse(summary.toString().contains(sentinel))
  }

  @Test
  fun `json invalido campo obrigatorio ausente e tipo obrigatorio invalido interrompem sem indice exportado`() {
    val invalid = listOf("{", "null", "[]", "{}", finance.replace("\"name\":\"Conta 💰\",", ""),
      finance.replace("\"pending\":true", "\"pending\":\"true\""),
      finance.replace("\"amount_cents\":0", "\"amount_cents\":0.5"),
      projects.replace("\"hour_utc\":23", "\"hour_utc\":\"23\""),
      projects.replace("\"day\":\"2026-01-01\"", "\"day\":\"invalid\""))
    invalid.forEach { fixture ->
      val emitted = mutableListOf<Pair<String, JsonObject>>()
      val key = if (fixture.contains("githubDays")) "projects-dashboard" else "finance-dashboard-2026-10"
      assertThrows(IllegalArgumentException::class.java) {
        CachedExportProjection.project(RemoteCacheEntity(key, fixture, fetchedAt)) { dataset, row -> emitted += dataset to row }
      }
      assertFalse(emitted.any { (name, row) -> name == "remote_cache" && row["status"] == JsonPrimitive("exported") })
    }
  }
}
