package com.saker.bresys.core.export

import com.saker.bresys.core.data.RemoteCacheEntity
import java.time.Instant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

data class CacheProjectionSummary(
  val coverage: CacheCoverage,
  val exclusions: Map<ExportExclusion, Long> = emptyMap(),
)

object CachedExportProjection {
  fun project(cache: RemoteCacheEntity, emit: (String, JsonObject) -> Unit): CacheProjectionSummary {
    val kind = when {
      cache.key == "projects-dashboard" -> "projects"
      cache.key.matches(Regex("finance-dashboard-[0-9]{4}-(0[1-9]|1[0-2])")) -> "finance"
      else -> "unknown"
    }
    val status = if (kind == "unknown") "unsupported" else "exported"
    val ranges = linkedMapOf<String, ObservedRange?>()
    val exclusions = linkedMapOf<ExportExclusion, Long>()
    if (kind == "unknown") {
      exclusions[ExportExclusion.UNSUPPORTED_CACHES] = 1
    } else {
      val root = exportObject(cache.json)
      val groups = if (kind == "finance") listOf(
        "accounts" to ExportContract.accounts, "transactions" to ExportContract.transactions,
        "previousMonth" to ExportContract.transactions,
        "categories" to ExportContract.categories, "items" to ExportContract.pluggyItems,
      ) else listOf(
        "githubDays" to ExportContract.githubDays, "githubRepositories" to ExportContract.githubRepos,
        "githubCommitHours" to ExportContract.githubCommitHours, "projects" to ExportContract.projects,
        "projectMetrics" to ExportContract.projectMetrics,
      )
      val statsFields = if (kind == "finance") setOf("items", "accounts", "transactions", "events", "categorized", "deleted")
        else setOf("days", "repos", "commits", "hours", "projects", "commitsWithoutAuthor")
      val projection = ExportProjection(statsFields)
      projection.countExtras(root, groups.map { it.first }.toSet() + "lastConnectorRun" + "version")

      fun emitRow(dataset: ExportDataset, raw: JsonObject) {
        val row = buildJsonObject {
          put("cache_key", cache.key)
          put("cache_fetched_at", cache.fetchedAt.toString())
          projection.objectRow(raw, dataset.columns.drop(2), dataset.name).forEach { (key, value) -> put(key, value) }
        }
        val rangeColumn = when (dataset.name) {
          "transactions" -> "occurred_at"
          "github_days", "github_commit_hours", "project_metrics" -> "day"
          else -> null
        }
        if (rangeColumn != null) {
          val value = row.getValue(rangeColumn).jsonPrimitive.content
          val previous = ranges[dataset.name]
          fun compare(a: String, b: String): Int = if (rangeColumn == "occurred_at")
            Instant.parse(a).compareTo(Instant.parse(b)) else a.compareTo(b)
          ranges[dataset.name] = if (previous == null) ObservedRange(value, value) else ObservedRange(
            if (compare(value, previous.min) < 0) value else previous.min,
            if (compare(value, previous.max) > 0) value else previous.max,
          )
        }
        emit(dataset.name, row)
      }

      groups.forEach { (source, dataset) ->
        if (dataset.name in setOf("transactions", "github_days", "github_commit_hours", "project_metrics") && dataset.name !in ranges) ranges[dataset.name] = null
        val rows = root[source]
        if (rows == null && source == "previousMonth") return@forEach
        require(rows is JsonArray) { "Lista obrigatória inválida no cache." }
        rows.forEach { raw ->
          require(raw is JsonObject) { "Linha inválida no cache." }
          emitRow(dataset, raw)
        }
      }
      require(root.containsKey("lastConnectorRun")) { "Execução do conector ausente no cache." }
      val run = root.getValue("lastConnectorRun")
      if (run != JsonNull) {
        require(run is JsonObject) { "Execução do conector inválida no cache." }
        emitRow(ExportContract.connectorRuns, run)
      }
      if (projection.unknownFields > 0) exclusions[ExportExclusion.UNKNOWN_FIELDS] = projection.unknownFields
      if (projection.freeDiagnostics > 0) exclusions[ExportExclusion.FREE_DIAGNOSTICS] = projection.freeDiagnostics
    }
    emit("remote_cache", buildJsonObject {
      put("key", cache.key)
      put("fetched_at", cache.fetchedAt.toString())
      put("kind", kind)
      put("status", status)
    })
    return CacheProjectionSummary(CacheCoverage(cache.key, cache.fetchedAt, kind, status, ranges), exclusions)
  }
}
