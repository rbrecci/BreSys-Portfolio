package com.saker.bresys.core.export

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

internal fun exportTestEventRow(id: String = "001", title: JsonElement = JsonNull): JsonObject {
  val base = Json.parseToJsonElement("""{
    "id":"001","occurred_at":"2026-01-01T00:00:00Z","type":"sleep","source":"voice","title":null,
    "amount_cents":-9007199254740993,"quantity":null,"unit":null,"tags":[],"raw_text":"","confidence":null,
    "status":"pending","external_id":null,"dedupe_key":null,"metadata":{},
    "created_at":"2026-01-01T00:00:00Z","updated_at":"2026-01-01T00:00:00Z"
  }""").jsonObject
  return JsonObject(base + mapOf("id" to JsonPrimitive(id), "title" to title))
}

// Parser de teste independente do gerador; CRLF dentro de aspas pertence à célula.
internal fun parseExportTestCsv(text: String): List<List<String>> {
  val input = text.removePrefix("\uFEFF")
  val records = mutableListOf<List<String>>()
  val cells = mutableListOf<String>()
  val cell = StringBuilder()
  var quoted = false
  var index = 0
  while (index < input.length) {
    val char = input[index]
    when {
      char == '"' && quoted && index + 1 < input.length && input[index + 1] == '"' -> {
        cell.append('"')
        index++
      }
      char == '"' -> quoted = !quoted
      char == ',' && !quoted -> { cells += cell.toString(); cell.setLength(0) }
      char == '\r' && !quoted -> {
        require(index + 1 < input.length && input[index + 1] == '\n')
        cells += cell.toString()
        records += cells.toList()
        cells.clear()
        cell.setLength(0)
        index++
      }
      char == '\n' && !quoted -> error("Registro CSV sem CRLF")
      else -> cell.append(char)
    }
    index++
  }
  require(!quoted && cells.isEmpty() && cell.isEmpty())
  return records
}

class CsvExportWriterTest {
  private val schema = ExportContract.events

  private fun cell(value: JsonElement): String {
    val line = CsvExportWriter.csvRow(schema, exportTestEventRow(title = value))
    return parseExportTestCsv(line).single()[4]
  }

