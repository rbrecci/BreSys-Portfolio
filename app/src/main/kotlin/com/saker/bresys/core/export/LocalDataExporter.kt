package com.saker.bresys.core.export

import com.saker.bresys.core.data.EventEntity
import com.saker.bresys.core.data.ItemEntity
import com.saker.bresys.core.data.ReminderEntity
import com.saker.bresys.core.data.ReminderLogEntity
import com.saker.bresys.core.data.RemoteCacheEntity
import com.saker.bresys.core.data.RuleExportRow
import com.saker.bresys.core.data.TransactionCategoryOverrideExportRow
import java.io.BufferedWriter
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.logging.Level
import java.util.logging.Logger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

enum class ExportFormat(val extension: String, val mimeType: String) {
  JSON("json", "application/json"),
  CSV_ZIP("zip", "application/zip"),
}

sealed interface ExportPage {
  data class Events(val rows: List<EventEntity>) : ExportPage
  data class Reminders(val rows: List<ReminderEntity>) : ExportPage
  data class ReminderLogs(val rows: List<ReminderLogEntity>) : ExportPage
  data class Items(val rows: List<ItemEntity>) : ExportPage
  data class Rules(val rows: List<RuleExportRow>) : ExportPage
  data class SyncQueue(val rows: List<SyncExportRow>) : ExportPage
  data class TransactionCategoryOverrides(val rows: List<TransactionCategoryOverrideExportRow>) : ExportPage
  data class RemoteCaches(val rows: List<RemoteCacheEntity>) : ExportPage
}

data class ExportArtifact(
  val file: File,
  val format: ExportFormat,
  val suggestedName: String,
  val metadata: ExportMetadata,
)

typealias ExportPageConsumer = suspend (ExportPage) -> Unit
typealias ExportSnapshotRows = suspend (ExportPageConsumer) -> Unit

