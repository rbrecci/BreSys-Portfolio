package com.saker.bresys.core.export

import com.saker.bresys.core.data.BreSysDatabase
import java.time.Instant

data class ExportColumn(
  val name: String,
  val type: String,
  val nullable: Boolean = false,
  val properties: List<ExportColumn> = emptyList(),
  val items: ExportColumn? = null,
  val additionalProperties: ExportColumn? = null,
  val variants: Map<String, List<ExportColumn>> = emptyMap(),
  val required: Boolean = true,
)

data class ExportDataset(val name: String, val columns: List<ExportColumn>)

enum class ExportExclusion(val code: String, val description: String) {
  FREE_DIAGNOSTICS(
    "free_diagnostics",
    "Diagnóstico livre omitido: sync_queue.last_error, items.error, lastConnectorRun.error, stats.failures e stats.repoErrors.",
  ),
  UNKNOWN_FIELDS("unknown_fields", "Campos desconhecidos ou contadores de stats não inteiros omitidos, sem nomes ou valores livres."),
  UNSUPPORTED_CACHES("unsupported_caches", "Caches não suportados aparecem somente no índice remote_cache, sem conteúdo bruto."),
  REMOTE_UNAVAILABLE("remote_unavailable", "Histórico e campos remotos não baixados não estão disponíveis nesta captura local."),
}

data class ObservedRange(val min: String, val max: String)

data class CacheCoverage(
  val key: String,
  val fetchedAt: Instant,
  val kind: String,
  val status: String,
  val observedRanges: Map<String, ObservedRange?> = emptyMap(),
)

data class ExportCoverage(val snapshotAt: Instant, val caches: List<CacheCoverage> = emptyList())

data class ExportMetadata(
  val generatedAt: Instant,
  val rowCounts: Map<String, Long>,
  val coverage: ExportCoverage = ExportCoverage(generatedAt),
  val exclusions: Map<ExportExclusion, Long> = emptyMap(),
)

object ExportContract {
  const val FORMAT = "bresys-local-export"
  const val FORMAT_VERSION = 1
  const val ROOM_SCHEMA_VERSION = BreSysDatabase.SCHEMA_VERSION
  const val SCOPE = "local"
  const val SERVER_COMPLETE = false
  const val COVERAGE_SOURCE = "room"
  const val REMOTE_HISTORY = "not_requested"
  const val COVERAGE_DESCRIPTION = "Exporta os dados deste aparelho. Finanças e GitHub incluem apenas o que já foi baixado. O histórico completo do servidor não está incluído. Intervalos observados não garantem ausência de lacunas. Cache ausente não significa servidor vazio."
  const val CSV_TEXT_RULE = "Nulo é \\N sem aspas; string vazia é delimitada. Texto iniciado por contrabarra duplica a primeira contrabarra. Texto iniciado por apóstrofo recebe outro apóstrofo. Texto iniciado por =, +, -, @, tab, CR ou LF, inclusive após espaços, recebe apóstrofo. Aplicar contrabarra, proteção textual e escape CSV nesta ordem. Compostos são JSON compacto; inteiros negativos não recebem apóstrofo."
  const val CSV_IMPORT_INSTRUCTIONS = "No Excel, use Dados > De Texto/CSV, escolha UTF-8 e vírgula. Importe IDs, datas e textos como texto para conservar os bytes. Valores monetários são inteiros em centavos. Nulo usa \\N sem aspas e texto literal iniciado por contrabarra duplica a primeira contrabarra. O apóstrofo protege texto contra fórmula; um apóstrofo original é duplicado. BOM resolve a codificação, não a precisão numérica da planilha. O JSON preserva os valores sem convenções de célula."

  val schedule = ExportColumn("schedule", "object", properties = listOf(
    ExportColumn("every_minutes", "int64", nullable = true),
    ExportColumn("from", "string"),
    ExportColumn("to", "string"),
    ExportColumn("at_times", "array", items = ExportColumn("item", "string")),
  ))

  val events = ExportDataset("events", listOf(
    ExportColumn("id", "string"),
    ExportColumn("occurred_at", "instant"),
    ExportColumn("type", "string"),
    ExportColumn("source", "string"),
    ExportColumn("title", "string", nullable = true),
    ExportColumn("amount_cents", "int64", nullable = true),
    ExportColumn("quantity", "number", nullable = true),
    ExportColumn("unit", "string", nullable = true),
    ExportColumn("tags", "array", items = ExportColumn("item", "string")),
    ExportColumn("raw_text", "string", nullable = true),
    ExportColumn("confidence", "number", nullable = true),
    ExportColumn("status", "string"),
    ExportColumn("external_id", "string", nullable = true),
    ExportColumn("dedupe_key", "string", nullable = true),
    ExportColumn("metadata", "object", additionalProperties = ExportColumn("value", "string")),
    ExportColumn("created_at", "instant"),
    ExportColumn("updated_at", "instant"),
  ))