  @Test
  fun `cabecalho tem BOM unico aspas ordem fixa CRLF e nenhuma linha sep`() {
    val expected = "\uFEFF\"id\",\"occurred_at\",\"type\",\"source\",\"title\",\"amount_cents\",\"quantity\",\"unit\",\"tags\",\"raw_text\",\"confidence\",\"status\",\"external_id\",\"dedupe_key\",\"metadata\",\"created_at\",\"updated_at\"\r\n"
    assertEquals(expected, CsvExportWriter.csvHeader(schema))
    val bytes = CsvExportWriter.csvHeader(schema).toByteArray(Charsets.UTF_8)
    assertArrayEquals(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()), bytes.take(3).toByteArray())
    assertFalse(expected.contains("sep=,"))
    assertEquals(1, expected.count { it == '\uFEFF' })
  }

  @Test
  fun `virgula aspas CR LF CRLF acento e emoji sobrevivem ao parser independente`() {
    listOf("a,b", "a\"b", "a\rb", "a\nb", "a\r\nb", "ação 💧").forEach { value ->
      val row = CsvExportWriter.csvRow(schema, exportTestEventRow(title = JsonPrimitive(value)))
      assertTrue(row.endsWith("\r\n"))
      assertFalse(row.contains('\uFEFF'))
      assertTrue(row.contains("\"${value.replace("\"", "\"\"")}\""))
      assertEquals(value, parseExportTestCsv(row).single()[4])
    }
  }

  @Test
  fun `nulo nao delimitado string vazia e literal contrabarra N sao distintos`() {
    val nullRow = CsvExportWriter.csvRow(schema, exportTestEventRow(title = JsonNull))
    val emptyRow = CsvExportWriter.csvRow(schema, exportTestEventRow(title = JsonPrimitive("")))
    val literalRow = CsvExportWriter.csvRow(schema, exportTestEventRow(title = JsonPrimitive("\\N")))
    assertTrue(nullRow.contains(",\\N,\"-9007199254740993\","))
    assertTrue(emptyRow.contains(",\"\",\"-9007199254740993\","))
    assertTrue(literalRow.contains(",\"\\\\N\",\"-9007199254740993\","))
    assertEquals("\\N", cell(JsonNull))
    assertEquals("", cell(JsonPrimitive("")))
    assertEquals("\\\\N", cell(JsonPrimitive("\\N")))
  }

  @Test
  fun `contrabarra inicial duplica somente a primeira e apostrofo original recebe outro`() {
    mapOf("\\path\\tail" to "\\\\path\\tail", "\\\\two" to "\\\\\\two", "'nota" to "''nota", "'=1" to "''=1", "abc\\def" to "abc\\def").forEach { (value, expected) ->
      assertEquals(expected, cell(JsonPrimitive(value)))
    }
  }

  @Test
  fun `formulas textuais recebem apostrofo inclusive depois de espacos e controles`() {
    listOf("=1+1", "+cmd", "-42", "@SUM(A1)", "\ttext", "\rtext", "\ntext", "  =1", "  +1", "  -1", "  @f", "  \ttext", "  \rtext", "  \ntext").forEach { value ->
      assertEquals("Proteção para ${value.toByteArray().toList()}", "'$value", cell(JsonPrimitive(value)))
    }
    assertEquals("  normal", cell(JsonPrimitive("  normal")))
    assertEquals("texto =1", cell(JsonPrimitive("texto =1")))
  }

  @Test
  fun `inteiro negativo nao recebe apostrofo e compostos usam JSON compacto seguido de escape CSV`() {
    val tags = Json.parseToJsonElement("""["=formula","ação, 💧","\"quote\""]""")
    val metadata = Json.parseToJsonElement("""{"a":"001","z":"line\nnext"}""")
    val row = exportTestEventRow(title = JsonPrimitive("normal"))
    val cells = parseExportTestCsv(CsvExportWriter.csvRow(schema, JsonObject(row + mapOf("tags" to tags, "metadata" to metadata)))).single()
    assertEquals("-9007199254740993", cells[5])
    assertEquals(tags.toString(), cells[8])
    assertEquals(metadata.toString(), cells[14])
    assertEquals(tags, Json.parseToJsonElement(cells[8]))
    assertEquals(metadata, Json.parseToJsonElement(cells[14]))
    assertEquals("001", cells[0])
    assertEquals("2026-01-01T00:00:00Z", cells[1])
    assertEquals("", cells[9])
    assertEquals("\\N", cells[6])
  }

  @Test
  fun `agenda payload janelas metricas e stats usam JSON numa unica celula`() {
    val fields = listOf(
      ExportContract.reminders to mapOf("schedule" to "{\"every_minutes\":90,\"from\":\"08:00\",\"to\":\"22:00\",\"at_times\":[]}", "vibration_pattern" to "[0,100]", "silent_windows" to "[{\"from\":\"23:00\",\"to\":\"07:00\"}]"),
      ExportContract.syncQueue to mapOf("payload" to "{\"id\":\"old\",\"title\":\"=ação, 💧\"}"),
      ExportContract.projectMetrics to mapOf("metrics" to "{\"counters\":[{\"label\":\"a,b\",\"count\":1}],\"pending\":[],\"next\":null,\"status\":null,\"recent_commits\":[]}"),
      ExportContract.connectorRuns to mapOf("stats" to "{\"items\":1}"),
    )
    fields.forEach { (dataset, values) ->
      val row = JsonObject(dataset.columns.associate { column ->
        column.name to (values[column.name]?.let { Json.parseToJsonElement(it) } ?: when (column.type) {
          "int64", "number" -> JsonPrimitive(-1)
          "boolean" -> JsonPrimitive(false)
          "array" -> JsonArray(emptyList())
          "object" -> JsonObject(emptyMap())
          else -> JsonPrimitive("text")
        })
      })
      val parsed = parseExportTestCsv(CsvExportWriter.csvRow(dataset, row)).single()
      assertEquals(dataset.columns.size, parsed.size)
      values.forEach { (name, json) ->
        assertEquals(Json.parseToJsonElement(json).toString(), parsed[dataset.columns.indexOfFirst { it.name == name }])
      }
    }
  }
}
