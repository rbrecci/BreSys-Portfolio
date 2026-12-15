package com.saker.bresys.feature.water

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.saker.bresys.core.data.Reminder
import com.saker.bresys.core.data.ReminderKind
import com.saker.bresys.core.data.ReminderRepository
import com.saker.bresys.core.data.ReminderSchedule
import com.saker.bresys.core.data.SilentWindow
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.hydration.WaterGoalRepository
import com.saker.bresys.core.hydration.WaterGoalState
import com.saker.bresys.core.notify.Notifier
import com.saker.bresys.core.notify.ReminderScheduler
import com.saker.bresys.core.weather.WeatherCity
import com.saker.bresys.core.weather.WeatherRepository
import com.saker.bresys.core.weather.WeatherSearchState
import java.time.LocalTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Padroes de vibracao oferecidos na tela. O id entra no nome do canal porque canal
 * criado e imutavel: trocar de padrao exige canal novo em vez de editar o antigo.
 */
enum class VibrationPreset(val id: String, val label: String, val pattern: List<Long>) {
  TWO_SHORT("two_short", "Dois toques curtos", listOf(0, 180, 120, 180)),
  ONE_LONG("one_long", "Um toque longo", listOf(0, 500)),
  THREE_SHORT("three_short", "Três toques curtos", listOf(0, 120, 80, 120, 80, 120)),
  SOFT_PULSE("soft_pulse", "Pulso suave", listOf(0, 80, 220, 80));

  companion object {
    fun matching(pattern: List<Long>): VibrationPreset =
      entries.firstOrNull { it.pattern == pattern } ?: TWO_SHORT
  }
}

data class WaterSettingsUiState(
  val enabled: Boolean = true,
  val everyMinutes: Int = 60,
  val from: LocalTime = LocalTime.of(8, 0),
  val to: LocalTime = LocalTime.of(22, 0),
  val silentWindows: List<SilentWindow> = emptyList(),
  val vibration: VibrationPreset = VibrationPreset.TWO_SHORT,
  val dailyTargetMl: Double = 2_000.0,
  val cupSizeMl: Double = 500.0,
  val escalate: Boolean = false,
  val skipAfterIgnored: Int = 3,
  val saved: Boolean = false,
  val hydration: WaterGoalState? = null,
  val citySearch: WeatherSearchState = WeatherSearchState(),
  val citySearchRequested: Boolean = false,
)

