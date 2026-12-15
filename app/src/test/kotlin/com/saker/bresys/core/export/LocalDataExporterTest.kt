package com.saker.bresys.core.export

import com.saker.bresys.core.data.EventEntity
import com.saker.bresys.core.data.ReminderEntity
import com.saker.bresys.core.data.ReminderLogEntity
import com.saker.bresys.core.data.ReminderSchedule
import com.saker.bresys.core.data.RemoteCacheEntity
import com.saker.bresys.core.data.RuleEntity
import com.saker.bresys.core.data.RuleExportRow
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.time.Clock
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneOffset
import java.util.zip.ZipFile
import kotlin.coroutines.ContinuationInterceptor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class LocalDataExporterTest {
  @get:Rule val temporaryFolder = TemporaryFolder()
  private val instant = Instant.parse("2026-10-15T12:34:56Z")
  private val clock = Clock.fixed(instant, ZoneOffset.UTC)

  private fun event(index: Int) = EventEntity(
    index.toString().padStart(6, '0'), instant, "sleep", "voice", "linha $index", -9007199254740993L,
    null, null, emptyList(), null, null, "pending", null, null, emptyMap(), instant, instant,
  )

  private fun remainingFiles(directory: File) = directory.walkTopDown().filter { it.isFile }.toList()

  private fun snapshot(rows: ExportSnapshotRows): suspend (suspend (ExportSnapshotRows) -> Unit) -> Unit =
    { capture -> capture(rows) }

  private suspend inline fun <reified T : Throwable> failure(noinline block: suspend () -> Unit): T {
    try {
      block()
    } catch (cause: Throwable) {
      assertTrue("Esperado ${T::class.java.simpleName}, recebido ${cause.javaClass.simpleName}", cause is T)
      return cause as T
    }
    throw AssertionError("A operação deveria falhar")
  }

  @Test
  fun `fila historica de lembrete conclui exportacao JSON e preserva a linha`() =
    checkHistoricalQueueExport(ExportFormat.JSON)

  @Test
  fun `fila historica de lembrete conclui exportacao CSV sem deslocar colunas`() =
    checkHistoricalQueueExport(ExportFormat.CSV_ZIP)

  private fun checkHistoricalQueueExport(format: ExportFormat) = runTest {
    val directory = temporaryFolder.newFolder()
    val payload = """{"id":"water","name":"Agua","kind":"water","enabled":true,
      "schedule":{"everyMinutes":5,"from":"08:00","to":"22:00","atTimes":[]},
      "vibration_pattern":[0,180,120,180],"silent_windows":[],"escalate":true,"skip_after_ignored":3}"""
    val expected = Json.parseToJsonElement(payload.replace("everyMinutes", "every_minutes").replace("atTimes", "at_times"))
    val queue = SyncExportRow(17, "reminders", "water", "INSERT", payload, "PENDING", 3, instant)
    val exporter = LocalDataExporter(snapshot { emit ->
      emit(ExportPage.SyncQueue(listOf(queue)))
    }, directory, clock, StandardTestDispatcher(testScheduler))
    val artifact = exporter.prepare(format)
    assertEquals(1L, artifact.metadata.rowCounts["sync_queue"])
    assertEquals(0L, artifact.metadata.exclusions[ExportExclusion.UNKNOWN_FIELDS])
    assertEquals(listOf(artifact.file), remainingFiles(directory))
    if (format == ExportFormat.JSON) {
      val root = Json.parseToJsonElement(artifact.file.readText(Charsets.UTF_8)).jsonObject
      val row = root.getValue("data").jsonObject.getValue("sync_queue").jsonArray.single().jsonObject
      assertEquals(17L, row.getValue("id").jsonPrimitive.long)
      assertEquals("reminders", row.getValue("entity").jsonPrimitive.content)
      assertEquals("water", row.getValue("entity_id").jsonPrimitive.content)
      assertEquals("INSERT", row.getValue("operation").jsonPrimitive.content)
      assertEquals(expected, row.getValue("payload"))
      assertEquals("PENDING", row.getValue("state").jsonPrimitive.content)
      assertEquals(3L, row.getValue("attempts").jsonPrimitive.long)
      assertEquals(instant.toString(), row.getValue("queued_at").jsonPrimitive.content)
      assertEquals(1L, root.getValue("row_counts").jsonObject.getValue("sync_queue").jsonPrimitive.long)
    } else ZipFile(artifact.file).use { zip ->
      val csv = zip.getInputStream(zip.getEntry("sync_queue.csv")).bufferedReader(Charsets.UTF_8).use { it.readText() }
      assertTrue(csv.startsWith("\uFEFF"))
      val rows = parseExportTestCsv(csv)
      assertEquals(2, rows.size)
      assertEquals(listOf("id", "entity", "entity_id", "operation", "payload", "state", "attempts", "queued_at"), rows.first())
      val cells = rows.last()
      assertEquals(8, cells.size)
      assertEquals(listOf("17", "reminders", "water", "INSERT"), cells.take(4))
      assertEquals(expected, Json.parseToJsonElement(cells[4]))
      assertEquals(listOf("PENDING", "3", instant.toString()), cells.drop(5))
      val manifest = zip.getInputStream(zip.getEntry("manifest.json")).bufferedReader(Charsets.UTF_8).use {
        Json.parseToJsonElement(it.readText()).jsonObject
      }
      assertEquals(1L, manifest.getValue("row_counts").jsonObject.getValue("sync_queue").jsonPrimitive.long)
    }
    exporter.cleanup(artifact)
    assertTrue(directory.listFiles().orEmpty().isEmpty())
  }

  @Test
  fun `regras com nome de virgula aspas e quebra de linha saem integras com sync_state nulo ou da fila`() = runTest {
    val name = "Estabelecimento Padaria, \"do Zé\"\r\nCentro"
    fun rule(id: String, queueEntryId: Long?) = RuleEntity(
      id, name, true, 100, mapOf("merchant_equals" to "padaria", "direction" to "expense"),
      mapOf("set_category" to "alimentacao"), instant, instant, queueEntryId,
    )
    val rows = listOf(
      RuleExportRow(rule("rule-1", null), null),
      RuleExportRow(rule("rule-2", 99), null),
      RuleExportRow(rule("rule-3", 3), "CONFLICT"),
    )
    for (format in ExportFormat.entries) {
      val exporter = LocalDataExporter(snapshot { emit ->
        emit(ExportPage.Rules(rows))
      }, temporaryFolder.newFolder(), clock, StandardTestDispatcher(testScheduler))
      val artifact = exporter.prepare(format)
      assertEquals(3L, artifact.metadata.rowCounts["rules"])
      val expectedStates = listOf(null, null, "CONFLICT")
      if (format == ExportFormat.JSON) {
        val root = Json.parseToJsonElement(artifact.file.readText()).jsonObject
        val exported = root.getValue("data").jsonObject.getValue("rules").jsonArray.map { it.jsonObject }
        assertEquals(3, exported.size)
        exported.zip(expectedStates).forEach { (row, state) ->
          assertEquals(name, row.getValue("name").jsonPrimitive.content)
          assertEquals(state, row.getValue("sync_state").let { if (it is JsonNull) null else it.jsonPrimitive.content })
        }
      } else ZipFile(artifact.file).use { zip ->
        val records = parseExportTestCsv(zip.getInputStream(zip.getEntry("rules.csv")).bufferedReader(Charsets.UTF_8).use { it.readText() })
        assertEquals(ExportContract.rules.columns.map { it.name }, records.first())
        assertEquals(4, records.size)
        records.drop(1).zip(expectedStates).forEach { (cells, state) ->
          assertEquals(9, cells.size)
          assertEquals(name, cells[1])
          assertEquals(Json.parseToJsonElement("""{"merchant_equals":"padaria","direction":"expense"}"""), Json.parseToJsonElement(cells[4]))
          assertEquals(state ?: "\\N", cells[8])
        }
      }
      exporter.cleanup(artifact)
    }
  }

  @Test
  fun `banco vazio gera ambos formatos com dezoito contagens zero e so conserva artefato solicitado`() = runTest {
    for (format in ExportFormat.entries) {
      val directory = temporaryFolder.newFolder()
      var captures = 0
      val exporter = LocalDataExporter(snapshot { emit ->
        captures++
        emit(ExportPage.Events(emptyList()))
      }, directory, clock, StandardTestDispatcher(testScheduler))
      val artifact = exporter.prepare(format)
      assertEquals(1, captures)
      assertEquals(format, artifact.format)
      assertEquals("bresys-local-20261015T123456Z.${format.extension}", artifact.suggestedName)
      assertEquals(instant, artifact.metadata.generatedAt)
      assertEquals(ExportContract.datasets.associate { it.name to 0L }, artifact.metadata.rowCounts)
      assertEquals(listOf(artifact.file), remainingFiles(directory))
      assertTrue(artifact.file.length() > 0)
      if (format == ExportFormat.JSON) {
        val data = Json.parseToJsonElement(artifact.file.readText()).jsonObject.getValue("data").jsonObject
        assertEquals(18, data.size)
        assertTrue(data.values.all { it.jsonArray.isEmpty() })
      } else ZipFile(artifact.file).use { zip ->
        assertEquals(ExportContract.datasets.map { "${it.name}.csv" } + "manifest.json", zip.entries().asSequence().map { it.name }.toList())
        ExportContract.datasets.forEach { dataset ->
          val csv = zip.getInputStream(zip.getEntry("${dataset.name}.csv")).bufferedReader().use { it.readText() }
          assertEquals(listOf(dataset.columns.map { it.name }), parseExportTestCsv(csv))
        }
      }
      exporter.cleanup(artifact)
      assertTrue(directory.listFiles().orEmpty().isEmpty())
    }
  }

  @Test
  fun `instante do snapshot e lido dentro da transacao na primeira pagina e nao muda depois`() = runTest {
    val directory = temporaryFolder.newFolder()
    var inTransaction = false
    var clockReads = 0
    val dispatcher = StandardTestDispatcher(testScheduler)
    val snapshotClock = object : Clock() {
      override fun getZone() = ZoneOffset.UTC
      override fun withZone(zone: java.time.ZoneId): Clock = this
      override fun instant(): Instant {
        assertTrue("Clock lido fora da captura", inTransaction)
        clockReads++
        return this@LocalDataExporterTest.instant.plusSeconds(clockReads.toLong() - 1)
      }
    }
    val exporter = LocalDataExporter({ capture ->
      assertEquals(dispatcher, currentCoroutineContext()[ContinuationInterceptor])
      inTransaction = true
      try {
        capture { emit ->
          emit(ExportPage.Events(listOf(event(1))))
          emit(ExportPage.Events(listOf(event(2))))
        }
      } finally { inTransaction = false }
    }, directory, snapshotClock, dispatcher)
    val artifact = exporter.prepare(ExportFormat.JSON)
    assertEquals(1, clockReads)
    assertEquals(instant, artifact.metadata.generatedAt)
    assertEquals(instant, artifact.metadata.coverage.snapshotAt)
    assertEquals("bresys-local-20261015T123456Z.json", artifact.suggestedName)
    exporter.cleanup(artifact)
  }

  @Test
  fun `cinco tabelas alimentam dados contagens cobertura e exclusoes da mesma captura`() = runTest {
    val directory = temporaryFolder.newFolder()
    val reminder = ReminderEntity("water", "Água", "water", false,
      ReminderSchedule(90, LocalTime.of(8, 0), LocalTime.of(22, 0)), emptyList(), emptyList(),
      false, 3, 250.0, "ml", null, "water")
    val log = ReminderLogEntity("log", "water", instant, null, null, null, "missing")
    val payload = """{"id":"old","occurred_at":"2026-10-15T12:34:56Z","type":"sleep",
      "source":"voice","status":"pending","created_at":"2026-10-15T12:34:56Z",
      "updated_at":"2026-10-15T12:34:56Z","extra":"SYNTHETIC_CREDENTIAL"}"""
    val queue = listOf("SYNCED", "CONFLICT").mapIndexed { index, state ->
      SyncExportRow(index.toLong(), "events", "old", "DELETE", payload, state, 4, instant)
    }
    val finance = """{"accounts":[{"id":"001","name":"Conta","type":"BANK"}],
      "transactions":[],"categories":[],"items":[],"lastConnectorRun":null}"""
    val exporter = LocalDataExporter(snapshot { emit ->
      emit(ExportPage.Events(listOf(event(1))))
      emit(ExportPage.Events(listOf(event(2))))
      emit(ExportPage.Reminders(listOf(reminder)))
      emit(ExportPage.ReminderLogs(listOf(log)))
      emit(ExportPage.SyncQueue(queue))
      emit(ExportPage.RemoteCaches(listOf(RemoteCacheEntity("finance-dashboard-2026-10", finance, instant))))
      emit(ExportPage.RemoteCaches(listOf(RemoteCacheEntity("future-cache", "SYNTHETIC_CREDENTIAL", instant))))
    }, directory, clock, StandardTestDispatcher(testScheduler))
    val progress = mutableListOf<Long>()
    val artifact = exporter.prepare(ExportFormat.JSON) { progress += it }
    val text = artifact.file.readText(Charsets.UTF_8)
    val root = Json.parseToJsonElement(text).jsonObject
    val data = root.getValue("data").jsonObject
    ExportContract.datasets.forEach { dataset ->
      val count = data.getValue(dataset.name).jsonArray.size.toLong()
      assertEquals(count, root.getValue("row_counts").jsonObject.getValue(dataset.name).jsonPrimitive.long)
      assertEquals(count, artifact.metadata.rowCounts[dataset.name])
    }
    assertEquals(2, data.getValue("events").jsonArray.size)
    assertEquals("water", data.getValue("reminders").jsonArray.single().jsonObject.getValue("id").jsonPrimitive.content)
    assertEquals("missing", data.getValue("reminder_logs").jsonArray.single().jsonObject.getValue("event_id").jsonPrimitive.content)
    assertEquals(listOf("SYNCED", "CONFLICT"), data.getValue("sync_queue").jsonArray.map { it.jsonObject.getValue("state").jsonPrimitive.content })
    assertEquals(listOf("DELETE", "DELETE"), data.getValue("sync_queue").jsonArray.map { it.jsonObject.getValue("operation").jsonPrimitive.content })
    assertEquals("001", data.getValue("accounts").jsonArray.single().jsonObject.getValue("id").jsonPrimitive.content)
    assertEquals(2, data.getValue("remote_cache").jsonArray.size)
    assertEquals(2, artifact.metadata.coverage.caches.size)
    assertEquals(2L, artifact.metadata.exclusions[ExportExclusion.UNKNOWN_FIELDS])
    assertEquals(1L, artifact.metadata.exclusions[ExportExclusion.UNSUPPORTED_CACHES])
    assertFalse(text.contains("SYNTHETIC_CREDENTIAL"))
    assertTrue(progress.isNotEmpty())
    assertTrue(progress.zipWithNext().all { (a, b) -> b >= a })
    assertEquals(listOf(artifact.file), remainingFiles(directory))
    exporter.cleanup(artifact)
  }

  @Test
  fun `falha na segunda pagina propaga causa fecha streams e limpa a primeira pagina`() = runTest {
    val directory = temporaryFolder.newFolder()
    val cause = IOException("Segunda página sintética")
    var reachedSecondPage = false
    val opened = mutableSetOf<File>()
    val exporter = LocalDataExporter(snapshot { emit ->
      emit(ExportPage.Events(List(256, ::event)))
      assertTrue(remainingFiles(directory).any { it.length() > 0 })
      reachedSecondPage = true
      throw cause
    }, directory, clock, StandardTestDispatcher(testScheduler), { file ->
      opened += file
      object : FilterOutputStream(file.outputStream()) {
        override fun close() { try { super.close() } finally { opened -= file } }
      }
    })
    assertEquals(cause.message, failure<IOException> { exporter.prepare(ExportFormat.JSON) }.message)
    assertTrue(reachedSecondPage)
    assertTrue(opened.isEmpty())
    assertTrue(directory.listFiles().orEmpty().isEmpty())
  }

  @Test
  fun `disco cheio durante captura fecha stream e remove intermediarios sem empacotar`() = runTest {
    val directory = temporaryFolder.newFolder()
    var closed = false
    var packaged = false
    val exporter = LocalDataExporter(snapshot { emit -> emit(ExportPage.Events(listOf(event(1)))) }, directory, clock,
      StandardTestDispatcher(testScheduler), { file ->
        if (file.extension != "jsonl") packaged = true
        object : OutputStream() {
          override fun write(value: Int) { throw IOException("Sem espaço sintético") }
          override fun close() { closed = true }
        }
      })
    failure<IOException> { exporter.prepare(ExportFormat.CSV_ZIP) }
    assertTrue(closed)
    assertFalse(packaged)
    assertTrue(directory.listFiles().orEmpty().isEmpty())
  }

  @Test
  fun `falha no ZIP fecha saida e limpa pacote parcial e intermediarios`() = runTest {
    val directory = temporaryFolder.newFolder()
    var closed = false
    var zipStarted = false
    val exporter = LocalDataExporter(snapshot { emit -> emit(ExportPage.Events(listOf(event(1)))) }, directory, clock,
      StandardTestDispatcher(testScheduler), { file ->
        if (file.extension == "zip") {
          zipStarted = true
          object : OutputStream() {
            override fun write(value: Int) { throw IOException("Sem espaço no ZIP") }
            override fun close() { closed = true }
          }
        } else file.outputStream()
      })
    failure<IOException> { exporter.prepare(ExportFormat.CSV_ZIP) }
    assertTrue(zipStarted)
    assertTrue(closed)
    assertTrue(directory.listFiles().orEmpty().isEmpty())
  }

  @Test
  fun `cancelamento durante captura libera fonte fecha arquivos e limpa diretorio`() = runTest {
    val directory = temporaryFolder.newFolder()
    val captured = CompletableDeferred<Unit>()
    var released = false
    var returnedArtifact = false
    val exporter = LocalDataExporter(snapshot { emit ->
      try {
        emit(ExportPage.Events(listOf(event(1))))
        captured.complete(Unit)
        awaitCancellation()
      } finally { released = true }
    }, directory, clock, StandardTestDispatcher(testScheduler))
    val job = launch { exporter.prepare(ExportFormat.JSON); returnedArtifact = true }
    runCurrent()
    assertTrue(captured.isCompleted)
    job.cancel()
    advanceUntilIdle()
    assertTrue(job.isCancelled)
    assertTrue(released)
    assertFalse(returnedArtifact)
    assertTrue(directory.listFiles().orEmpty().isEmpty())
  }

  @Test
  fun `cancelamento durante ZIP e cooperativo fecha saida e nao retorna artefato`() = runTest {
    val directory = temporaryFolder.newFolder()
    var zipStarted = false
    var closed = false
    var returnedArtifact = false
    lateinit var job: Job
    val exporter = LocalDataExporter(snapshot { emit ->
      repeat(40) { page -> emit(ExportPage.Events(List(256) { event(page * 256 + it) })) }
    }, directory, clock, StandardTestDispatcher(testScheduler), { file ->
      if (file.extension == "zip") object : FilterOutputStream(file.outputStream()) {
        override fun write(value: Int) { zipStarted = true; job.cancel(); out.write(value) }
        override fun write(bytes: ByteArray, offset: Int, length: Int) {
          zipStarted = true
          job.cancel()
          out.write(bytes, offset, length)
        }
        override fun close() { try { super.close() } finally { closed = true } }
      } else file.outputStream()
    })
    job = launch { exporter.prepare(ExportFormat.CSV_ZIP); returnedArtifact = true }
    advanceUntilIdle()
    assertTrue(zipStarted)
    assertTrue(job.isCancelled)
    assertTrue(closed)
    assertFalse(returnedArtifact)
    assertTrue(directory.listFiles().orEmpty().isEmpty())
  }

  @Test
  fun `cache invalido aborta captura e remove dados locais ja escritos`() = runTest {
    val directory = temporaryFolder.newFolder()
    var packaged = false
    val exporter = LocalDataExporter(snapshot { emit ->
      emit(ExportPage.Events(listOf(event(1))))
      emit(ExportPage.RemoteCaches(listOf(RemoteCacheEntity("finance-dashboard-2026-10", "{", instant))))
    }, directory, clock, StandardTestDispatcher(testScheduler), { file ->
      if (file.extension != "jsonl") packaged = true
      file.outputStream()
    })
    failure<IllegalArgumentException> { exporter.prepare(ExportFormat.JSON) }
    assertFalse(packaged)
    assertTrue(directory.listFiles().orEmpty().isEmpty())
  }

  @Test
  fun `abertura remove operacoes abandonadas sem sair do diretorio de exportacoes`() = runTest {
    val directory = temporaryFolder.newFolder("exports")
    val abandoned = File(directory, "abandoned").apply { mkdirs() }
    File(abandoned, "events.jsonl").writeText("parcial")
    File(abandoned, "partial.zip").writeText("parcial")
    val sibling = temporaryFolder.newFile("outside.txt").apply { writeText("preservar") }
    var captures = 0
    val exporter = LocalDataExporter(snapshot { captures++; it(ExportPage.Events(emptyList())) }, directory, clock, StandardTestDispatcher(testScheduler))
    exporter.cleanupAbandoned()
    assertTrue(directory.listFiles().orEmpty().isEmpty())
    assertEquals("preservar", sibling.readText())
    assertEquals(0, captures)
    exporter.cleanupAbandoned()
    assertTrue(directory.listFiles().orEmpty().isEmpty())
  }

  @Test
  fun `empacotamento de ambos formatos so comeca apos transacao retornar e writers fecharem`() = runTest {
    for (format in ExportFormat.entries) {
      val directory = temporaryFolder.newFolder()
      val releaseTransaction = CompletableDeferred<Unit>()
      val captured = CompletableDeferred<Unit>()
      var inTransaction = false
      var packaged = false
      val openIntermediates = mutableSetOf<File>()
      val exporter = LocalDataExporter({ capture ->
        inTransaction = true
        try {
          capture { emit -> emit(ExportPage.Events(listOf(event(1)))) }
          assertTrue("Writers não foram fechados dentro da transação", openIntermediates.isEmpty())
          captured.complete(Unit)
          releaseTransaction.await()
        } finally { inTransaction = false }
      }, directory, clock, StandardTestDispatcher(testScheduler), { file ->
        if (file.extension == "jsonl") {
          openIntermediates += file
          object : FilterOutputStream(file.outputStream()) {
            override fun close() { try { super.close() } finally { openIntermediates -= file } }
          }
        } else {
          assertFalse("Empacotamento dentro da transação", inTransaction)
          assertTrue("Writers intermediários ainda abertos", openIntermediates.isEmpty())
          packaged = true
          file.outputStream()
        }
      })
      var artifact: ExportArtifact? = null
      launch { artifact = exporter.prepare(format) }
      runCurrent()
      assertTrue(captured.isCompleted)
      assertFalse(packaged)
      assertNull(artifact)
      releaseTransaction.complete(Unit)
      advanceUntilIdle()
      assertTrue(packaged)
      assertNotNull(artifact)
      assertEquals(1L, artifact!!.metadata.rowCounts["events"])
      assertEquals(listOf(artifact!!.file), remainingFiles(directory))
      exporter.cleanup(artifact!!)
    }
  }

  @Test
  fun `cem mil eventos em paginas de 256 gravam durante captura sem colecao total e mantem ordem`() = runTest {
    val directory = temporaryFolder.newFolder()
    var generated = 0
    var largestPage = 0
    var captures = 0
    var previousBytes = 0L
    val exporter = LocalDataExporter(snapshot { emit ->
      captures++
      while (generated < 100000) {
        val count = minOf(256, 100000 - generated)
        var pageLive = true
        val tags = object : AbstractList<String>() {
          override val size = 1
          override fun get(index: Int): String {
            check(pageLive) { "Página anterior processada depois de liberada" }
            check(index == 0)
            return "page"
          }
        }
        val page = List(count) { event(generated + it).copy(tags = tags) }
        largestPage = maxOf(largestPage, page.size)
        emit(ExportPage.Events(page))
        pageLive = false
        generated += count
        if (generated % 8192 == 0) {
          val bytes = remainingFiles(directory).sumOf { it.length() }
          assertTrue("Captura adiada ou acumulada em memória", bytes > previousBytes)
          previousBytes = bytes
        }
      }
    }, directory, clock, StandardTestDispatcher(testScheduler))
    val artifact = exporter.prepare(ExportFormat.CSV_ZIP)
    assertEquals(1, captures)
    assertEquals(100000, generated)
    assertEquals(256, largestPage)
    assertEquals(100000L, artifact.metadata.rowCounts["events"])
    assertEquals(listOf(artifact.file), remainingFiles(directory))
    ZipFile(artifact.file).use { zip ->
      val manifest = zip.getInputStream(zip.getEntry("manifest.json")).bufferedReader().use {
        Json.parseToJsonElement(it.readText()).jsonObject
      }
      assertEquals(100000L, manifest.getValue("row_counts").jsonObject.getValue("events").jsonPrimitive.long)
      zip.getInputStream(zip.getEntry("events.csv")).bufferedReader(Charsets.UTF_8).use { reader ->
        assertEquals(ExportContract.events.columns.map { it.name }, parseExportTestCsv(reader.readLine() + "\r\n").single())
        var index = 0
        while (true) {
          val line = reader.readLine() ?: break
          val cells = parseExportTestCsv(line + "\r\n").single()
          assertEquals(index.toString().padStart(6, '0'), cells[0])
          assertEquals("linha $index", cells[4])
          index++
        }
        assertEquals(100000, index)
      }
    }
    exporter.cleanup(artifact)
    assertTrue(directory.listFiles().orEmpty().isEmpty())
  }
}
