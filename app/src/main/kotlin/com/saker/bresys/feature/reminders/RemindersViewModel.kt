package com.saker.bresys.feature.reminders

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.saker.bresys.core.body.MedicineAdherence
import com.saker.bresys.core.body.calculateMedicineAdherence
import com.saker.bresys.core.data.EventRepository
import com.saker.bresys.core.data.Reminder
import com.saker.bresys.core.data.ReminderKind
import com.saker.bresys.core.data.ReminderLogRepository
import com.saker.bresys.core.data.ReminderRepository
import com.saker.bresys.core.data.ReminderSchedule
import com.saker.bresys.core.data.SilentWindow
import com.saker.bresys.core.data.lastRegistrationAt
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.events.TimelineFilter
import com.saker.bresys.core.notify.Notifier
import com.saker.bresys.core.notify.ReminderScheduler
import com.saker.bresys.feature.water.VibrationPreset
import java.time.Clock
import java.time.Duration
import java.time.LocalTime
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

const val MIN_EVERY_MINUTES = 5
const val MAX_EVERY_MINUTES = 480

/**
 * Salvar exige nome e alguma agenda. O intervalo so vale na faixa util: com horario fixo
 * ele e descartado ao gravar, entao um valor fora da faixa nao bloqueia.
 */
fun canSaveReminder(name: String, atTimes: List<LocalTime>, everyMinutes: Int?): Boolean =
  name.isNotBlank() &&
    (atTimes.isNotEmpty() || (everyMinutes != null && everyMinutes in MIN_EVERY_MINUTES..MAX_EVERY_MINUTES))

data class MedicineAdherenceUiState(val adherence: MedicineAdherence, val pausedByIgnored: Boolean)

class RemindersViewModel(
  private val reminders: ReminderRepository,
  private val scheduler: ReminderScheduler,
  private val notifier: Notifier,
  private val logs: ReminderLogRepository,
  private val events: EventRepository,
  private val clock: Clock,
  scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : ViewModel(scope) {

  val uiState: StateFlow<List<Reminder>> =
    reminders
      .observeAll()
      .map { list ->
        list.sortedWith(
          compareBy<Reminder> { it.kind != ReminderKind.WATER }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name },
        )
      }
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

  @OptIn(ExperimentalCoroutinesApi::class)
  val medicineAdherence: StateFlow<Map<String, MedicineAdherenceUiState>> =
    flow {
      while (true) {
        emit(clock.instant())
        delay(60_000)
      }
    }.flatMapLatest { tick ->
      // As consultas fixam o corte ao nascer, por isso sao refeitas a cada minuto.
      combine(
        reminders.observeAll(),
        logs.observeRecent(window = ADHERENCE_WINDOW),
        events.observeTimeline(
          TimelineFilter(
            types = setOf(EventType.HABIT_CHECK),
            statuses = setOf(EventStatus.CONFIRMED),
            from = tick.minus(ADHERENCE_WINDOW),
          ),
          limit = Int.MAX_VALUE,
        ),
      ) { list, recent, checks ->
        val now = clock.instant()
        list.filter { it.kind == ReminderKind.MEDICINE }.associate { reminder ->
          val registeredAt = events.lastRegistrationAt(reminder)
          val ignored = logs.consecutiveIgnored(reminder.id, registeredAt)
          reminder.id to MedicineAdherenceUiState(
            adherence = calculateMedicineAdherence(reminder, recent, checks, now),
            pausedByIgnored = reminder.enabled && ignored >= reminder.skipAfterIgnored,
          )
        }
      }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

  /**
   * O alarme sai antes do DELETE porque depois dele o agendador nao acha mais o
   * lembrete, e o `PendingIntent` ficaria vivo no sistema. O log some pelo CASCADE.
   */
  fun delete(id: String) {
    viewModelScope.launch {
      scheduler.cancel(id)
      notifier.cancelReminder(id)
      reminders.delete(id)
    }
  }

  companion object {
    private val ADHERENCE_WINDOW: Duration = Duration.ofDays(7)

    fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
      initializer {
        RemindersViewModel(
          reminders = container.reminders,
          scheduler = container.scheduler,
          notifier = container.notifier,
          logs = container.reminderLogs,
          events = container.events,
          clock = container.clock,
        )
      }
    }
  }
}

