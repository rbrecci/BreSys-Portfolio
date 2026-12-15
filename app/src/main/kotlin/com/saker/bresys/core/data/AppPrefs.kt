package com.saker.bresys.core.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.saker.bresys.core.focus.FocusSession
import com.saker.bresys.core.weather.WeatherCache
import com.saker.bresys.core.weather.WeatherCity
import com.saker.bresys.core.weather.WeatherPreferences
import com.saker.bresys.core.weather.decodeWeatherCache
import com.saker.bresys.core.weather.decodeWeatherCity
import com.saker.bresys.core.weather.encodeWeatherCache
import com.saker.bresys.core.weather.encodeWeatherCity
import androidx.datastore.preferences.preferencesDataStore
import java.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.appPrefsDataStore by preferencesDataStore(name = "app_prefs")

/**
 * Preferencias e estado do aparelho, fora da exportacao: nao e dado do usuario, e o que o
 * app precisa lembrar sobre si mesmo.
 *
 * O conjunto de avisos e o carimbo da varredura da agenda sao gravados juntos, na mesma
 * edicao, porque um sem o outro daria "varri" sem lembrar o que avisou, ou o contrario.
 */
class AppPrefs(context: Context) {

  private val context = context.applicationContext

  fun observeLastAgendaSweep(): Flow<Instant?> =
    context.appPrefsDataStore.data.map { prefs ->
      prefs[AGENDA_SWEPT_AT]?.let(Instant::ofEpochMilli)
    }

  /** Chaves `itemId:ocorrencia:diasAte` dos avisos que ja sairam; no orcamento o ultimo trecho e o limiar. */
  suspend fun agendaNotified(): Set<String> =
    context.appPrefsDataStore.data.first()[AGENDA_NOTIFIED].orEmpty()

  suspend fun saveAgendaSweep(at: Instant, notified: Set<String>) {
    context.appPrefsDataStore.edit { prefs ->
      prefs[AGENDA_SWEPT_AT] = at.toEpochMilli()
      prefs[AGENDA_NOTIFIED] = notified
    }
  }

  suspend fun focusSession(): FocusSession? = context.appPrefsDataStore.data.first().toFocusSession()

  fun observeFocusSession(): Flow<FocusSession?> = context.appPrefsDataStore.data.map { it.toFocusSession() }

  /** Item e titulo ausentes sao removidos, senao os de uma sessao anterior vazariam para esta. */
  suspend fun saveFocusSession(session: FocusSession) {
    context.appPrefsDataStore.edit { prefs ->
      prefs[FOCUS_STARTED_AT] = session.startedAt.toEpochMilli()
      prefs[FOCUS_PLANNED_MIN] = session.plannedMinutes
      session.itemId?.let { prefs[FOCUS_ITEM_ID] = it } ?: prefs.remove(FOCUS_ITEM_ID)
      session.title?.let { prefs[FOCUS_TITLE] = it } ?: prefs.remove(FOCUS_TITLE)
    }
  }

  suspend fun clearFocusSession() {
    context.appPrefsDataStore.edit { prefs ->
      prefs.remove(FOCUS_STARTED_AT)
      prefs.remove(FOCUS_PLANNED_MIN)
      prefs.remove(FOCUS_ITEM_ID)
      prefs.remove(FOCUS_TITLE)
    }
  }

  fun observeWeather(): Flow<WeatherPreferences> = context.appPrefsDataStore.data.map { prefs ->
    WeatherPreferences(
      city = decodeWeatherCity(prefs[WEATHER_CITY]),
      cache = decodeWeatherCache(prefs[WEATHER_CACHE]),
      adaptiveEnabled = prefs[WATER_ADAPTIVE_ENABLED] ?: true,
    )
  }

  suspend fun saveWeatherCity(city: WeatherCity?) {
    context.appPrefsDataStore.edit { prefs ->
      city?.let { prefs[WEATHER_CITY] = encodeWeatherCity(it) } ?: prefs.remove(WEATHER_CITY)
      prefs.remove(WEATHER_CACHE)
    }
  }

  /** A cidade pode mudar enquanto o HTTP esta em andamento. A checagem e a escrita sao atomicas. */
  suspend fun saveWeatherCache(cache: WeatherCache): Boolean {
    var saved = false
    context.appPrefsDataStore.edit { prefs ->
      if (decodeWeatherCity(prefs[WEATHER_CITY])?.id == cache.cityId) {
        prefs[WEATHER_CACHE] = encodeWeatherCache(cache)
        saved = true
      }
    }
    return saved
  }

  suspend fun saveWaterAdaptiveEnabled(enabled: Boolean) {
    context.appPrefsDataStore.edit { prefs -> prefs[WATER_ADAPTIVE_ENABLED] = enabled }
  }

  private fun Preferences.toFocusSession(): FocusSession? {
    val startedAt = this[FOCUS_STARTED_AT] ?: return null
    val planned = this[FOCUS_PLANNED_MIN] ?: return null
    return FocusSession(Instant.ofEpochMilli(startedAt), planned, this[FOCUS_ITEM_ID], this[FOCUS_TITLE])
  }

  private companion object {
    val AGENDA_SWEPT_AT = longPreferencesKey("agenda_swept_at")
    val AGENDA_NOTIFIED = stringSetPreferencesKey("agenda_notified")
    val FOCUS_STARTED_AT = longPreferencesKey("focus_started_at")
    val FOCUS_PLANNED_MIN = intPreferencesKey("focus_planned_min")
    val FOCUS_ITEM_ID = stringPreferencesKey("focus_item_id")
    val FOCUS_TITLE = stringPreferencesKey("focus_title")
    val WEATHER_CITY = stringPreferencesKey("weather_city")
    val WEATHER_CACHE = stringPreferencesKey("weather_cache")
    val WATER_ADAPTIVE_ENABLED = booleanPreferencesKey("water_adaptive_enabled")
  }
}
