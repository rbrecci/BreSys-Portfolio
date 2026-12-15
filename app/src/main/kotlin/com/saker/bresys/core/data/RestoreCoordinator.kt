package com.saker.bresys.core.data

import com.saker.bresys.core.remote.RemoteSource
import com.saker.bresys.core.remote.RestorePageResult
import com.saker.bresys.core.remote.RestoreTable
import java.time.Clock
import java.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class RestoreCycleResult { SUCCESS, RETRY, FAILURE, NOT_CONFIGURED }

class RestoreCoordinator(
  private val source: RemoteSource,
  private val applyPage: suspend (RestoreTable, RestorePageResult.Page, String) -> Unit,
  private val dao: RestoreDao,
  private val ownerId: suspend () -> String?,
  private val clock: Clock,
  private val mutex: Mutex,
  private val finalizeScheduling: suspend () -> Unit,
  private val authRejected: () -> Boolean = { false },
) {
  @Volatile private var revision = 0L
  private var lastResult = RestoreCycleResult.SUCCESS

  suspend fun run(manual: Boolean = false): RestoreCycleResult {
    val requestedRevision = revision
    return mutex.withLock {
      if (requestedRevision != revision) return@withLock lastResult
      runLocked(manual).also {
        lastResult = it
        revision++
      }
    }
  }

  private suspend fun runLocked(manual: Boolean): RestoreCycleResult {
    var state = checkNotNull(dao.state()) { "Restauração sem estado inicial" }
    val finished = state.phase in listOf(RestorePhase.COMPLETE, RestorePhase.PARTIAL, RestorePhase.SKIPPED)
    if (finished && !manual) return RestoreCycleResult.SUCCESS

    val started = clock.instant()
    state = state.copy(lastAttemptAt = started)
    if (finished) {
      state = state.copy(
        phase = RestorePhase.PENDING, lastId = null, startedAt = started,
        resumePhase = null, resumeId = null,
      )
    }
    dao.saveState(state)
    if (!source.isConfigured && state.phase != RestorePhase.SCHEDULING) {
      dao.saveState(state.copy(lastError = "Restauração não configurada"))
      return RestoreCycleResult.NOT_CONFIGURED
    }

    try {
      if (state.phase != RestorePhase.SCHEDULING) {
        val owner = ownerId()
        if (owner == null) {
          if (authRejected()) {
            // O servidor recusou o login: repetir com backoff só insiste numa credencial errada.
            dao.saveState(state.failed(started, "Login recusado pelo servidor ao restaurar"))
            return RestoreCycleResult.FAILURE
          }
          dao.saveState(state.copy(lastError = "Sessão indisponível para restaurar"))
          return RestoreCycleResult.RETRY
        }
        if (state.ownerId != null && state.ownerId != owner) {
          dao.saveState(state.failed(started, "O dono da sessão difere do dono da restauração"))
          return RestoreCycleResult.FAILURE
        }
        state = when {
          state.phase == RestorePhase.PENDING -> state.copy(
            phase = RestorePhase.REMINDERS, lastId = null, startedAt = started,
            resumePhase = null, resumeId = null,
          )
          state.phase == RestorePhase.FAILED -> state.copy(
            phase = checkNotNull(state.resumePhase), lastId = state.resumeId,
            resumePhase = null, resumeId = null,
          )
          else -> state
        }.copy(ownerId = owner, lastError = null)
        dao.saveState(state)

        var pages = 0
        while (state.phase != RestorePhase.SCHEDULING) {
          if (pages >= 10 || Duration.between(started, clock.instant()) >= Duration.ofMinutes(2)) {
            return RestoreCycleResult.RETRY
          }
          val table = RestoreTable.entries.single { it.wire == state.phase }
          when (val page = source.readPage(table, state.lastId, owner)) {
            is RestorePageResult.Page -> {
              pages++
              if (page.rows.isEmpty()) {
                val next = when (table) {
                  RestoreTable.REMINDERS -> RestorePhase.EVENTS
                  RestoreTable.EVENTS -> RestorePhase.REMINDER_LOGS
                  RestoreTable.REMINDER_LOGS -> RestorePhase.ITEMS
                  RestoreTable.ITEMS -> RestorePhase.RULES
                  RestoreTable.RULES -> RestorePhase.SCHEDULING
                }
                state = state.copy(phase = next, lastId = null)
                dao.saveState(state)
              } else {
                applyPage(table, page, owner)
                state = checkNotNull(dao.state())
              }
            }
            is RestorePageResult.Unavailable -> {
              dao.saveState(state.copy(lastError = "Rede indisponível durante a restauração (${page.cause::class.java.simpleName})"))
              return RestoreCycleResult.RETRY
            }
            RestorePageResult.Unauthorized -> {
              dao.saveState(state.failed(started, "Sessão recusada ao restaurar"))
              return RestoreCycleResult.FAILURE
            }
            is RestorePageResult.Rejected -> {
              dao.saveState(state.failed(started, "Leitura da restauração recusada (HTTP ${page.status})"))
              return RestoreCycleResult.FAILURE
            }
          }
        }
      }

      finalizeScheduling()
      val partial = dao.observeIssueCount().first() > 0
      dao.saveState(state.copy(
        phase = if (partial) RestorePhase.PARTIAL else RestorePhase.COMPLETE,
        lastSuccessAt = if (partial) state.lastSuccessAt else clock.instant(),
        lastError = null, resumePhase = null, resumeId = null,
      ))
      return RestoreCycleResult.SUCCESS
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (failure: Exception) {
      val current = checkNotNull(dao.state())
      if (current.phase == RestorePhase.SCHEDULING) {
        dao.saveState(current.copy(lastError = "Dados recuperados; falta reagendar lembretes (${failure::class.java.simpleName})"))
        return RestoreCycleResult.RETRY
      }
      dao.saveState(current.failed(started, "Não foi possível aplicar a restauração (${failure::class.java.simpleName})"))
      return RestoreCycleResult.FAILURE
    }
  }
}
