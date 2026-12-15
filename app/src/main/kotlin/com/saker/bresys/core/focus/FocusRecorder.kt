package com.saker.bresys.core.focus

import com.saker.bresys.core.data.EventRepository
import com.saker.bresys.core.events.Event
import java.time.Clock
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * `load`, `save` e `clear` sao a sessao no DataStore, injetadas por lambda para o teste rodar em
 * memoria. O evento e gravado antes de limpar: uma queda no meio deixa a sessao, e o proximo `finish`
 * colide na `dedupe_key` e devolve o mesmo evento em vez de gravar outro.
 */
class FocusRecorder(
  private val events: EventRepository,
  private val clock: Clock,
  private val load: suspend () -> FocusSession?,
  private val save: suspend (FocusSession) -> Unit,
  private val clear: suspend () -> Unit,
) {
  private val mutex = Mutex()

  /** Com sessao ativa devolve a ativa e ignora os argumentos. */
  suspend fun start(planned: Int, itemId: String?, title: String?): FocusSession {
    require(planned > 0) { "Duracao invalida: $planned" }
    return mutex.withLock {
      load() ?: FocusSession(
        startedAt = clock.instant().truncatedTo(ChronoUnit.MILLIS),
        plannedMinutes = planned,
        itemId = itemId,
        title = title?.takeIf { it.isNotBlank() },
      ).also { save(it) }
    }
  }

  /** Nulo sem sessao, ou quando `STOPPED` nao alcancou 1 minuto (a sessao e limpa do mesmo jeito). */
  suspend fun finish(outcome: FocusOutcome): Event? = mutex.withLock { finishLocked(outcome) }

  /** Limpa a sessao sem gravar evento. Passa pelo mesmo `Mutex` para nao disputar com o alarme. */
  suspend fun discard() = mutex.withLock { if (load() != null) clear() }

  suspend fun finishIfDue(): Event? =
    mutex.withLock {
      val session = load() ?: return@withLock null
      if (clock.instant() < session.endsAt) null else finishLocked(FocusOutcome.COMPLETED)
    }

  private suspend fun finishLocked(outcome: FocusOutcome): Event? {
    val session = load() ?: return null
    val event = focusEvent(session, clock.instant(), outcome, UUID.randomUUID().toString())
    val recorded = event?.let { events.byId(events.record(it)) ?: it }
    clear()
    return recorded
  }
}