  val reminders = ExportDataset("reminders", listOf(
    ExportColumn("id", "string"),
    ExportColumn("name", "string"),
    ExportColumn("kind", "string"),
    ExportColumn("enabled", "boolean"),
    schedule,
    ExportColumn("vibration_pattern", "array", items = ExportColumn("item", "int64")),
    ExportColumn("silent_windows", "array", items = ExportColumn("item", "object", properties = listOf(
      ExportColumn("from", "string"), ExportColumn("to", "string"),
    ))),
    ExportColumn("escalate", "boolean"),
    ExportColumn("skip_after_ignored", "int64"),
    ExportColumn("step_quantity", "number"),
    ExportColumn("step_unit", "string"),
    ExportColumn("daily_target", "number", nullable = true),
    ExportColumn("channel_id", "string"),
  ))

  val reminderLogs = ExportDataset("reminder_logs", listOf(
    ExportColumn("id", "string"),
    ExportColumn("reminder_id", "string"),
    ExportColumn("scheduled_at", "instant"),
    ExportColumn("fired_at", "instant", nullable = true),
    ExportColumn("acted_at", "instant", nullable = true),
    ExportColumn("outcome", "string", nullable = true),
    ExportColumn("event_id", "string", nullable = true),
  ))

  val items = ExportDataset("items", listOf(
    ExportColumn("id", "string"),
    ExportColumn("kind", "string"),
    ExportColumn("title", "string"),
    ExportColumn("data", "object", additionalProperties = ExportColumn("value", "string")),
    ExportColumn("due_on", "date", nullable = true),
    ExportColumn("repeat", "string"),
    ExportColumn("repeat_every", "int64", nullable = true),
    ExportColumn("notify_days_before", "int64", nullable = true),
    ExportColumn("project_slug", "string", nullable = true),
    ExportColumn("archived_at", "instant", nullable = true),
    ExportColumn("created_at", "instant"),
    ExportColumn("updated_at", "instant"),
  ))

  val rules = ExportDataset("rules", listOf(
    ExportColumn("id", "string"),
    ExportColumn("name", "string"),
    ExportColumn("enabled", "boolean"),
    ExportColumn("priority", "int64"),
    ExportColumn("match", "object", properties = listOf(
      ExportColumn("merchant_equals", "string"), ExportColumn("direction", "string"),
    )),
    ExportColumn("action", "object", properties = listOf(ExportColumn("set_category", "string"))),
    ExportColumn("created_at", "instant"),
    ExportColumn("updated_at", "instant"),
    ExportColumn("sync_state", "string", nullable = true),
  ))

  val syncQueue = ExportDataset("sync_queue", listOf(
    ExportColumn("id", "int64"),
    ExportColumn("entity", "string"),
    ExportColumn("entity_id", "string"),
    ExportColumn("operation", "string"),
    ExportColumn("payload", "object", variants = mapOf(
      "events" to events.columns.map(::optionalPayloadColumn),
      "reminders" to reminders.columns.map(::optionalPayloadColumn),
      "reminder_logs" to reminderLogs.columns.map(::optionalPayloadColumn),
      "items" to items.columns.map(::optionalPayloadColumn),
      "rules" to rules.columns.filter { it.name != "updated_at" && it.name != "sync_state" }.map(::optionalPayloadColumn),
      "transactions" to listOf(
        ExportColumn("category_id", "string", required = false),
        ExportColumn("category_source", "string", required = false),
        ExportColumn("essential", "boolean", required = false),
      ),
    )),
    ExportColumn("state", "string"),
    ExportColumn("attempts", "int64"),
    ExportColumn("queued_at", "instant"),
  ))

  private fun optionalPayloadColumn(column: ExportColumn): ExportColumn = column.copy(
    required = false,
    properties = column.properties.map(::optionalPayloadColumn),
    items = column.items?.let(::optionalPayloadColumn),
  )

  val remoteCache = ExportDataset("remote_cache", listOf(
    ExportColumn("key", "string"), ExportColumn("fetched_at", "instant"),
    ExportColumn("kind", "string"), ExportColumn("status", "string"),
  ))

  private val cachePrefix = listOf(ExportColumn("cache_key", "string"), ExportColumn("cache_fetched_at", "instant"))

  val accounts = ExportDataset("accounts", cachePrefix + listOf(
    ExportColumn("id", "string"), ExportColumn("name", "string"), ExportColumn("type", "string"),
    ExportColumn("balance_cents", "int64", nullable = true),
    ExportColumn("credit_limit_cents", "int64", nullable = true), ExportColumn("due_day", "int64", nullable = true),
  ))

  val transactions = ExportDataset("transactions", cachePrefix + listOf(
    ExportColumn("id", "string"), ExportColumn("account_id", "string", nullable = true),
    ExportColumn("occurred_at", "instant"), ExportColumn("amount_cents", "int64"),
    ExportColumn("description", "string", nullable = true), ExportColumn("merchant", "string", nullable = true),
    ExportColumn("category_id", "string", nullable = true), ExportColumn("pluggy_category", "string", nullable = true),
    ExportColumn("pending", "boolean"), ExportColumn("recurring", "boolean", nullable = true),
  ))

