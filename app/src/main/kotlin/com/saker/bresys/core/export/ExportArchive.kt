package com.saker.bresys.core.export

import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.json.JsonObject

object ExportArchive {
  fun writeJson(
    output: OutputStream,
    metadata: ExportMetadata,
    readRows: (String, (JsonObject) -> Unit) -> Unit,
  ) {
    val writer = output.bufferedWriter(Charsets.UTF_8)
    writer.write(JsonExportWriter.header(metadata))
    ExportContract.datasets.forEachIndexed { index, dataset ->
      writer.write(JsonExportWriter.datasetStart(dataset.name, index == 0))
      var first = true
      readRows(dataset.name) { row ->
        writer.write(JsonExportWriter.row(row, first))
        first = false
      }
      writer.write(JsonExportWriter.datasetEnd())
    }
    writer.write(JsonExportWriter.footer())
    writer.flush()
  }

  fun writeZip(
    output: OutputStream,
    metadata: ExportMetadata,
    readRows: (String, (JsonObject) -> Unit) -> Unit,
  ) {
    ZipOutputStream(output).use { zip ->
      val writer = zip.bufferedWriter(Charsets.UTF_8)
      ExportContract.datasets.forEach { dataset ->
        zip.putNextEntry(ZipEntry("${dataset.name}.csv").apply { time = 0L })
        writer.write(CsvExportWriter.csvHeader(dataset))
        readRows(dataset.name) { row -> writer.write(CsvExportWriter.csvRow(dataset, row)) }
        writer.flush()
        zip.closeEntry()
      }
      zip.putNextEntry(ZipEntry("manifest.json").apply { time = 0L })
      writer.write(JsonExportWriter.manifest(metadata))
      writer.flush()
      zip.closeEntry()
    }
  }
}
