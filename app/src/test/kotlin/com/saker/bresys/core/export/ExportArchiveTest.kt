package com.saker.bresys.core.export

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipFile

class ExportArchiveTest {
  @get:Rule val temporaryFolder = TemporaryFolder()
  private val entryNames = exportTestDatasets.map { "$it.csv" } + "manifest.json"

  private fun source(rows: Map<String, List<JsonObject>>, calls: MutableMap<String, Int>): (String, (JsonObject) -> Unit) -> Unit =
    { dataset, emit ->
      calls[dataset] = calls.getOrDefault(dataset, 0) + 1
      check(calls.getValue(dataset) == 1) { "Dataset consumido novamente: $dataset" }
      rows[dataset].orEmpty().forEach(emit)
    }

  private fun checkCrc(zip: ZipFile) {
    zip.entries().asSequence().forEach { entry ->
      val crc = CRC32()
      var size = 0L
      zip.getInputStream(entry).use { input ->
        val buffer = ByteArray(65536)
        while (true) {
          val count = input.read(buffer)
          if (count < 0) break
          crc.update(buffer, 0, count)
          size += count
        }
      }
      assertEquals(entry.name, entry.crc, crc.value)
      assertEquals(entry.name, entry.size, size)
    }
  }

  @Test
  fun `driver JSON vazio consome cada dataset uma vez e escreve todos arrays vazios`() {
    val file = temporaryFolder.newFile("empty.json")
    val calls = mutableMapOf<String, Int>()
    file.outputStream().use { ExportArchive.writeJson(it, exportTestMetadata(), source(emptyMap(), calls)) }
    val text = file.readText(Charsets.UTF_8)
    assertFalse(text.startsWith("\uFEFF"))
    val root = Json.parseToJsonElement(text).jsonObject
    assertEquals(exportTestDatasets.associateWith { 1 }, calls)
    assertEquals(exportTestDatasets, root.getValue("data").jsonObject.keys.toList())
    root.getValue("data").jsonObject.values.forEach { assertEquals(JsonArray(emptyList()), it) }
    assertEquals(exportTestDatasets, root.getValue("row_counts").jsonObject.keys.toList())
    assertTrue(root.getValue("row_counts").jsonObject.values.all { it.jsonPrimitive.long == 0L })
  }

