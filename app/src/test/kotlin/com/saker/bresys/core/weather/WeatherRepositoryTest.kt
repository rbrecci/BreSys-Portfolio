package com.saker.bresys.core.weather

import com.saker.bresys.core.data.APP_ZONE
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WeatherRepositoryTest {
  private val now = Instant.parse("2026-10-21T01:00:00Z")
  private val today = LocalDate.of(2026, 10, 20)
  private val city = WeatherCity(10, "São Carlos", "São Paulo", "Brasil", -22.01, -47.89, "America/Sao_Paulo")
  private val otherCity = city.copy(id = 20, name = "Manaus", timezone = "America/Manaus")
  private val cache = WeatherCache(city.id, today, 32.5, now.minusSeconds(60))

  @Test
  fun `structured preferences round trip including optional state`() {
    assertEquals(city, decodeWeatherCity(encodeWeatherCity(city)))
    assertEquals(city.copy(admin1 = null), decodeWeatherCity(encodeWeatherCity(city.copy(admin1 = null))))
    assertEquals(cache, decodeWeatherCache(encodeWeatherCache(cache)))
    assertEquals(WeatherPreferences(null, null, true), WeatherPreferences())
  }

  @Test
  fun `malformed and incomplete preferences are absent`() {
    val cityJson = encodeWeatherCity(city)
    val cacheJson = encodeWeatherCache(cache)
    listOf(null, "", "{", "[]", "{}", cityJson.replace("\"id\":10", "\"id\":\"10\""),
      cityJson.replace("-22.01", "91"), cityJson.replace("-47.89", "181"),
      cityJson.replace("America/Sao_Paulo", "not-a-zone"), cityJson.replace("São Carlos", " "),
      cityJson.replace("\"admin1\":\"São Paulo\"", "\"admin1\":12"),
    ).forEach { assertNull("city: $it", decodeWeatherCity(it)) }
    listOf(null, "", "{", "[]", "{}", cacheJson.replace("2026-10-20", "2026-02-30"),
      cacheJson.replace("32.5", "null"), cacheJson.replace("32.5", "\"32.5\""),
      cacheJson.replace("\"city_id\":10", "\"city_id\":0"), cacheJson.replace(now.minusSeconds(60).toString(), "invalid"),
    ).forEach { assertNull("cache: $it", decodeWeatherCache(it)) }
    assertEquals(city.copy(admin1 = null), decodeWeatherCity(cityJson.replace("\"admin1\":\"São Paulo\",", "")))
  }

  @Test
  fun `no city or no confirmed network never requests weather`() = runTest {
    val store = Store()
    val online = MutableStateFlow(true)
    var requests = 0
    val repository = repository(store, online, backgroundScope, fetch = { _, _ -> requests++; 32.0 })
    repository.refresh()
    repository.selectCity(city)
    online.value = false
    repository.refresh(force = true)
    assertEquals(0, requests)
    assertFalse(repository.readSnapshot().validForCalculation)
  }

  @Test
  fun `today cache survives reopen and force bypasses it using app day`() = runTest {
    val store = Store(WeatherPreferences(city, cache))
    var requests = 0
    val repository = repository(store, scope = backgroundScope, fetch = { selected, day ->
      assertEquals(city, selected)
      assertEquals(today, day)
      requests++
      35.0
    })
    assertTrue(repository.refresh() is WeatherRefreshResult.CacheStillValid)
    assertEquals(0, requests)
    assertTrue(repository.readSnapshot().validForCalculation)
    assertTrue(repository.refresh(true) is WeatherRefreshResult.Refreshed)
    assertEquals(1, requests)
    assertEquals(35.0, store.preferences.value.cache!!.maxCelsius, 0.0)
    val reopened = repository(store, scope = backgroundScope)
    assertTrue(reopened.readSnapshot().validForCalculation)
  }

  @Test
  fun `expired missing and foreign caches trigger refresh`() = runTest {
    listOf(null, cache.copy(day = today.minusDays(1)), cache.copy(day = today.plusDays(1)),
      cache.copy(cityId = otherCity.id)).forEach { old ->
      val store = Store(WeatherPreferences(city, old))
      var requests = 0
      val repository = repository(store, scope = backgroundScope, fetch = { _, _ -> requests++; 33.0 })
      assertFalse(repository.readSnapshot().validForCalculation)
      repository.refresh()
      assertEquals(1, requests)
      assertEquals(city.id, store.preferences.value.cache!!.cityId)
    }
  }

  @Test
  fun `response finishing after app midnight is informational only`() = runTest {
    val store = Store(WeatherPreferences(city))
    val clock = MutableClock(Instant.parse("2026-10-21T02:59:59Z"))
    val response = CompletableDeferred<Double>()
    val repository = repository(store, scope = backgroundScope, fetch = { _, day ->
      assertEquals(today, day)
      response.await()
    }, clock = clock)
    val request = async { repository.refresh() }
    runCurrent()
    clock.current = Instant.parse("2026-10-21T03:00:00Z")
    response.complete(35.0)
    assertTrue(request.await() is WeatherRefreshResult.Refreshed)
    assertEquals(today, repository.readSnapshot().cache!!.day)
    assertFalse(repository.readSnapshot().validForCalculation)
    assertFalse(repository.readSnapshot().lastFailure)
  }

  @Test
  fun `failure preserves cache and reconnection does not forgive last failure`() = runTest {
    val store = Store(WeatherPreferences(city, cache))
    val online = MutableStateFlow(true)
    var fail = true
    var requests = 0
    val repository = repository(store, online, backgroundScope, fetch = { _, _ ->
      requests++
      if (fail) throw IOException("timeout")
      34.0
    })
    assertTrue(repository.refresh(true) is WeatherRefreshResult.Failed)
    assertEquals(cache, repository.readSnapshot().cache)
    assertTrue(repository.readSnapshot().lastFailure)
    assertFalse(repository.readSnapshot().validForCalculation)
    assertEquals("Não foi possível atualizar o clima. Tente novamente.", repository.readSnapshot().error)
    online.value = false
    online.value = true
    assertFalse(repository.readSnapshot().validForCalculation)
    fail = false
    repository.refresh()
    assertEquals(2, requests)
    assertTrue(repository.readSnapshot().validForCalculation)
    assertFalse(repository.readSnapshot().lastFailure)
  }

  @Test
  fun `connectivity invalidates observed cache immediately and reconnect reuses success`() = runTest {
    val store = Store(WeatherPreferences(city, cache))
    val online = MutableStateFlow(true)
    val repository = repository(store, online, backgroundScope)
    assertTrue(repository.observe().first().validForCalculation)
    online.value = false
    assertFalse(repository.observe().first().validForCalculation)
    online.value = true
    assertTrue(repository.observe().first().validForCalculation)
    assertTrue(repository.refresh() is WeatherRefreshResult.CacheStillValid)
  }

  @Test
  fun `city selection is explicit and clears cache in same preference edit`() = runTest {
    val store = Store(WeatherPreferences(city, cache))
    val repository = repository(store, scope = backgroundScope)
    repository.updateSearchQuery("Manaus")
    assertEquals(0, store.cityWrites)
    assertEquals(city, store.preferences.value.city)
    repository.selectCity(otherCity)
    assertEquals(WeatherPreferences(otherCity), store.preferences.value)
    repository.selectCity(null)
    assertEquals(WeatherPreferences(), store.preferences.value)
  }

  @Test
  fun `late result cannot survive replacement removal or selecting original again`() = runTest {
    for (selection in listOf(otherCity, null, city)) {
      val store = Store(WeatherPreferences(city, cache))
      val response = CompletableDeferred<Double>()
      val repository = repository(store, scope = backgroundScope, fetch = { _, _ -> response.await() })
      val request = async { repository.refresh(true) }
      runCurrent()
      assertTrue(repository.readSnapshot().loading)
      repository.selectCity(otherCity)
      repository.selectCity(selection)
      response.complete(40.0)
      assertEquals(WeatherRefreshResult.Superseded, request.await())
      assertNull(store.preferences.value.cache)
      assertFalse(repository.readSnapshot().loading)
      assertFalse(repository.readSnapshot().lastFailure)
      assertEquals(0, store.cacheWrites)
    }
  }

  @Test
  fun `atomic preference rejection does not report successful update`() = runTest {
    val store = Store(WeatherPreferences(city))
    store.acceptCache = false
    val repository = repository(store, scope = backgroundScope, fetch = { _, _ -> 31.0 })
    assertEquals(WeatherRefreshResult.Superseded, repository.refresh())
    assertNull(store.preferences.value.cache)
    assertFalse(repository.readSnapshot().loading)
  }

  @Test
  fun `refresh is serialized and second caller reuses first success`() = runTest {
    val store = Store(WeatherPreferences(city))
    val response = CompletableDeferred<Double>()
    var requests = 0
    val repository = repository(store, scope = backgroundScope, fetch = { _, _ -> requests++; response.await() })
    val first = async { repository.refresh() }
    runCurrent()
    val second = async { repository.refresh() }
    runCurrent()
    assertEquals(1, requests)
    response.complete(32.0)
    assertTrue(first.await() is WeatherRefreshResult.Refreshed)
    assertTrue(second.await() is WeatherRefreshResult.CacheStillValid)
    assertEquals(1, requests)
  }

  @Test
  fun `weather cancellation propagates without marking failure or persisting`() = runTest {
    val store = Store(WeatherPreferences(city, cache))
    val repository = repository(store, scope = backgroundScope, fetch = { _, _ -> throw CancellationException("cancelled") })
    var cancelled = false
    try {
      repository.refresh(true)
    } catch (_: CancellationException) {
      cancelled = true
    }
    assertTrue(cancelled)
    assertEquals(cache, store.preferences.value.cache)
    assertFalse(repository.readSnapshot().lastFailure)
    assertFalse(repository.readSnapshot().loading)
  }

  @Test
  fun `nonfinite response never replaces saved maximum`() = runTest {
    val store = Store(WeatherPreferences(city, cache))
    val repository = repository(store, scope = backgroundScope, fetch = { _, _ -> Double.NaN })
    assertTrue(repository.refresh(true) is WeatherRefreshResult.Failed)
    assertEquals(cache, store.preferences.value.cache)
    assertTrue(repository.readSnapshot().lastFailure)
    assertEquals(0, store.cacheWrites)
  }

  @Test
  fun `search trims enforces minimum and old result cannot replace edited query`() = runTest {
    val store = Store()
    val response = CompletableDeferred<List<WeatherCity>>()
    val queries = mutableListOf<String>()
    val repository = repository(store, scope = backgroundScope, search = { queries += it; response.await() })
    repository.updateSearchQuery(" a ")
    repository.searchCities()
    assertTrue(queries.isEmpty())
    repository.updateSearchQuery(" São ")
    val request = launch { repository.searchCities() }
    runCurrent()
    assertTrue(repository.search.value.loading)
    repository.updateSearchQuery("Manaus")
    response.complete(listOf(city))
    request.join()
    assertEquals(listOf("São"), queries)
    assertEquals(WeatherSearchState(query = "Manaus"), repository.search.value)
    assertEquals(0, store.cityWrites)
  }

  @Test
  fun `searches finishing out of order keep newest result even for same query`() = runTest {
    val firstResponse = CompletableDeferred<List<WeatherCity>>()
    val secondResponse = CompletableDeferred<List<WeatherCity>>()
    var requests = 0
    val repository = repository(Store(), scope = backgroundScope, search = {
      if (++requests == 1) firstResponse.await() else secondResponse.await()
    })
    repository.updateSearchQuery("São")
    val first = launch { repository.searchCities() }
    runCurrent()
    val second = launch { repository.searchCities() }
    runCurrent()
    secondResponse.complete(listOf(otherCity))
    second.join()
    firstResponse.complete(listOf(city))
    first.join()
    assertEquals(listOf(otherCity), repository.search.value.results)
    assertFalse(repository.search.value.loading)
  }

  @Test
  fun `search error does not clear selected city and cancellation propagates`() = runTest {
    val store = Store(WeatherPreferences(city, cache))
    var cancel = false
    val repository = repository(store, scope = backgroundScope, search = {
      if (cancel) throw CancellationException("cancelled")
      throw IOException("offline")
    })
    repository.updateSearchQuery("São")
    repository.searchCities()
    assertEquals("Não foi possível buscar cidades. Tente novamente.", repository.search.value.error)
    assertEquals(city, store.preferences.value.city)
    cancel = true
    var cancelled = false
    try { repository.searchCities() } catch (_: CancellationException) { cancelled = true }
    assertTrue(cancelled)
    assertFalse(repository.search.value.loading)
  }

  @Test
  fun `search supports empty result and never chooses a city automatically`() = runTest {
    val store = Store()
    var results = listOf(city, otherCity)
    val repository = repository(store, scope = backgroundScope, search = { results })
    repository.updateSearchQuery("São")
    repository.searchCities()
    assertEquals(results, repository.search.value.results)
    assertNull(store.preferences.value.city)
    repository.updateSearchQuery("Ausente")
    assertTrue(repository.search.value.results.isEmpty())
    results = emptyList()
    repository.searchCities()
    assertEquals(WeatherSearchState(query = "Ausente"), repository.search.value)
    assertEquals(0, store.cityWrites)
  }

  @Test
  fun `offline search never requests and reports network absence`() = runTest {
    val repository = repository(Store(), MutableStateFlow(false), backgroundScope,
      search = { error("Unexpected HTTP") })
    repository.updateSearchQuery("São")
    repository.searchCities()
    assertEquals("Sem conexão para buscar cidades.", repository.search.value.error)
    assertFalse(repository.search.value.loading)
  }

  private fun repository(
    store: Store,
    online: MutableStateFlow<Boolean> = MutableStateFlow(true),
    scope: CoroutineScope,
    fetch: suspend (WeatherCity, LocalDate) -> Double = { _, _ -> error("Unexpected HTTP") },
    search: suspend (String) -> List<WeatherCity> = { emptyList() },
    clock: Clock = Clock.fixed(now, APP_ZONE),
  ) = WeatherRepository(store.preferences, store::saveCity, store::saveCache, fetch, search, online, scope,
    clock)

  private class MutableClock(var current: Instant) : Clock() {
    override fun instant(): Instant = current
    override fun getZone(): ZoneId = APP_ZONE
    override fun withZone(zone: ZoneId): Clock = Clock.fixed(current, zone)
  }

  private class Store(initial: WeatherPreferences = WeatherPreferences()) {
    val preferences = MutableStateFlow(initial)
    var cityWrites = 0
    var cacheWrites = 0
    var acceptCache = true

    suspend fun saveCity(city: WeatherCity?) {
      cityWrites++
      preferences.value = preferences.value.copy(city = city, cache = null)
    }

    suspend fun saveCache(cache: WeatherCache): Boolean {
      if (!acceptCache || preferences.value.city?.id != cache.cityId) return false
      cacheWrites++
      preferences.value = preferences.value.copy(cache = cache)
      return true
    }
  }
}