class WaterSettingsViewModel(
  private val reminders: ReminderRepository,
  private val scheduler: ReminderScheduler,
  private val notifier: Notifier,
  private val waterGoals: WaterGoalRepository,
  private val weather: WeatherRepository,
  private val saveAdaptiveEnabled: suspend (Boolean) -> Unit,
  scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : ViewModel(scope) {

  private val _uiState = MutableStateFlow(WaterSettingsUiState())
  val uiState: StateFlow<WaterSettingsUiState> = _uiState.asStateFlow()

  init {
    viewModelScope.launch {
      reminders.observeAll().map { list -> list.firstOrNull { it.kind == ReminderKind.WATER } }
        .distinctUntilChanged().collect { existing ->
          val settings = existing?.toUiState() ?: WaterSettingsUiState()
          _uiState.update { current ->
            settings.copy(
              saved = current.saved,
              hydration = current.hydration,
              citySearch = current.citySearch,
              citySearchRequested = current.citySearchRequested,
            )
          }
        }
    }
    viewModelScope.launch {
      waterGoals.observe().collect { hydration -> _uiState.update { it.copy(hydration = hydration) } }
    }
    viewModelScope.launch {
      weather.search.collect { search -> _uiState.update { it.copy(citySearch = search) } }
    }
    viewModelScope.launch {
      if (waterGoals.readSnapshot().adaptiveEnabled) weather.refresh()
    }
  }

  fun setAdaptiveEnabled(value: Boolean) {
    viewModelScope.launch {
      saveAdaptiveEnabled(value)
      if (value) weather.refresh()
    }
  }

  fun setCityQuery(query: String) {
    _uiState.update { it.copy(citySearchRequested = false) }
    weather.updateSearchQuery(query)
  }

  fun searchCities() {
    _uiState.update { it.copy(citySearchRequested = true) }
    viewModelScope.launch { weather.searchCities() }
  }

  fun selectCity(city: WeatherCity) {
    viewModelScope.launch {
      weather.selectCity(city)
      if (waterGoals.readSnapshot().adaptiveEnabled) weather.refresh()
    }
  }

  fun removeCity() {
    viewModelScope.launch { weather.selectCity(null) }
  }

  fun refreshWeather() {
    viewModelScope.launch { weather.refresh(force = true) }
  }

  fun setEnabled(value: Boolean) = edit { copy(enabled = value) }

  fun setEveryMinutes(value: Int) = edit { copy(everyMinutes = value.coerceIn(5, 480)) }

  fun setFrom(value: LocalTime) = edit { copy(from = value) }

  fun setTo(value: LocalTime) = edit { copy(to = value) }

  fun addSilentWindow(window: SilentWindow) = edit { copy(silentWindows = silentWindows + window) }

  fun removeSilentWindow(index: Int) = edit {
    copy(silentWindows = silentWindows.filterIndexed { position, _ -> position != index })
  }

  fun setVibration(preset: VibrationPreset) = edit { copy(vibration = preset) }

  fun setDailyTarget(value: Double) = edit { copy(dailyTargetMl = value.coerceAtLeast(0.0)) }

  fun setCupSize(value: Double) = edit { copy(cupSizeMl = value.coerceAtLeast(1.0)) }

  fun setEscalate(value: Boolean) = edit { copy(escalate = value) }

  fun setSkipAfterIgnored(value: Int) = edit { copy(skipAfterIgnored = value.coerceIn(1, 10)) }

  fun save() {
    val state = _uiState.value
    viewModelScope.launch {
      val reminder = state.toReminder()
      reminders.upsert(reminder)
      // Trocar o padrao de vibracao troca o id do canal. Sem criar o canal novo aqui
      // ele so nasceria na primeira notificacao, e ate entao a tela de diagnostico leria
      // um canal que nao existe e o botao dela abriria o nada.
      notifier.ensureChannel(reminder)
      scheduler.schedule(reminder)
      _uiState.update { it.copy(saved = true) }
    }
  }

  fun acknowledgeSaved() = edit { copy(saved = false) }

  private fun edit(block: WaterSettingsUiState.() -> WaterSettingsUiState) {
    _uiState.update { it.block() }
  }

  private fun Reminder.toUiState() =
    WaterSettingsUiState(
      enabled = enabled,
      everyMinutes = schedule.everyMinutes ?: 60,
      from = schedule.from,
      to = schedule.to,
      silentWindows = silentWindows,
      vibration = VibrationPreset.matching(vibrationPattern),
      dailyTargetMl = dailyTarget ?: 2_000.0,
      cupSizeMl = stepQuantity,
      escalate = escalate,
      skipAfterIgnored = skipAfterIgnored,
    )

  private fun WaterSettingsUiState.toReminder() =
    Reminder(
      id = WATER_REMINDER_ID,
      name = "Agua",
      kind = ReminderKind.WATER,
      enabled = enabled,
      schedule = ReminderSchedule(everyMinutes = everyMinutes, from = from, to = to),
      vibrationPattern = vibration.pattern,
      silentWindows = silentWindows,
      escalate = escalate,
      skipAfterIgnored = skipAfterIgnored,
      stepQuantity = cupSizeMl,
      stepUnit = "ml",
      dailyTarget = dailyTargetMl,
      channelId = "water_${vibration.id}",
    )

  companion object {
    /** Um aparelho, um usuario, um lembrete de agua. Id fixo evita duplicata ao salvar. */
    const val WATER_REMINDER_ID = "water"

    fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
      initializer {
        WaterSettingsViewModel(
          reminders = container.reminders,
          scheduler = container.scheduler,
          notifier = container.notifier,
          waterGoals = container.waterGoals,
          weather = container.weather,
          saveAdaptiveEnabled = container.appPrefs::saveWaterAdaptiveEnabled,
        )
      }
    }
  }
}