  val categories = ExportDataset("categories", cachePrefix + listOf(
    ExportColumn("id", "string"), ExportColumn("slug", "string"), ExportColumn("name", "string"), ExportColumn("essential", "boolean"),
  ))

  val pluggyItems = ExportDataset("pluggy_items", cachePrefix + listOf(
    ExportColumn("id", "string"), ExportColumn("institution", "string", nullable = true),
    ExportColumn("status", "string", nullable = true), ExportColumn("last_synced_at", "instant", nullable = true),
  ))

  val githubDays = ExportDataset("github_days", cachePrefix + listOf(
    ExportColumn("day", "date"), ExportColumn("count", "int64"),
  ))

  val githubRepos = ExportDataset("github_repos", cachePrefix + listOf(
    ExportColumn("name_with_owner", "string"), ExportColumn("is_private", "boolean"),
    ExportColumn("language", "string", nullable = true), ExportColumn("pushed_at", "instant", nullable = true),
    ExportColumn("last_commit_at", "instant", nullable = true),
  ))

  val githubCommitHours = ExportDataset("github_commit_hours", cachePrefix + listOf(
    ExportColumn("day", "date"), ExportColumn("hour_utc", "int64"), ExportColumn("count", "int64"),
  ))

  val projects = ExportDataset("projects", cachePrefix + listOf(
    ExportColumn("id", "string"), ExportColumn("name", "string"), ExportColumn("slug", "string"),
    ExportColumn("kind", "string"), ExportColumn("repo", "string", nullable = true), ExportColumn("pinned", "boolean"),
  ))

  val metrics = ExportColumn("metrics", "object", properties = listOf(
    ExportColumn("counters", "array", items = ExportColumn("item", "object", properties = listOf(
      ExportColumn("label", "string"), ExportColumn("count", "int64"),
    ))),
    ExportColumn("pending", "array", items = ExportColumn("item", "object", properties = listOf(
      ExportColumn("label", "string"),
      ExportColumn("items", "array", items = ExportColumn("item", "object", properties = listOf(
        ExportColumn("text", "string"), ExportColumn("state", "string"),
      ))),
    ))),
    ExportColumn("next", "object", nullable = true, properties = listOf(
      ExportColumn("label", "string"), ExportColumn("value", "int64"),
    )),
    ExportColumn("status", "object", nullable = true, properties = listOf(
      ExportColumn("state", "string"), ExportColumn("updated", "string"),
      ExportColumn("phase", "string"), ExportColumn("summary", "string"),
      ExportColumn("progress", "array", items = ExportColumn("item", "string")),
      ExportColumn("next", "array", items = ExportColumn("item", "string")),
    )),
    ExportColumn("recent_commits", "array", items = ExportColumn("item", "object", properties = listOf(
      ExportColumn("sha", "string"), ExportColumn("message", "string"), ExportColumn("body", "string"),
      ExportColumn("date", "instant"),
      ExportColumn("files", "array", items = ExportColumn("item", "object", properties = listOf(
        ExportColumn("path", "string"), ExportColumn("additions", "int64"), ExportColumn("deletions", "int64"),
      ))),
      ExportColumn("files_total", "int64"), ExportColumn("additions", "int64"), ExportColumn("deletions", "int64"),
    ))),
  ))

  val projectMetrics = ExportDataset("project_metrics", cachePrefix + listOf(
    ExportColumn("project_id", "string"), ExportColumn("day", "date"), metrics,
  ))

  val connectorRuns = ExportDataset("connector_runs", cachePrefix + listOf(
    ExportColumn("id", "string"), ExportColumn("connector", "string"), ExportColumn("started_at", "instant"),
    ExportColumn("finished_at", "instant", nullable = true), ExportColumn("status", "string"),
    ExportColumn("stats", "object", properties = listOf(
      ExportColumn("days", "int64", required = false), ExportColumn("repos", "int64", required = false),
      ExportColumn("commits", "int64", required = false), ExportColumn("hours", "int64", required = false),
      ExportColumn("projects", "int64", required = false), ExportColumn("commits_without_author", "int64", required = false),
      ExportColumn("items", "int64", required = false), ExportColumn("accounts", "int64", required = false),
      ExportColumn("transactions", "int64", required = false), ExportColumn("events", "int64", required = false),
      ExportColumn("categorized", "int64", required = false), ExportColumn("deleted", "int64", required = false),
    )),
  ))

  val transactionCategoryOverrides = ExportDataset("transaction_category_overrides", listOf(
    ExportColumn("transaction_id", "string"), ExportColumn("category_id", "string"),
    ExportColumn("category_slug", "string"), ExportColumn("category_name", "string"),
    ExportColumn("essential", "boolean"), ExportColumn("queue_entry_id", "int64"),
    ExportColumn("updated_at", "instant"), ExportColumn("sync_state", "string", nullable = true),
  ))

  val datasets = listOf(
    events, reminders, reminderLogs, items, rules, syncQueue, remoteCache, accounts, transactions, categories,
    pluggyItems, githubDays, githubRepos, githubCommitHours, projects, projectMetrics, connectorRuns,
    transactionCategoryOverrides,
  )
}
