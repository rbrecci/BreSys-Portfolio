package com.saker.bresys.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.export.ExportArtifact
import com.saker.bresys.core.export.ExportContract
import com.saker.bresys.core.export.ExportFormat
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ExportSummary(
  val format: ExportFormat,
  val suggestedName: String,
  val rowCounts: Map<String, Long>,
  val coverageDescription: String = ExportContract.COVERAGE_DESCRIPTION,
)

enum class ExportFailure(val message: String) {
  PREPARATION("Não foi possível preparar a exportação. Tente novamente."),
  SAVE("Não foi possível salvar a exportação. O arquivo no destino pode estar incompleto. Apague-o antes de tentar novamente."),
  SELECTOR_UNAVAILABLE("O seletor de arquivos não está disponível neste aparelho."),
  INTERRUPTED("A exportação anterior foi interrompida. Tente novamente. Confira e apague qualquer arquivo incompleto no destino."),
}

sealed interface DataExportState {
  data object Idle : DataExportState
  data class Preparing(val format: ExportFormat, val processed: Long = 0) : DataExportState
  data class AwaitingDestination(val artifact: ExportArtifact) : DataExportState
  data object Saving : DataExportState
  data class Success(val summary: ExportSummary) : DataExportState
  data object Cancelled : DataExportState
  data class Failed(val reason: ExportFailure) : DataExportState
}

data class ExportDestinationRequest(val id: Long, val format: ExportFormat, val suggestedName: String)

class DataExportViewModel(
  private val prepare: suspend (ExportFormat, (Long) -> Unit) -> ExportArtifact,
  private val openDestination: suspend (String) -> OutputStream?,
  private val cleanup: suspend (ExportArtifact) -> Unit,
  private val cleanupAbandoned: suspend () -> Unit,
  private val ioDispatcher: CoroutineDispatcher,
  private val operationPending: Boolean = false,
) : ViewModel() {
  private val mutableState = MutableStateFlow<DataExportState>(
    if (operationPending) DataExportState.Failed(ExportFailure.INTERRUPTED) else DataExportState.Idle,
  )
  private val mutableRequest = MutableStateFlow<ExportDestinationRequest?>(null)
  private val mutablePending = MutableStateFlow(false)
  val state: StateFlow<DataExportState> = mutableState.asStateFlow()
  val destinationRequest: StateFlow<ExportDestinationRequest?> = mutableRequest.asStateFlow()
  val pending: StateFlow<Boolean> = mutablePending.asStateFlow()
  private var job: Job? = null
  private var activeRequest: Long? = null
  private var destination: CompletableDeferred<Destination>? = null
  private var cleared = false

  private data class Destination(val uri: String?, val unavailable: Boolean = false)

  private val initialization = viewModelScope.launch {
    try {
      withContext(ioDispatcher) { cleanupAbandoned() }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      mutableState.value = DataExportState.Failed(ExportFailure.PREPARATION)
    }
  }

  fun export(format: ExportFormat) {
    if (cleared || mutablePending.value) return
    mutablePending.value = true
    mutableState.value = DataExportState.Preparing(format)
    job = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
      var artifact: ExportArtifact? = null
      var result: DataExportState = DataExportState.Cancelled
      var failure = ExportFailure.PREPARATION
      try {
        initialization.join()
        withContext(ioDispatcher) {
          artifact = prepare(format) { processed ->
            mutableState.value = DataExportState.Preparing(format, processed)
          }
        }
        currentCoroutineContext().ensureActive()
        val ready = requireNotNull(artifact)
        val id = requestIds.incrementAndGet()
        val selection = CompletableDeferred<Destination>()
        destination = selection
        activeRequest = id
        mutableState.value = DataExportState.AwaitingDestination(ready)
        mutableRequest.value = ExportDestinationRequest(id, format, ready.suggestedName)
        val selected = selection.await()
        result = when {
          selected.unavailable -> DataExportState.Failed(ExportFailure.SELECTOR_UNAVAILABLE)
          selected.uri == null -> DataExportState.Cancelled
          else -> {
            failure = ExportFailure.SAVE
            withContext(ioDispatcher) {
              copyExportDocument(ready, selected.uri, openDestination)
            }
            DataExportState.Success(ExportSummary(ready.format, ready.suggestedName, ready.metadata.rowCounts))
          }
        }
      } catch (_: CancellationException) {
        result = DataExportState.Cancelled
      } catch (_: Exception) {
        result = DataExportState.Failed(failure)
      } finally {
        activeRequest = null
        destination = null
        mutableRequest.value = null
        try {
          withContext(NonCancellable + ioDispatcher) { artifact?.let { cleanup(it) } }
        } catch (_: Exception) {
          if (result != DataExportState.Cancelled) result = DataExportState.Failed(failure)
        }
        mutableState.value = result
        mutablePending.value = false
      }
    }
  }

  fun consumeDestinationRequest(id: Long): Boolean {
    if (mutableRequest.value?.id != id) return false
    mutableRequest.value = null
    return true
  }

  fun destinationSelected(id: Long, uri: String?) {
    if (activeRequest != id || mutableState.value !is DataExportState.AwaitingDestination) return
    mutableState.value = DataExportState.Saving
    mutableRequest.value = null
    destination?.complete(Destination(uri))
  }

  fun selectorUnavailable(id: Long) {
    if (activeRequest != id || mutableState.value !is DataExportState.AwaitingDestination) return
    mutableState.value = DataExportState.Saving
    mutableRequest.value = null
    destination?.complete(Destination(null, unavailable = true))
  }

  fun cancel() {
    activeRequest = null
    mutableRequest.value = null
    job?.cancel()
  }

  override fun onCleared() {
    cleared = true
    cancel()
    super.onCleared()
  }

  companion object {
    private val requestIds = AtomicLong(UUID.randomUUID().mostSignificantBits)

    fun factory(
      container: AppContainer,
      openDestination: suspend (String) -> OutputStream?,
      operationPending: Boolean,
    ): ViewModelProvider.Factory = viewModelFactory {
      initializer {
        val exporter = container.dataExporter
        DataExportViewModel(exporter::prepare, openDestination, exporter::cleanup,
          exporter::cleanupAbandoned, Dispatchers.IO, operationPending)
      }
    }
  }
}
