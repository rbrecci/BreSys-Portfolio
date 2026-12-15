package com.saker.bresys.feature.settings

import androidx.lifecycle.ViewModelStore
import com.saker.bresys.core.export.ExportArtifact
import com.saker.bresys.core.export.ExportContract
import com.saker.bresys.core.export.ExportCoverage
import com.saker.bresys.core.export.ExportFormat
import com.saker.bresys.core.export.ExportMetadata
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.time.Instant
import kotlin.coroutines.ContinuationInterceptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class DataExportViewModelTest {
  @get:Rule val temporaryFolder = TemporaryFolder()

  @Before
  fun setUp() { Dispatchers.setMain(StandardTestDispatcher()) }

  @After
  fun tearDown() { Dispatchers.resetMain() }

  private class RecordingOutput : ByteArrayOutputStream() {
    val trace = mutableListOf<String>()
    var onWrite: () -> Unit = {}
    var onClose: () -> Unit = {}
    var flushFailure: IOException? = null
    var writeFailure: IOException? = null
    var closed = false

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
      onWrite()
      writeFailure?.let { throw it }
      super.write(bytes, offset, length)
      trace += "write"
    }

    override fun flush() {
      trace += "flush"
      flushFailure?.let { throw it }
      super.flush()
    }

    override fun close() {
      closed = true
      trace += "close"
      onClose()
      super.close()
    }
  }

  private class Harness(root: File, val io: CoroutineDispatcher, pending: Boolean = false) {
    val output = RecordingOutput()
    var prepareCalls = 0
    var abandonedCalls = 0
    val opened = mutableListOf<String>()
    val artifacts = mutableListOf<ExportArtifact>()
    val cleaned = mutableListOf<ExportArtifact>()
    var prepareGate: CompletableDeferred<Unit>? = null
    var prepareFailure: Throwable? = null
    var open: suspend (String) -> OutputStream? = { output }
    var openContext: ContinuationInterceptor? = null
    var cleanupContext: ContinuationInterceptor? = null
    var preparationReleased = false
    var suspendPreparation = false
    val bytes = "ação 💧\nexportação local".toByteArray(Charsets.UTF_8)
    val viewModel = DataExportViewModel(
      prepare = { format, progress ->
        prepareCalls++
        try {
          progress(256)
          prepareGate?.await()
          prepareFailure?.let { throw it }
          if (suspendPreparation) awaitCancellation()
          val instant = Instant.parse("2026-10-15T12:34:56Z")
          val file = File(root, "artifact-$prepareCalls.${format.extension}").apply { writeBytes(bytes) }
          ExportArtifact(file, format, "bresys-local-20261015T123456Z.${format.extension}", ExportMetadata(
            instant, ExportContract.datasets.associate { it.name to if (it.name == "events") 2L else 0L },
            ExportCoverage(instant),
          )).also { artifacts += it }
        } finally { preparationReleased = true }
      },
      openDestination = { uri ->
        openContext = currentCoroutineContext()[ContinuationInterceptor]
        opened += uri
        open(uri)
      },
      cleanup = { artifact ->
        cleanupContext = currentCoroutineContext()[ContinuationInterceptor]
        cleaned += artifact
        output.trace += "cleanup"
        artifact.file.delete()
      },
      cleanupAbandoned = { abandonedCalls++ },
      ioDispatcher = io,
      operationPending = pending,
    )
  }

  private fun TestScope.harness(pending: Boolean = false) =
    Harness(temporaryFolder.newFolder(), StandardTestDispatcher(testScheduler), pending)

  private fun TestScope.prepare(harness: Harness, format: ExportFormat = ExportFormat.JSON): ExportDestinationRequest {
    harness.viewModel.export(format)
    advanceUntilIdle()
    assertEquals(DataExportState.AwaitingDestination(harness.artifacts.single()), harness.viewModel.state.value)
    assertTrue(harness.viewModel.pending.value)
    return requireNotNull(harness.viewModel.destinationRequest.value)
  }

  @Test
  fun `abertura sem pendencia limpa abandonados e permanece idle sem preparar nem abrir seletor`() = runTest {
    val h = harness()
    advanceUntilIdle()
    assertEquals(DataExportState.Idle, h.viewModel.state.value)
    assertEquals(1, h.abandonedCalls)
    assertEquals(0, h.prepareCalls)
    assertFalse(h.viewModel.pending.value)
    assertNull(h.viewModel.destinationRequest.value)
    assertTrue(h.opened.isEmpty())
  }

  @Test
  fun `preparing publica formato contagem e bloqueia toque duplo antes e depois do seletor`() = runTest {
    val h = harness()
    h.prepareGate = CompletableDeferred()
    h.viewModel.export(ExportFormat.CSV_ZIP)
    h.viewModel.export(ExportFormat.JSON)
    runCurrent()
    assertEquals(DataExportState.Preparing(ExportFormat.CSV_ZIP, 256), h.viewModel.state.value)
    assertTrue(h.viewModel.pending.value)
    assertEquals(1, h.prepareCalls)
    assertNull(h.viewModel.destinationRequest.value)
    h.prepareGate!!.complete(Unit)
    advanceUntilIdle()
    val request = requireNotNull(h.viewModel.destinationRequest.value)
    assertEquals(ExportFormat.CSV_ZIP, request.format)
    assertEquals(h.artifacts.single().suggestedName, request.suggestedName)
    h.viewModel.export(ExportFormat.JSON)
    advanceUntilIdle()
    assertEquals(1, h.prepareCalls)
    assertEquals(request, h.viewModel.destinationRequest.value)
  }

  @Test
  fun `pedido do seletor e consumido uma unica vez e observacao posterior nao prepara novamente`() = runTest {
    val h = harness()
    val request = prepare(h)
    assertFalse(h.viewModel.consumeDestinationRequest(request.id + 1))
    assertEquals(request, h.viewModel.destinationRequest.value)
    assertTrue(h.viewModel.consumeDestinationRequest(request.id))
    assertFalse(h.viewModel.consumeDestinationRequest(request.id))
    assertNull(h.viewModel.destinationRequest.value)
    assertEquals(DataExportState.AwaitingDestination(h.artifacts.single()), h.viewModel.state.value)
    advanceUntilIdle()
    assertEquals(1, h.prepareCalls)
    assertNull(h.viewModel.destinationRequest.value)
  }

  @Test
  fun `URI valida copia bytes em IO e sucesso so aparece depois de flush close e limpeza`() = runTest {
    val h = harness()
    val request = prepare(h, ExportFormat.CSV_ZIP)
    h.viewModel.consumeDestinationRequest(request.id)
    h.output.onWrite = { assertEquals(DataExportState.Saving, h.viewModel.state.value) }
    h.output.onClose = { assertEquals(DataExportState.Saving, h.viewModel.state.value) }
    val uri = "content://documents/export/7"
    h.viewModel.destinationSelected(request.id, uri)
    advanceUntilIdle()
    assertEquals(listOf(uri), h.opened)
    assertArrayEquals(h.bytes, h.output.toByteArray())
    assertTrue(h.output.closed)
    val trace = h.output.trace
    assertTrue(trace.indexOf("write") < trace.indexOf("flush"))
    assertTrue(trace.indexOf("flush") < trace.indexOf("close"))
    assertTrue(trace.indexOf("close") < trace.indexOf("cleanup"))
    assertEquals(h.io, h.openContext)
    assertEquals(h.io, h.cleanupContext)
    val artifact = h.artifacts.single()
    assertEquals(listOf(artifact), h.cleaned)
    assertFalse(artifact.file.exists())
    assertEquals(DataExportState.Success(ExportSummary(artifact.format, artifact.suggestedName, artifact.metadata.rowCounts)), h.viewModel.state.value)
    assertFalse(h.viewModel.pending.value)
    assertNull(h.viewModel.destinationRequest.value)
  }

  @Test
  fun `callback repetido e toque durante saving nao duplicam copia limpeza nem preparacao`() = runTest {
    val h = harness()
    val request = prepare(h)
    val gate = CompletableDeferred<Unit>()
    h.open = { gate.await(); h.output }
    h.viewModel.destinationSelected(request.id, "content://documents/1")
    runCurrent()
    assertEquals(DataExportState.Saving, h.viewModel.state.value)
    h.viewModel.destinationSelected(request.id, "content://documents/2")
    h.viewModel.export(ExportFormat.CSV_ZIP)
    runCurrent()
    assertEquals(1, h.prepareCalls)
    assertEquals(listOf("content://documents/1"), h.opened)
    gate.complete(Unit)
    advanceUntilIdle()
    h.viewModel.destinationSelected(request.id, "content://documents/3")
    advanceUntilIdle()
    assertTrue(h.viewModel.state.value is DataExportState.Success)
    assertEquals(1, h.opened.size)
    assertEquals(1, h.cleaned.size)
  }

  @Test
  fun `null do seletor cancela sem abrir stream limpa e permite nova tentativa`() = runTest {
    val h = harness()
    val request = prepare(h)
    h.viewModel.destinationSelected(request.id, null)
    advanceUntilIdle()
    assertEquals(DataExportState.Cancelled, h.viewModel.state.value)
    assertTrue(h.opened.isEmpty())
    assertEquals(h.artifacts, h.cleaned)
    assertFalse(h.artifacts.single().file.exists())
    assertFalse(h.viewModel.pending.value)
    assertNull(h.viewModel.destinationRequest.value)
    h.viewModel.export(ExportFormat.CSV_ZIP)
    advanceUntilIdle()
    assertEquals(2, h.prepareCalls)
    assertTrue(h.viewModel.state.value is DataExportState.AwaitingDestination)
    assertNotEquals(request.id, h.viewModel.destinationRequest.value!!.id)
  }

  @Test
  fun `stream nulo informa falha fixa limpa e retry explicito usa novo pedido`() = runTest {
    val h = harness()
    val request = prepare(h)
    h.open = { null }
    h.viewModel.destinationSelected(request.id, "content://documents/null")
    advanceUntilIdle()
    assertEquals(DataExportState.Failed(ExportFailure.SAVE), h.viewModel.state.value)
    assertEquals(h.artifacts, h.cleaned)
    assertFalse(h.viewModel.pending.value)
    assertNull(h.viewModel.destinationRequest.value)
    assertEquals(1, h.prepareCalls)
    h.open = { h.output }
    h.viewModel.export(ExportFormat.JSON)
    advanceUntilIdle()
    val retry = requireNotNull(h.viewModel.destinationRequest.value)
    assertNotEquals(request.id, retry.id)
    h.viewModel.destinationSelected(request.id, "content://documents/stale")
    advanceUntilIdle()
    assertEquals(1, h.opened.size)
    h.viewModel.destinationSelected(retry.id, "content://documents/retry")
    advanceUntilIdle()
    assertTrue(h.viewModel.state.value is DataExportState.Success)
    assertEquals(2, h.prepareCalls)
    assertEquals(2, h.cleaned.size)
  }

  @Test
  fun `falha ao fechar nao vira sucesso nem expoe mensagem bruta`() = runTest {
    val h = harness()
    val request = prepare(h)
    h.output.onClose = {
      assertEquals(DataExportState.Saving, h.viewModel.state.value)
      throw IOException("SYNTHETIC_PRIVATE_DIAGNOSTIC")
    }
    h.viewModel.destinationSelected(request.id, "content://documents/close")
    advanceUntilIdle()
    assertEquals(DataExportState.Failed(ExportFailure.SAVE), h.viewModel.state.value)
    assertEquals("Não foi possível salvar a exportação. O arquivo no destino pode estar incompleto. Apague-o antes de tentar novamente.", ExportFailure.SAVE.message)
    assertTrue(h.output.closed)
    assertEquals(h.artifacts, h.cleaned)
    assertFalse(h.viewModel.pending.value)
    assertFalse(h.viewModel.state.value.toString().contains("SYNTHETIC_PRIVATE_DIAGNOSTIC"))
  }

  @Test
  fun `falha em write ou flush fecha stream limpa e nao mostra sucesso`() = runTest {
    for (flushFailure in listOf(false, true)) {
      val h = harness()
      val request = prepare(h)
      if (flushFailure) h.output.flushFailure = IOException("Falha sintética no flush")
      else h.output.writeFailure = IOException("Falha sintética na escrita")
      h.viewModel.destinationSelected(request.id, "content://documents/failure")
      advanceUntilIdle()
      assertEquals(DataExportState.Failed(ExportFailure.SAVE), h.viewModel.state.value)
      assertTrue(h.output.closed)
      assertEquals(h.artifacts, h.cleaned)
      assertFalse(h.viewModel.pending.value)
    }
  }

  @Test
  fun `erro de permissao limpa arquivo privado informa motivo fixo e nao altera destino externo`() = runTest {
    val h = harness()
    val request = prepare(h)
    val external = temporaryFolder.newFile("external.txt").apply { writeText("preservar") }
    h.open = { throw SecurityException("SYNTHETIC_PERMISSION_DETAIL") }
    h.viewModel.destinationSelected(request.id, "content://documents/denied")
    advanceUntilIdle()
    assertEquals(DataExportState.Failed(ExportFailure.SAVE), h.viewModel.state.value)
    assertEquals("preservar", external.readText())
    assertEquals(h.artifacts, h.cleaned)
    assertFalse(h.viewModel.pending.value)
    assertFalse(h.viewModel.state.value.toString().contains("SYNTHETIC_PERMISSION_DETAIL"))
  }

  @Test
  fun `seletor indisponivel informa motivo proprio limpa e libera botoes`() = runTest {
    val h = harness()
    val request = prepare(h)
    h.viewModel.selectorUnavailable(request.id)
    advanceUntilIdle()
    assertEquals(DataExportState.Failed(ExportFailure.SELECTOR_UNAVAILABLE), h.viewModel.state.value)
    assertEquals("O seletor de arquivos não está disponível neste aparelho.", ExportFailure.SELECTOR_UNAVAILABLE.message)
    assertTrue(h.opened.isEmpty())
    assertEquals(h.artifacts, h.cleaned)
    assertFalse(h.viewModel.pending.value)
    assertNull(h.viewModel.destinationRequest.value)
    h.viewModel.export(ExportFormat.JSON)
    advanceUntilIdle()
    assertEquals(2, h.prepareCalls)
  }

  @Test
  fun `cancelar preparo cancela fonte sem pedido de seletor nem retry automatico`() = runTest {
    val h = harness()
    h.suspendPreparation = true
    h.viewModel.export(ExportFormat.JSON)
    runCurrent()
    assertEquals(DataExportState.Preparing(ExportFormat.JSON, 256), h.viewModel.state.value)
    h.viewModel.cancel()
    advanceUntilIdle()
    assertEquals(DataExportState.Cancelled, h.viewModel.state.value)
    assertTrue(h.preparationReleased)
    assertEquals(1, h.prepareCalls)
    assertTrue(h.artifacts.isEmpty())
    assertTrue(h.opened.isEmpty())
    assertFalse(h.viewModel.pending.value)
    assertNull(h.viewModel.destinationRequest.value)
  }

  @Test
  fun `cancelar enquanto aguarda destino limpa e ignora callback tardio`() = runTest {
    val h = harness()
    val request = prepare(h)
    h.viewModel.cancel()
    advanceUntilIdle()
    h.viewModel.destinationSelected(request.id, "content://documents/late")
    advanceUntilIdle()
    assertEquals(DataExportState.Cancelled, h.viewModel.state.value)
    assertEquals(h.artifacts, h.cleaned)
    assertTrue(h.opened.isEmpty())
    assertFalse(h.viewModel.pending.value)
  }

  @Test
  fun `cancelamento durante copia fecha stream limpa e permanece cancelled`() = runTest {
    val h = harness()
    val request = prepare(h)
    h.output.onWrite = { h.viewModel.cancel() }
    h.viewModel.destinationSelected(request.id, "content://documents/cancel")
    advanceUntilIdle()
    assertEquals(DataExportState.Cancelled, h.viewModel.state.value)
    assertTrue(h.output.closed)
    assertEquals(h.artifacts, h.cleaned)
    assertFalse(h.viewModel.pending.value)
  }

  @Test
  fun `cancellation exception da entrega e cancelamento e nao erro de escrita`() = runTest {
    val h = harness()
    val request = prepare(h)
    h.open = { throw CancellationException("Cancelamento sintético") }
    h.viewModel.destinationSelected(request.id, "content://documents/cancel-open")
    advanceUntilIdle()
    assertEquals(DataExportState.Cancelled, h.viewModel.state.value)
    assertEquals(h.artifacts, h.cleaned)
    assertFalse(h.viewModel.pending.value)
  }

  @Test
  fun `falha de preparo nao abre seletor usa motivo fixo e exige retry explicito`() = runTest {
    val h = harness()
    h.prepareFailure = IllegalArgumentException("SYNTHETIC_CACHE_DETAIL")
    h.viewModel.export(ExportFormat.JSON)
    advanceUntilIdle()
    assertEquals(DataExportState.Failed(ExportFailure.PREPARATION), h.viewModel.state.value)
    assertEquals(1, h.prepareCalls)
    assertTrue(h.opened.isEmpty())
    assertNull(h.viewModel.destinationRequest.value)
    assertFalse(h.viewModel.pending.value)
    h.prepareFailure = null
    h.viewModel.export(ExportFormat.JSON)
    advanceUntilIdle()
    assertEquals(2, h.prepareCalls)
    assertTrue(h.viewModel.state.value is DataExportState.AwaitingDestination)
  }

  @Test
  fun `recriacao com pendencia sem artefato informa interrupcao limpa abandonados e nao retoma`() = runTest {
    val h = harness(pending = true)
    advanceUntilIdle()
    assertEquals(DataExportState.Failed(ExportFailure.INTERRUPTED), h.viewModel.state.value)
    assertEquals(1, h.abandonedCalls)
    assertEquals(0, h.prepareCalls)
    assertTrue(h.opened.isEmpty())
    assertFalse(h.viewModel.pending.value)
    assertNull(h.viewModel.destinationRequest.value)
    assertTrue(ExportFailure.INTERRUPTED.message.contains("arquivo incompleto"))
    h.viewModel.destinationSelected(1L, "content://documents/previous-process")
    advanceUntilIdle()
    assertTrue(h.opened.isEmpty())
    h.viewModel.export(ExportFormat.JSON)
    advanceUntilIdle()
    assertEquals(1, h.prepareCalls)
    assertTrue(h.viewModel.state.value is DataExportState.AwaitingDestination)
  }

  @Test
  fun `pedido de nova instancia nao reutiliza identificador de callback anterior`() = runTest {
    val previous = harness()
    val oldRequest = prepare(previous)
    val recreated = harness(pending = true)
    advanceUntilIdle()
    assertEquals(DataExportState.Failed(ExportFailure.INTERRUPTED), recreated.viewModel.state.value)
    val request = prepare(recreated)
    assertNotEquals(oldRequest.id, request.id)
    recreated.viewModel.destinationSelected(oldRequest.id, "content://documents/old-process")
    advanceUntilIdle()
    assertTrue(recreated.opened.isEmpty())
    assertEquals(DataExportState.AwaitingDestination(recreated.artifacts.single()), recreated.viewModel.state.value)
    recreated.viewModel.destinationSelected(request.id, "content://documents/new-process")
    advanceUntilIdle()
    assertTrue(recreated.viewModel.state.value is DataExportState.Success)
    assertEquals(listOf("content://documents/new-process"), recreated.opened)
  }

  @Test
  fun `sair definitivamente cancela preparo vivo e libera fonte`() = runTest {
    val h = harness()
    val store = ViewModelStore().apply { put("export", h.viewModel) }
    h.suspendPreparation = true
    h.viewModel.export(ExportFormat.JSON)
    runCurrent()
    assertEquals(DataExportState.Preparing(ExportFormat.JSON, 256), h.viewModel.state.value)
    store.clear()
    advanceUntilIdle()
    assertTrue(h.preparationReleased)
    assertTrue(h.opened.isEmpty())
    assertFalse(h.viewModel.pending.value)
    assertNull(h.viewModel.destinationRequest.value)
  }

  @Test
  fun `sair definitivamente enquanto aguarda seletor limpa artefato privado`() = runTest {
    val h = harness()
    val store = ViewModelStore().apply { put("export", h.viewModel) }
    prepare(h)
    store.clear()
    advanceUntilIdle()
    assertEquals(h.artifacts, h.cleaned)
    assertFalse(h.artifacts.single().file.exists())
    assertTrue(h.opened.isEmpty())
    assertFalse(h.viewModel.pending.value)
  }
}
