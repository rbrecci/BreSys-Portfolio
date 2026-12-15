package com.saker.bresys.core.export

import com.saker.bresys.core.data.SyncEntryEntity
import com.saker.bresys.core.data.SyncState
import com.saker.bresys.core.data.TransactionCategoryOverrideEntity
import com.saker.bresys.core.data.TransactionCategoryOverrideExportRow
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.zip.ZipFile
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class FinanceCategoryExportTest {
  @get:Rule val temporaryFolder = TemporaryFolder()
  private val dataset = "transaction_category_overrides"
  private val columns = listOf(
    "transaction_id", "category_id", "category_slug", "category_name", "essential", "queue_entry_id", "updated_at", "sync_state",
  )
  private val now = Instant.parse("2026-10-17T12:00:00Z")
  private val old = Instant.parse("2025-01-01T00:00:00Z")
  private val categoryName = "Alimentação, \"mercado\"\r\nfora de casa"
  private val secret = "SYNTHETIC_LAST_ERROR_SECRET"
  private val payload = """{"category_id":"category","category_source":"manual","essential":true}"""

  private fun choice(id: String, queueId: Long) = TransactionCategoryOverrideEntity(
    id, "category", "alimentacao", categoryName, true, queueId, old,
  )

  private fun queue(id: Long, transactionId: String, state: String) = SyncEntryEntity(
    id, "transactions", transactionId, "UPDATE", payload, state, 2, secret, old,
  )

  private fun safeQueue(entry: SyncEntryEntity) = SyncExportRow(
    entry.id, entry.entity, entry.entityId, entry.operation, entry.payload, entry.state, entry.attempts, entry.queuedAt,
  )

  @Test
  fun `dataset vazio aparece no JSON no schema nas contagens e no ZIP com cabecalho`() = runTest {
    for (format in ExportFormat.entries) {
      val exporter = LocalDataExporter({ capture ->
        capture { emit -> emit(ExportPage.TransactionCategoryOverrides(emptyList())) }
      }, temporaryFolder.newFolder(), Clock.fixed(now, ZoneOffset.UTC), StandardTestDispatcher(testScheduler))
      val artifact = exporter.prepare(format)
      assertEquals(0L, artifact.metadata.rowCounts[dataset])
      if (format == ExportFormat.JSON) {
        val root = Json.parseToJsonElement(artifact.file.readText()).jsonObject
        assertEquals(JsonArray(emptyList()), root.getValue("data").jsonObject[dataset])
        assertMetadata(root, 0L)
      } else ZipFile(artifact.file).use { zip ->
        assertEquals(19, zip.size())
        val csv = zip.getInputStream(zip.getEntry("$dataset.csv")).bufferedReader(Charsets.UTF_8).use { it.readText() }
        assertTrue(csv.startsWith("\uFEFF"))
        assertEquals(listOf(columns), parseExportTestCsv(csv))
        val manifest = zip.getInputStream(zip.getEntry("manifest.json")).bufferedReader().use { it.readText() }
        assertMetadata(Json.parseToJsonElement(manifest).jsonObject, 0L)
      }
      exporter.cleanup(artifact)
    }
  }

  @Test
  fun `escolhas antigas e estados reais da fila chegam ao JSON e CSV sem last_error`() = runTest {
    val queue = SyncState.entries.mapIndexed { index, state -> queue(index + 1L, "transaction-$index", state.name) }
    val choices = queue.map { TransactionCategoryOverrideExportRow(choice(it.entityId, it.id), it.state) } +
      TransactionCategoryOverrideExportRow(choice("transaction-missing-queue", 99), null)
    for (format in ExportFormat.entries) {
      var captured = false
      val exporter = LocalDataExporter({ capture ->
        assertFalse(captured)
        captured = true
        capture { emit ->
          emit(ExportPage.SyncQueue(queue.map(::safeQueue)))
          emit(ExportPage.TransactionCategoryOverrides(choices))
        }
      }, temporaryFolder.newFolder(), Clock.fixed(now, ZoneOffset.UTC), StandardTestDispatcher(testScheduler))
      val artifact = exporter.prepare(format)
      assertTrue(captured)
      assertTrue(artifact.metadata.coverage.caches.isEmpty())
      assertEquals(queue.size + 1L, artifact.metadata.rowCounts[dataset])
      assertEquals(queue.size.toLong(), artifact.metadata.rowCounts["sync_queue"])
      assertEquals(queue.size.toLong(), artifact.metadata.exclusions[ExportExclusion.FREE_DIAGNOSTICS])
      if (format == ExportFormat.JSON) {
        val text = artifact.file.readText()
        assertFalse(text.contains(secret))
        val root = Json.parseToJsonElement(text).jsonObject
        assertMetadata(root, queue.size + 1L)
        val data = root.getValue("data").jsonObject
        val rows = data.getValue(dataset).jsonArray
        assertEquals(queue.size + 1, rows.size)
        choices.zip(rows).forEach { (choice, value) ->
          val row = value.jsonObject
          assertEquals(columns, row.keys.toList())
          assertEquals(JsonPrimitive(choice.choice.transactionId), row["transaction_id"])
          assertEquals(JsonPrimitive("category"), row["category_id"])
          assertEquals(JsonPrimitive("alimentacao"), row["category_slug"])
          assertEquals(JsonPrimitive(categoryName), row["category_name"])
          assertEquals(JsonPrimitive(true), row["essential"])
          assertEquals(JsonPrimitive(choice.choice.queueEntryId), row["queue_entry_id"])
          assertEquals(JsonPrimitive(old.toString()), row["updated_at"])
          assertEquals(choice.syncState?.let(::JsonPrimitive) ?: JsonNull, row["sync_state"])
          assertFalse(row.containsKey("last_error"))
        }
        assertEquals(JsonArray(emptyList()), data["transactions"])
        val syncRows = data.getValue("sync_queue").jsonArray
        assertEquals(queue.size, syncRows.size)
        queue.zip(syncRows).forEach { (entry, value) -> assertQueue(entry, value.jsonObject) }
      } else ZipFile(artifact.file).use { zip ->
        zip.entries().asSequence().forEach { entry ->
          assertFalse(zip.getInputStream(entry).bufferedReader().use { it.readText() }.contains(secret))
        }
        val records = parseExportTestCsv(zip.getInputStream(zip.getEntry("$dataset.csv")).bufferedReader().use { it.readText() })
        assertEquals(columns, records.first())
        assertEquals(queue.size + 2, records.size)
        choices.zip(records.drop(1)).forEach { (choice, cells) ->
          assertEquals(listOf(
            choice.choice.transactionId, "category", "alimentacao", categoryName, "true",
            choice.choice.queueEntryId.toString(), old.toString(), choice.syncState ?: "\\N",
          ), cells)
        }
        val syncRows = parseExportTestCsv(zip.getInputStream(zip.getEntry("sync_queue.csv")).bufferedReader().use { it.readText() })
        assertEquals(queue.size + 1, syncRows.size)
        queue.zip(syncRows.drop(1)).forEach { (entry, cells) ->
          assertEquals(listOf(entry.id.toString(), "transactions", entry.entityId, "UPDATE"), cells.take(4))
          assertEquals(Json.parseToJsonElement(payload), Json.parseToJsonElement(cells[4]))
          assertEquals(listOf(entry.state, "2", old.toString()), cells.drop(5))
        }
        val manifest = zip.getInputStream(zip.getEntry("manifest.json")).bufferedReader().use { it.readText() }
        assertMetadata(Json.parseToJsonElement(manifest).jsonObject, queue.size + 1L)
      }
      exporter.cleanup(artifact)
    }
  }

  private fun assertQueue(entry: SyncEntryEntity, row: JsonObject) {
    assertEquals(JsonPrimitive(entry.id), row["id"])
    assertEquals(JsonPrimitive("transactions"), row["entity"])
    assertEquals(JsonPrimitive(entry.entityId), row["entity_id"])
    assertEquals(JsonPrimitive("UPDATE"), row["operation"])
    assertEquals(Json.parseToJsonElement(payload), row["payload"])
    assertEquals(JsonPrimitive(entry.state), row["state"])
    assertEquals(JsonPrimitive(2), row["attempts"])
    assertEquals(JsonPrimitive(old.toString()), row["queued_at"])
    assertFalse(row.containsKey("last_error"))
  }

  private fun assertMetadata(root: JsonObject, count: Long) {
    assertEquals(count, root.getValue("row_counts").jsonObject.getValue(dataset).jsonPrimitive.long)
    assertEquals(JsonPrimitive("local"), root["scope"])
    assertEquals(JsonPrimitive(false), root["server_complete"])
    assertEquals(JsonPrimitive(true), root.getValue("coverage").jsonObject["cache_absent"])
    val schema = root.getValue("schema").jsonArray.single { it.jsonObject["name"] == JsonPrimitive(dataset) }.jsonObject
    assertEquals(columns, schema.getValue("columns").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content })
    assertEquals(JsonPrimitive(true), schema.getValue("columns").jsonArray.last().jsonObject["nullable"])
  }
}
