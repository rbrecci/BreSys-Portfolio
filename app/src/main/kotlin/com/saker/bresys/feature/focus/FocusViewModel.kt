package com.saker.bresys.feature.focus

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.saker.bresys.core.data.EventRepository
import com.saker.bresys.core.data.Item
import com.saker.bresys.core.data.ItemRepository
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.focus.FocusDaySummary
import com.saker.bresys.core.focus.FocusEndReceiver
import com.saker.bresys.core.focus.FocusOutcome
import com.saker.bresys.core.focus.FocusRecorder
import com.saker.bresys.core.focus.FocusService
import com.saker.bresys.core.focus.FocusSession
import com.saker.bresys.core.focus.FocusStatus
import com.saker.bresys.core.focus.elapsedMinutes
import com.saker.bresys.core.focus.focusDaySummary
import com.saker.bresys.core.focus.focusStatus
import com.saker.bresys.core.items.TASK_KIND
import com.saker.bresys.core.items.buildBoard
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** O servico so marca `isAlive` depois de `startForeground`; sem esta folga a sessao nova piscaria como interrompida. */
private const val SERVICE_START_GRACE_SECONDS = 5L

private const val TASK_CHOICES_LIMIT = 10

const val SHORT_FOCUS_NOTICE = "Menos de 1 minuto não conta."

data class FocusUiState(
  val now: Instant,
  val status: FocusStatus = FocusStatus.IDLE,
  val session: FocusSession? = null,
  val summary: FocusDaySummary = FocusDaySummary(sessions = 0, minutes = 0),
  /** Tarefas abertas para escolher ao iniciar, atrasadas e de hoje primeiro. */
  val tasks: List<Item> = emptyList(),
) {
  /** Zero fora de uma sessao e depois do fim. */
  val remainingSeconds: Long =
    session?.let { Duration.between(now, it.endsAt).seconds.coerceAtLeast(0) } ?: 0L

  val elapsedMinutes: Int = session?.let { elapsedMinutes(it, now) } ?: 0
}

class FocusViewModel(
  private val recorder: FocusRecorder,
  private val sessions: Flow<FocusSession?>,
  events: EventRepository,
  items: ItemRepository,
  private val clock: Clock,
  private val zone: ZoneId,
  private val serviceAlive: () -> Boolean,
  private val startService: (FocusSession) -> Unit,
  private val stopService: () -> Unit,
  private val cancelAlarm: () -> Unit,
) : ViewModel() {

  private val today = flow { emit(LocalDate.now(clock.withZone(zone))) }

  private val ticker = flow {
    while (true) {
      emit(clock.instant())
      delay(1_000)
    }
  }

  private var launchedUntil: Instant? = null

  /** Ignora o toque que chega com uma acao ainda em andamento. */
  private var acting = false

  private val _notice = MutableStateFlow<String?>(null)
  val notice: StateFlow<String?> = _notice

  @OptIn(ExperimentalCoroutinesApi::class)
  val uiState: StateFlow<FocusUiState> =
    today
      .flatMapLatest { date ->
        combine(
          sessions,
          ticker,
          events.observeDay(date).map(::focusDaySummary),
          items.observeByKind(TASK_KIND).map { rows -> taskChoices(rows, date) },
        ) { session, now, summary, tasks ->
          val alive = serviceAlive() || launchedUntil?.let { now < it } == true
          FocusUiState(
            now = now,
            status = focusStatus(session, now, alive),
            session = session,
            summary = summary,
            tasks = tasks,
          )
        }
      }
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FocusUiState(now = clock.instant()))

  /** Com sessao ativa nao faz nada: nem outra sessao, nem outro servico. */
  fun start(plannedMinutes: Int, task: Item?) {
    act {
      if (sessions.first() != null) return@act
      val session = recorder.start(plannedMinutes, task?.id, task?.title)
      runService(session)
    }
  }

  /** O servico fecha a sessao sozinho; a tela so avisa quando o que ele vai gravar nao conta. */
  fun stop() {
    viewModelScope.launch {
      val session = sessions.first() ?: return@launch
      val short = elapsedMinutes(session, clock.instant()) < 1
      stopService()
      if (short) _notice.value = SHORT_FOCUS_NOTICE
    }
  }

  /** Reinicia o servico com o `endsAt` original. Depois do fim a tela recalcula e cai em `ENDED_UNRECORDED`. */
  fun resume() {
    act {
      val session = sessions.first() ?: return@act
      if (clock.instant() >= session.endsAt) return@act
      runService(session)
    }
  }

  /** Depois do fim grava o planejado; antes dele, os minutos que passaram. */
  fun registerAndClose() {
    act {
      val session = sessions.first() ?: return@act
      val outcome = if (clock.instant() >= session.endsAt) FocusOutcome.COMPLETED else FocusOutcome.STOPPED
      val recorded = recorder.finish(outcome)
      cancelAlarm()
      if (recorded == null) _notice.value = SHORT_FOCUS_NOTICE
    }
  }

  fun discard() {
    act {
      recorder.discard()
      cancelAlarm()
    }
  }

  fun dismissNotice() {
    _notice.value = null
  }

  private fun runService(session: FocusSession) {
    launchedUntil = clock.instant().plusSeconds(SERVICE_START_GRACE_SECONDS)
    startService(session)
  }

  private fun act(block: suspend () -> Unit) {
    if (acting) return
    acting = true
    viewModelScope.launch {
      try {
        block()
      } finally {
        acting = false
      }
    }
  }

  private fun taskChoices(rows: List<Item>, date: LocalDate): List<Item> {
    val board = buildBoard(rows, date)
    return (board.overdue + board.today + board.inbox + board.upcoming + board.zombies).take(TASK_CHOICES_LIMIT)
  }

  companion object {
    fun factory(container: AppContainer, zone: ZoneId, context: Context): ViewModelProvider.Factory =
      viewModelFactory {
        val app = context.applicationContext
        initializer {
          FocusViewModel(
            recorder = container.focusRecorder,
            sessions = container.appPrefs.observeFocusSession(),
            events = container.events,
            items = container.items,
            clock = container.clock,
            zone = zone,
            serviceAlive = { FocusService.isAlive },
            startService = { FocusService.start(app, it) },
            stopService = { FocusService.stop(app) },
            cancelAlarm = { FocusEndReceiver.cancel(app) },
          )
        }
      }
  }
}
