package com.saker.bresys.core.weather

import com.saker.bresys.core.data.APP_ZONE
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

data class WeatherPreferences(
  val city: WeatherCity? = null,
  val cache: WeatherCache? = null,
  val adaptiveEnabled: Boolean = true,
)

data class WeatherState(
  val city: WeatherCity? = null,
  val cache: WeatherCache? = null,
  val online: Boolean = false,
  val loading: Boolean = false,
  val error: String? = null,
  val lastFailure: Boolean = false,
  val validForCalculation: Boolean = false,
)

data class WeatherSearchState(
  val query: String = "",
  val results: List<WeatherCity> = emptyList(),
  val loading: Boolean = false,
  val error: String? = null,
)

sealed interface WeatherRefreshResult {
  data class Refreshed(val cache: WeatherCache) : WeatherRefreshResult
  data class CacheStillValid(val cache: WeatherCache) : WeatherRefreshResult
  data class Failed(val cause: Exception) : WeatherRefreshResult
  data object Skipped : WeatherRefreshResult
  data object Superseded : WeatherRefreshResult
}

class WeatherRepository(
  private val preferences: Flow<WeatherPreferences>,
  private val saveCity: suspend (WeatherCity?) -> Unit,
  private val saveCache: suspend (WeatherCache) -> Boolean,
  private val fetchWeather: suspend (WeatherCity, LocalDate) -> Double,
  private val searchCities: suspend (String) -> List<WeatherCity>,
  private val connectivity: StateFlow<Boolean>,
  scope: CoroutineScope,
  private val clock: Clock,
) {
  private data class Attempt(
    val cityId: Long? = null,
    val loading: Boolean = false,
    val error: String? = null,
    val lastFailure: Boolean = false,
  )

  private val refreshMutex = Mutex()
  private val selectionMutex = Mutex()
  private val selectionVersion = AtomicLong()
  private val searchVersion = AtomicLong()
  private val attempt = MutableStateFlow(Attempt())
  private val searchState = MutableStateFlow(WeatherSearchState())
  val search: StateFlow<WeatherSearchState> = searchState.asStateFlow()

  private val observations = combine(preferences, connectivity, attempt) { prefs, online, current ->
    project(prefs, online, current)
  }
  val state: StateFlow<WeatherState> = observations.stateIn(scope, SharingStarted.Eagerly, WeatherState())

  fun observe(): Flow<WeatherState> = observations

  suspend fun readSnapshot(): WeatherState = project(preferences.first(), connectivity.value, attempt.value)

  suspend fun selectCity(city: WeatherCity?) = selectionMutex.withLock {
    // A versao tambem protege A -> B -> A enquanto uma resposta de A esta em voo.
    selectionVersion.incrementAndGet()
    saveCity(city)
    attempt.value = Attempt(cityId = city?.id)
  }

  suspend fun refresh(force: Boolean = false): WeatherRefreshResult = refreshMutex.withLock refresh@ {
    val day = clock.instant().atZone(APP_ZONE).toLocalDate()
    val (city, version) = selectionMutex.withLock {
      val prefs = preferences.first()
      val city = prefs.city ?: return@refresh WeatherRefreshResult.Skipped
      if (!connectivity.value) return@refresh WeatherRefreshResult.Skipped
      val previous = attempt.value.takeIf { it.cityId == city.id } ?: Attempt(cityId = city.id)
      val cached = prefs.cache?.takeIf { it.isCurrent(city, day) }
      if (!force && cached != null && !previous.lastFailure) {
        return@refresh WeatherRefreshResult.CacheStillValid(cached)
      }
      attempt.value = previous.copy(loading = true, error = null)
      city to selectionVersion.get()
    }

    try {
      val maximum = fetchWeather(city, day)
      if (!maximum.isFinite()) throw IOException("Temperatura inválida.")
      val cached = WeatherCache(city.id, day, maximum, clock.instant())
      selectionMutex.withLock {
        if (!isCurrentSelection(city, version)) return@refresh WeatherRefreshResult.Superseded
        if (!saveCache(cached)) return@refresh WeatherRefreshResult.Superseded
        if (!isCurrentSelection(city, version)) return@refresh WeatherRefreshResult.Superseded
        attempt.value = Attempt(cityId = city.id)
        WeatherRefreshResult.Refreshed(cached)
      }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (failure: Exception) {
      selectionMutex.withLock {
        if (!isCurrentSelection(city, version)) return@refresh WeatherRefreshResult.Superseded
        attempt.value = Attempt(city.id, error = "Não foi possível atualizar o clima. Tente novamente.", lastFailure = true)
        WeatherRefreshResult.Failed(failure)
      }
    } finally {
      if (selectionVersion.get() == version) attempt.value = attempt.value.copy(loading = false)
    }
  }

  fun updateSearchQuery(query: String) {
    searchVersion.incrementAndGet()
    searchState.value = WeatherSearchState(query = query)
  }

  suspend fun searchCities() {
    val query = searchState.value.query.trim()
    val version = searchVersion.incrementAndGet()
    if (query.length < 2) {
      searchState.value = searchState.value.copy(results = emptyList(), loading = false, error = null)
      return
    }
    if (!connectivity.value) {
      searchState.value = searchState.value.copy(results = emptyList(), loading = false,
        error = "Sem conexão para buscar cidades.")
      return
    }
    searchState.value = searchState.value.copy(loading = true, error = null)
    try {
      val results = searchCities(query)
      if (searchVersion.get() == version) {
        searchState.value = searchState.value.copy(results = results.take(5), loading = false)
      }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      if (searchVersion.get() == version) {
        searchState.value = searchState.value.copy(results = emptyList(), loading = false,
          error = "Não foi possível buscar cidades. Tente novamente.")
      }
    } finally {
      if (searchVersion.get() == version) searchState.value = searchState.value.copy(loading = false)
    }
  }

  private suspend fun isCurrentSelection(city: WeatherCity, version: Long): Boolean =
    selectionVersion.get() == version && preferences.first().city?.id == city.id

  private fun project(prefs: WeatherPreferences, online: Boolean, current: Attempt): WeatherState {
    val selectedAttempt = current.takeIf { it.cityId == prefs.city?.id } ?: Attempt()
    val day = clock.instant().atZone(APP_ZONE).toLocalDate()
    return WeatherState(prefs.city, prefs.cache, online, selectedAttempt.loading, selectedAttempt.error,
      selectedAttempt.lastFailure, online && !selectedAttempt.lastFailure && prefs.city != null &&
        prefs.cache?.isCurrent(prefs.city, day) == true)
  }
}

private fun WeatherCache.isCurrent(city: WeatherCity, day: LocalDate): Boolean =
  cityId == city.id && this.day == day && maxCelsius.isFinite()

fun encodeWeatherCity(city: WeatherCity): String = buildJsonObject {
  put("id", city.id)
  put("name", city.name)
  put("admin1", city.admin1?.let(::JsonPrimitive) ?: JsonNull)
  put("country", city.country)
  put("latitude", city.latitude)
  put("longitude", city.longitude)
  put("timezone", city.timezone)
}.toString()

fun decodeWeatherCity(value: String?): WeatherCity? = decodePreference(value) { json ->
  val admin = when (val element = json["admin1"]) {
    null, JsonNull -> null
    else -> (element as? JsonPrimitive)?.takeIf { it.isString }?.content
      ?: throw IllegalArgumentException("Estado inválido.")
  }
  val city = WeatherCity(json.requiredLong("id"), json.requiredText("name"), admin,
    json.requiredText("country"), json.requiredDouble("latitude"), json.requiredDouble("longitude"),
    json.requiredText("timezone"))
  require(city.id > 0 && city.latitude in -90.0..90.0 && city.longitude in -180.0..180.0)
  ZoneId.of(city.timezone)
  city
}

fun encodeWeatherCache(cache: WeatherCache): String = buildJsonObject {
  put("city_id", cache.cityId)
  put("day", cache.day.toString())
  put("max_celsius", cache.maxCelsius)
  put("fetched_at", cache.fetchedAt.toString())
}.toString()

fun decodeWeatherCache(value: String?): WeatherCache? = decodePreference(value) { json ->
  val cache = WeatherCache(json.requiredLong("city_id"), LocalDate.parse(json.requiredText("day")),
    json.requiredDouble("max_celsius"), Instant.parse(json.requiredText("fetched_at")))
  require(cache.cityId > 0)
  cache
}

private fun <T> decodePreference(value: String?, decode: (JsonObject) -> T): T? = try {
  value?.let { (Json.parseToJsonElement(it) as? JsonObject)?.let(decode) }
} catch (_: Exception) {
  null
}

private fun JsonObject.requiredText(key: String): String =
  (this[key] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }?.content
    ?: throw IllegalArgumentException("Texto inválido.")

private fun JsonObject.requiredLong(key: String): Long =
  (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
    ?: throw IllegalArgumentException("Identificador inválido.")

private fun JsonObject.requiredDouble(key: String): Double =
  (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.takeIf { it.isFinite() }
    ?: throw IllegalArgumentException("Número inválido.")