data class ReminderEditUiState(
  val loading: Boolean = false,
  val notFound: Boolean = false,
  val name: String = "",
  val kind: ReminderKind = ReminderKind.STRETCH,
  val enabled: Boolean = true,
  val atTimes: List<LocalTime> = emptyList(),
  val everyMinutes: Int? = 60,
  val from: LocalTime = LocalTime.of(8, 0),
  val to: LocalTime = LocalTime.of(22, 0),
  val silentWindows: List<SilentWindow> = emptyList(),
  val vibration: VibrationPreset = VibrationPreset.TWO_SHORT,
  val escalate: Boolean = false,
  val skipAfterIgnored: Int = 3,
  val saving: Boolean = false,
  val saved: Boolean = false,
) {
  val canSave: Boolean
    get() = !loading && !notFound && !saving && !saved && canSaveReminder(name, atTimes, everyMinutes)
}

class ReminderEditViewModel(
  private val reminders: ReminderRepository,
  private val scheduler: ReminderScheduler,
  private val notifier: Notifier,
  private val reminderId: String?,
) : ViewModel() {

  // O id de um lembrete novo nasce aqui e nao no salvar, para dois toques em Salvar
  // gravarem o mesmo lembrete em vez de dois.
  private val id: String = reminderId ?: UUID.randomUUID().toString()

  private var existing: Reminder? = null

  private val _uiState = MutableStateFlow(ReminderEditUiState(loading = reminderId != null))
  val uiState: StateFlow<ReminderEditUiState> = _uiState.asStateFlow()

  init {
    if (reminderId != null) {
      viewModelScope.launch {
        val found = reminders.byId(reminderId)
        existing = found
        _uiState.update { if (found == null) it.copy(loading = false, notFound = true) else found.toUiState() }
      }
    }
  }

  fun setName(value: String) = edit { copy(name = value) }

  fun setKind(value: ReminderKind) = edit { copy(kind = value) }

  fun setEnabled(value: Boolean) = edit { copy(enabled = value) }

  fun addTime(value: LocalTime) = edit { copy(atTimes = (atTimes + value).distinct().sorted()) }

  fun removeTime(index: Int) = edit { copy(atTimes = atTimes.filterIndexed { position, _ -> position != index }) }

  fun setEveryMinutes(value: Int?) = edit { copy(everyMinutes = value) }

  fun setFrom(value: LocalTime) = edit { copy(from = value) }

  fun setTo(value: LocalTime) = edit { copy(to = value) }

  fun addSilentWindow(window: SilentWindow) = edit { copy(silentWindows = silentWindows + window) }

  fun removeSilentWindow(index: Int) = edit {
    copy(silentWindows = silentWindows.filterIndexed { position, _ -> position != index })
  }

  fun setVibration(preset: VibrationPreset) = edit { copy(vibration = preset) }

  fun setEscalate(value: Boolean) = edit { copy(escalate = value) }

  fun setSkipAfterIgnored(value: Int) = edit { copy(skipAfterIgnored = value.coerceIn(1, 10)) }

  fun save() {
    val state = _uiState.value
    if (!state.canSave) return
    _uiState.value = state.copy(saving = true)
    viewModelScope.launch {
      val reminder = state.toReminder()
      reminders.upsert(reminder)
      // Canal e alarme na hora: sem isso o lembrete novo so existiria no proximo boot.
      notifier.ensureChannel(reminder)
      scheduler.schedule(reminder)
      _uiState.update { it.copy(saving = false, saved = true) }
    }
  }

  private fun edit(block: ReminderEditUiState.() -> ReminderEditUiState) {
    _uiState.update { it.block() }
  }

  private fun Reminder.toUiState() =
    ReminderEditUiState(
      name = name,
      kind = kind,
      enabled = enabled,
      atTimes = schedule.atTimes,
      everyMinutes = schedule.everyMinutes,
      from = schedule.from,
      to = schedule.to,
      silentWindows = silentWindows,
      vibration = VibrationPreset.matching(vibrationPattern),
      escalate = escalate,
      skipAfterIgnored = skipAfterIgnored,
    )

  private fun ReminderEditUiState.toReminder(): Reminder {
    val base = existing ?: Reminder(id = id, name = "", kind = kind, schedule = ReminderSchedule())
    return base.copy(
      name = name.trim(),
      kind = kind,
      enabled = enabled,
      schedule =
        ReminderSchedule(
          everyMinutes = if (atTimes.isEmpty()) everyMinutes else null,
          from = from,
          to = to,
          atTimes = atTimes,
        ),
      vibrationPattern = vibration.pattern,
      silentWindows = silentWindows,
      escalate = escalate,
      skipAfterIgnored = skipAfterIgnored,
      channelId = "${kind.wire}_${vibration.id}",
    )
  }

  companion object {
    fun factory(container: AppContainer, reminderId: String?): ViewModelProvider.Factory = viewModelFactory {
      initializer {
        ReminderEditViewModel(
          reminders = container.reminders,
          scheduler = container.scheduler,
          notifier = container.notifier,
          reminderId = reminderId,
        )
      }
    }
  }
}
