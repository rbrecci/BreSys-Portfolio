package com.saker.bresys.core.export

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

object JsonExportWriter {
  fun header(metadata: ExportMetadata): String = envelope(metadata).toString().dropLast(1) + ",\"data\":{"
  fun datasetStart(dataset: String, firstDataset: Boolean): String =
    (if (firstDataset) "" else ",") + JsonPrimitive(dataset).toString() + ":["
  fun row(row: JsonObject, firstRow: Boolean): String = (if (firstRow) "" else ",") + row.toString()
  fun datasetEnd(): String = "]"
  fun footer(): String = "}}"
  fun manifest(metadata: ExportMetadata): String = buildJsonObject {
    envelope(metadata).forEach { (key, value) -> put(key, value) }
    put("csv", buildJsonObject {
      put("delimiter", ",")
      put("encoding", "UTF-8")
      put("bom", true)
      put("record_separator", "\r\n")
      put("null", "\\N")
      put("text_rule", ExportContract.CSV_TEXT_RULE)
      put("instructions", ExportContract.CSV_IMPORT_INSTRUCTIONS)
    })
  }.toString()

  private fun envelope(metadata: ExportMetadata): JsonObject = buildJsonObject {
    put("format", ExportContract.FORMAT)
    put("format_version", ExportContract.FORMAT_VERSION)
    put("generated_at", metadata.generatedAt.toString())
    put("room_schema_version", ExportContract.ROOM_SCHEMA_VERSION)
    put("scope", ExportContract.SCOPE)
    put("server_complete", ExportContract.SERVER_COMPLETE)
    put("schema", JsonArray(ExportContract.datasets.map { dataset -> buildJsonObject {
      put("name", dataset.name)
      put("columns", JsonArray(dataset.columns.map(::describe)))
    } }))
    put("coverage", buildJsonObject {
      put("source", ExportContract.COVERAGE_SOURCE)
      put("snapshot_at", metadata.coverage.snapshotAt.toString())
      put("remote_history", ExportContract.REMOTE_HISTORY)
      put("cache_absent", metadata.coverage.caches.isEmpty())
      if (metadata.coverage.caches.isEmpty()) put("observed_range", JsonNull)
      put("caches", JsonArray(metadata.coverage.caches.sortedBy { it.key }.map { cache -> buildJsonObject {
        put("key", cache.key)
        put("fetched_at", cache.fetchedAt.toString())
        put("kind", cache.kind)
        put("status", cache.status)
        put("observed_ranges", buildJsonObject {
          cache.observedRanges.toSortedMap().forEach { (name, range) ->
            put(name, range?.let { buildJsonObject {
              put("min", it.min)
              put("max", it.max)
            } } ?: JsonNull)
          }
        })
      } }))
      put("description", ExportContract.COVERAGE_DESCRIPTION)
    })
    put("exclusions", JsonArray(ExportExclusion.entries.map { exclusion -> buildJsonObject {
      put("reason", exclusion.code)
      put("description", exclusion.description)
      val count = metadata.exclusions[exclusion] ?: 0L
      require(count >= 0) { "Contagem de exclusão negativa." }
      put("count", count)
    } }))
    put("row_counts", buildJsonObject {
      ExportContract.datasets.forEach { dataset ->
        val count = metadata.rowCounts[dataset.name] ?: 0L
        require(count >= 0) { "Contagem de linhas negativa." }
        put(dataset.name, count)
      }
    })
  }

  private fun describe(column: ExportColumn): JsonObject = buildJsonObject {
    put("name", column.name)
    put("type", column.type)
    put("nullable", column.nullable)
    if (!column.required) put("required", false)
    if (column.properties.isNotEmpty()) put("properties", JsonArray(column.properties.map(::describe)))
    column.items?.let { put("items", describe(it)) }
    column.additionalProperties?.let { put("additional_properties", describe(it)) }
    if (column.variants.isNotEmpty()) put("variants", buildJsonObject {
      column.variants.forEach { (name, columns) -> put(name, JsonArray(columns.map(::describe))) }
    })
  }
}