// A captura executa dentro da transação para fechar writers antes de liberá-la.
// O percurso entrega uma página vazia na primeira leitura se não houver registros.
class LocalDataExporter(
  private val readSnapshot: suspend (suspend (ExportSnapshotRows) -> Unit) -> Unit,
  private val temporaryDirectory: File,
  private val clock: Clock,
  private val ioDispatcher: CoroutineDispatcher,
  private val openOutput: (File) -> OutputStream = { it.outputStream() },
) {
  suspend fun prepare(format: ExportFormat, onProgress: (Long) -> Unit = {}): ExportArtifact {
    var operation: File? = null
    try {
      return withContext(ioDispatcher) {
        Files.createDirectories(temporaryDirectory.toPath())
        val directory = File(temporaryDirectory, UUID.randomUUID().toString())
        operation = directory
        Files.createDirectory(directory.toPath())
        val counts = ExportContract.datasets.associate { it.name to 0L }.toMutableMap()
        val exclusions = mutableMapOf<ExportExclusion, Long>()
        val caches = mutableListOf<CacheCoverage>()
        var generatedAt: Instant? = null
        var processed = 0L
        readSnapshot { rows ->
          val writers = mutableMapOf<String, BufferedWriter>()
          var failure: Throwable? = null
          try {
            fun emit(dataset: String, row: JsonObject) {
              val writer = writers.getOrPut(dataset) {
                openOutput(File(directory, "$dataset.jsonl")).bufferedWriter(Charsets.UTF_8)
              }
              writer.write(row.toString())
              writer.newLine()
              counts[dataset] = counts.getValue(dataset) + 1
            }
            fun exclude(reason: ExportExclusion, count: Long) {
              exclusions[reason] = (exclusions[reason] ?: 0L) + count
            }
            rows { page ->
              currentCoroutineContext().ensureActive()
              if (generatedAt == null) generatedAt = clock.instant()
              val count = when (page) {
                is ExportPage.Events -> page.rows.also { list ->
                  list.forEach { emit("events", LocalExportProjection.event(it)) }
                }.size
                is ExportPage.Reminders -> page.rows.also { list ->
                  list.forEach { emit("reminders", LocalExportProjection.reminder(it)) }
                }.size
                is ExportPage.ReminderLogs -> page.rows.also { list ->
                  list.forEach { emit("reminder_logs", LocalExportProjection.reminderLog(it)) }
                }.size
                is ExportPage.Items -> page.rows.also { list ->
                  list.forEach { emit("items", LocalExportProjection.item(it)) }
                }.size
                is ExportPage.Rules -> page.rows.also { list ->
                  list.forEach { emit("rules", LocalExportProjection.rule(it)) }
                }.size
                is ExportPage.SyncQueue -> page.rows.also { list ->
                  list.forEach {
                    val projected = LocalExportProjection.sync(it)
                    emit("sync_queue", projected.row)
                    exclude(ExportExclusion.UNKNOWN_FIELDS, projected.unknownFields)
                    exclude(ExportExclusion.FREE_DIAGNOSTICS, 1)
                  }
                }.size
                is ExportPage.TransactionCategoryOverrides -> page.rows.also { list ->
                  list.forEach { emit("transaction_category_overrides", LocalExportProjection.transactionCategoryOverride(it)) }
                }.size
                is ExportPage.RemoteCaches -> page.rows.also { list ->
                  list.forEach {
                    val summary = CachedExportProjection.project(it, ::emit)
                    caches += summary.coverage
                    summary.exclusions.forEach { (reason, count) -> exclude(reason, count) }
                  }
                }.size
              }
              writers.values.forEach { it.flush() }
              processed += count
              onProgress(processed)
              currentCoroutineContext().ensureActive()
            }
            if (generatedAt == null) generatedAt = clock.instant()
          } catch (cause: Throwable) {
            failure = cause
            throw cause
          } finally {
            var closeFailure: Throwable? = failure
            writers.values.forEach { writer ->
              try { writer.close() } catch (cause: Throwable) {
                if (closeFailure == null) closeFailure = cause
                else if (closeFailure !== cause) closeFailure?.addSuppressed(cause)
              }
            }
            if (failure == null) closeFailure?.let { throw it }
          }
        }
        currentCoroutineContext().ensureActive()
        val instant = requireNotNull(generatedAt)
        val metadata = ExportMetadata(instant, counts.toMap(), ExportCoverage(instant, caches.toList()), exclusions.toMap())
        val timestamp = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC).format(instant)
        val name = "bresys-local-$timestamp.${format.extension}"
        val file = File(directory, name)
        val context = currentCoroutineContext()
        val readRows: (String, (JsonObject) -> Unit) -> Unit = { dataset, emit ->
          context.ensureActive()
          val intermediate = File(directory, "$dataset.jsonl")
          if (intermediate.exists()) intermediate.bufferedReader(Charsets.UTF_8, 64 * 1024).use { reader ->
            while (true) {
              context.ensureActive()
              val line = reader.readLine() ?: break
              emit(exportObject(line))
            }
          }
        }
        openOutput(file).use { output ->
          when (format) {
            ExportFormat.JSON -> ExportArchive.writeJson(output, metadata, readRows)
            ExportFormat.CSV_ZIP -> ExportArchive.writeZip(output, metadata, readRows)
          }
        }
        context.ensureActive()
        ExportContract.datasets.forEach { Files.deleteIfExists(File(directory, "${it.name}.jsonl").toPath()) }
        ExportArtifact(file, format, name, metadata)
      }
    } catch (cause: Throwable) {
      Logger.getLogger("BreSysExport").log(Level.SEVERE, "preparação falhou", cause)
      withContext(NonCancellable + ioDispatcher) {
        try { operation?.let(::removeOperation) } catch (cleanupFailure: Throwable) { cause.addSuppressed(cleanupFailure) }
      }
      throw cause
    }
  }

  suspend fun cleanup(artifact: ExportArtifact) = withContext(ioDispatcher) {
    removeOperation(requireNotNull(artifact.file.parentFile))
  }

  suspend fun cleanupAbandoned() = withContext(ioDispatcher) {
    temporaryDirectory.listFiles()?.forEach(::removeOperation)
    Unit
  }

  private fun removeOperation(directory: File) {
    val target = directory.toPath().toAbsolutePath().normalize()
    require(target.parent == temporaryDirectory.toPath().toAbsolutePath().normalize())
    if (!Files.exists(target, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return
    Files.walkFileTree(target, object : SimpleFileVisitor<Path>() {
      override fun visitFile(file: Path, attributes: BasicFileAttributes): FileVisitResult {
        Files.delete(file)
        return FileVisitResult.CONTINUE
      }

      override fun postVisitDirectory(dir: Path, error: IOException?): FileVisitResult {
        if (error != null) throw error
        Files.delete(dir)
        return FileVisitResult.CONTINUE
      }
    })
  }
}
