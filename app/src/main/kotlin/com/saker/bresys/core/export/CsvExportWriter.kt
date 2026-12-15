package com.saker.bresys.core.export

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

object CsvExportWriter {
  fun csvHeader(dataset: ExportDataset): String =
    "\uFEFF" + dataset.columns.joinToString(",") { quote(it.name) } + "\r\n"

  fun csvRow(dataset: ExportDataset, row: JsonObject): String = dataset.columns.joinToString(",") { column ->
    val value = row.getValue(column.name)
    if (value == JsonNull) "\\N" else {
      var text = if (column.type == "array" || column.type == "object") value.toString() else value.jsonPrimitive.content
      if (column.type == "string") {
        if (text.startsWith('\\')) text = "\\$text"
        val first = text.dropWhile { it == ' ' }.firstOrNull()
        if (text.startsWith('\'') || first in listOf('=', '+', '-', '@', '\t', '\r', '\n')) text = "'$text"
      }
      quote(text)
    }
  } + "\r\n"

  private fun quote(text: String): String = "\"${text.replace("\"", "\"\"")}\""
}