  @Test
  fun `banco vazio gera ZIP com dezenove nomes fixos CRC valido e CSVs somente com cabecalho`() {
    val file = temporaryFolder.newFile("empty.zip")
    val calls = mutableMapOf<String, Int>()
    file.outputStream().use { ExportArchive.writeZip(it, exportTestMetadata(), source(emptyMap(), calls)) }
    assertEquals(exportTestDatasets.associateWith { 1 }, calls)
    ZipFile(file).use { zip ->
      assertEquals(entryNames, zip.entries().asSequence().map { it.name }.toList())
      assertEquals(19, zip.size())
      checkCrc(zip)
      ExportContract.datasets.forEach { dataset ->
        val bytes = zip.getInputStream(zip.getEntry("${dataset.name}.csv")).use { it.readBytes() }
        assertArrayEquals(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()), bytes.take(3).toByteArray())
        val text = bytes.toString(Charsets.UTF_8)
        assertEquals(1, text.count { it == '\uFEFF' })
        assertEquals(listOf(dataset.columns.map { it.name }), parseExportTestCsv(text))
        assertTrue(text.endsWith("\r\n"))
      }
      val manifest = zip.getInputStream(zip.getEntry("manifest.json")).bufferedReader(Charsets.UTF_8).use { it.readText() }
      assertFalse(manifest.startsWith("\uFEFF"))
      val root = Json.parseToJsonElement(manifest).jsonObject
      assertFalse(root.containsKey("data"))
      assertTrue(root.getValue("row_counts").jsonObject.values.all { it.jsonPrimitive.long == 0L })
    }
  }

  @Test
  fun `ZIP e JSON representam mesma captura contagens e valores segundo convencoes CSV`() {
    val title = "ação, \"água\"\r\n💧"
    val row = exportTestEventRow("../not-an-entry", JsonPrimitive(title))
    val rows = mapOf("events" to listOf(row, row))
    val metadata = exportTestMetadata(mapOf("events" to 2L))
    val jsonFile = temporaryFolder.newFile("small.json")
    val zipFile = temporaryFolder.newFile("small.zip")
    jsonFile.outputStream().use { ExportArchive.writeJson(it, metadata, source(rows, mutableMapOf())) }
    zipFile.outputStream().use { ExportArchive.writeZip(it, metadata, source(rows, mutableMapOf())) }
    val root = Json.parseToJsonElement(jsonFile.readText(Charsets.UTF_8)).jsonObject
    assertFalse(jsonFile.readText(Charsets.UTF_8).startsWith("\uFEFF"))
    assertEquals(listOf(row, row), root.getValue("data").jsonObject.getValue("events").jsonArray)
    assertEquals(2L, root.getValue("row_counts").jsonObject.values.sumOf { it.jsonPrimitive.long })
    ZipFile(zipFile).use { zip ->
      assertEquals(entryNames, zip.entries().asSequence().map { it.name }.toList())
      checkCrc(zip)
      val csv = zip.getInputStream(zip.getEntry("events.csv")).bufferedReader(Charsets.UTF_8).use { it.readText() }
      val records = parseExportTestCsv(csv)
      assertEquals(3, records.size)
      assertEquals(title, records[1][4])
      assertEquals("../not-an-entry", records[1][0])
      assertEquals("-9007199254740993", records[1][5])
      assertEquals("\\N", records[1][6])
      assertEquals("[]", records[1][8])
      assertEquals(records[1], records[2])
      val manifest = Json.parseToJsonElement(zip.getInputStream(zip.getEntry("manifest.json")).bufferedReader(Charsets.UTF_8).use { it.readText() }).jsonObject
      root.filterKeys { it != "data" }.forEach { (key, value) -> assertEquals(key, value, manifest[key]) }
      exportTestDatasets.forEach { name ->
        val data = zip.getInputStream(zip.getEntry("$name.csv")).bufferedReader(Charsets.UTF_8).use { it.readText() }
        assertEquals(manifest.getValue("row_counts").jsonObject.getValue(name).jsonPrimitive.long, (parseExportTestCsv(data).size - 1).toLong())
      }
    }
  }

  private class CountingOutput(output: OutputStream) : FilterOutputStream(output) {
    var written = 0L
    override fun write(value: Int) { out.write(value); written++ }
    override fun write(buffer: ByteArray, offset: Int, length: Int) {
      out.write(buffer, offset, length)
      written += length
    }
  }

  @Test
  fun `cem mil eventos em paginas de ate 256 sao consumidos uma vez com escrita antes do fim para JSON e ZIP`() {
    for (zipFormat in listOf(false, true)) {
      val file = temporaryFolder.newFile(if (zipFormat) "large.zip" else "large.json")
      var generated = 0
      var largestPage = 0
      val calls = mutableMapOf<String, Int>()
      val template = exportTestEventRow()
      CountingOutput(file.outputStream()).use { output ->
        val reader: (String, (JsonObject) -> Unit) -> Unit = { dataset, emit ->
          assertTrue(dataset in exportTestDatasets)
          calls[dataset] = calls.getOrDefault(dataset, 0) + 1
          check(calls.getValue(dataset) == 1) { "Fonte só pode ser consumida uma vez" }
          if (dataset == "events") {
            var previousCheckpoint = output.written
            while (generated < 100000) {
              if (generated > 0 && generated % 8192 == 0) {
                assertTrue("A escrita precisa avançar durante o consumo da fonte", output.written > previousCheckpoint)
                previousCheckpoint = output.written
              }
              val pageSize = minOf(256, 100000 - generated)
              val page = List(pageSize) { offset ->
                val index = generated + offset
                JsonObject(template + mapOf("id" to JsonPrimitive(index.toString().padStart(6, '0')),
                  "title" to JsonPrimitive("linha $index ${index.toLong() * 104729}")))
              }
              largestPage = maxOf(largestPage, page.size)
              page.forEach { row -> emit(row); generated++ }
            }
          }
        }
        val metadata = exportTestMetadata(mapOf("events" to 100000L))
        if (zipFormat) ExportArchive.writeZip(output, metadata, reader)
        else ExportArchive.writeJson(output, metadata, reader)
      }
      assertEquals(100000, generated)
      assertEquals(256, largestPage)
      assertEquals(exportTestDatasets.associateWith { 1 }, calls)
      assertTrue(file.length() > 0)
      if (zipFormat) {
        ZipFile(file).use { zip ->
          checkCrc(zip)
          assertEquals(entryNames, zip.entries().asSequence().map { it.name }.toList())
          zip.getInputStream(zip.getEntry("events.csv")).bufferedReader(Charsets.UTF_8).use { reader ->
            assertEquals("id", parseExportTestCsv(reader.readLine() + "\r\n").single().first())
            var count = 0
            while (true) {
              val line = reader.readLine() ?: break
              val cells = parseExportTestCsv(line + "\r\n").single()
              assertEquals(count.toString().padStart(6, '0'), cells[0])
              assertEquals("linha $count ${count.toLong() * 104729}", cells[4])
              count++
            }
            assertEquals(100000, count)
          }
          val manifest = Json.parseToJsonElement(zip.getInputStream(zip.getEntry("manifest.json")).bufferedReader(Charsets.UTF_8).use { it.readText() }).jsonObject
          assertEquals(100000L, manifest.getValue("row_counts").jsonObject.getValue("events").jsonPrimitive.long)
        }
      } else {
        // Busca incremental de tokens de ID; não carrega nem parseia o pacote grande.
        val token = "\"id\":\""
        var matched = 0
        var count = 0
        file.bufferedReader(Charsets.UTF_8).use { reader ->
          val buffer = CharArray(65536)
          while (true) {
            val size = reader.read(buffer)
            if (size < 0) break
            for (index in 0 until size) {
              val char = buffer[index]
              matched = if (char == token[matched]) matched + 1 else if (char == token[0]) 1 else 0
              if (matched == token.length) { count++; matched = 0 }
            }
          }
        }
        assertEquals(100000, count)
      }
    }
  }

  @Test
  fun `falha de escrita e falha da fonte propagam sem retornar sucesso`() {
    val failure = IOException("Falha sintética")
    val output = object : OutputStream() {
      override fun write(value: Int) { throw failure }
      override fun write(buffer: ByteArray, offset: Int, length: Int) { throw failure }
    }
    for (zipFormat in listOf(false, true)) {
      val thrown = assertThrows(IOException::class.java) {
        if (zipFormat) ExportArchive.writeZip(output, exportTestMetadata(), source(emptyMap(), mutableMapOf()))
        else ExportArchive.writeJson(output, exportTestMetadata(), source(emptyMap(), mutableMapOf()))
      }
      assertSame(failure, thrown)
      val file = temporaryFolder.newFile()
      val sourceFailure = IllegalArgumentException("Fonte inválida sintética")
      file.outputStream().use { stream ->
        val reader: (String, (JsonObject) -> Unit) -> Unit = { _, _ -> throw sourceFailure }
        val thrownSource = assertThrows(IllegalArgumentException::class.java) {
          if (zipFormat) ExportArchive.writeZip(stream, exportTestMetadata(), reader)
          else ExportArchive.writeJson(stream, exportTestMetadata(), reader)
        }
        assertSame(sourceFailure, thrownSource)
      }
    }
  }
}
