package com.saker.bresys.core.weather

import com.saker.bresys.core.data.APP_ZONE
import java.io.IOException
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

data class WeatherCity(
  val id: Long,
  val name: String,
  val admin1: String?,
  val country: String,
  val latitude: Double,
  val longitude: Double,
  val timezone: String,
)

data class WeatherCache(
  val cityId: Long,
  val day: LocalDate,
  val maxCelsius: Double,
  val fetchedAt: Instant,
)

internal fun requireSuccessfulWeatherResponse(response: Response): Response {
  if (response.isSuccessful) return response
  response.use {
    throw IOException("Não foi possível consultar o clima (HTTP ${response.code}).")
  }
}

class OpenMeteoClient(
  private val transport: suspend (Request) -> Response = { execute(it) },
) {
  suspend fun searchCities(query: String): List<WeatherCity> {
    val search = query.trim()
    if (search.length < 2) return emptyList()
    val url = "https://geocoding-api.open-meteo.com/v1/search".toHttpUrl().newBuilder()
      .addQueryParameter("name", search)
      .addQueryParameter("count", "5")
      .addQueryParameter("language", "pt")
      .addQueryParameter("countryCode", "BR")
      .build()
    return request(Request.Builder().url(url).get().build()) { root ->
      val rows = root["results"] ?: return@request emptyList()
      val cities = rows as? JsonArray ?: invalidResponse()
      cities.take(5).map { row ->
        val city = row as? JsonObject ?: invalidResponse()
        val id = (city["id"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
          ?.takeIf { it > 0 } ?: invalidResponse()
        val latitude = number(city["latitude"] as? JsonPrimitive)
        val longitude = number(city["longitude"] as? JsonPrimitive)
        if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) invalidResponse()
        val timezone = text(city, "timezone")
        try {
          ZoneId.of(timezone)
        } catch (_: DateTimeException) {
          invalidResponse()
        }
        val admin = city["admin1"]
        val admin1 = if (admin == null || admin == JsonNull) null
          else text(city, "admin1")
        WeatherCity(id, text(city, "name"), admin1, text(city, "country"), latitude, longitude, timezone)
      }
    }
  }

  suspend fun fetchWeather(city: WeatherCity, day: LocalDate): Double {
    val url = "https://api.open-meteo.com/v1/forecast".toHttpUrl().newBuilder()
      .addQueryParameter("latitude", city.latitude.toString())
      .addQueryParameter("longitude", city.longitude.toString())
      .addQueryParameter("daily", "temperature_2m_max")
      .addQueryParameter("timezone", APP_ZONE.id)
      .addQueryParameter("forecast_days", "1")
      .build()
    return request(Request.Builder().url(url).get().build()) { root ->
      val daily = root["daily"] as? JsonObject ?: invalidResponse()
      val units = root["daily_units"] as? JsonObject ?: invalidResponse()
      if (text(units, "temperature_2m_max") != "°C") invalidResponse()
      val times = daily["time"] as? JsonArray ?: invalidResponse()
      val temperatures = daily["temperature_2m_max"] as? JsonArray ?: invalidResponse()
      if (times.size != 1 || temperatures.size != 1) invalidResponse()
      val dateText = (times.single() as? JsonPrimitive)?.takeIf { it.isString }?.content
        ?: invalidResponse()
      val returnedDay = try {
        LocalDate.parse(dateText)
      } catch (_: DateTimeException) {
        invalidResponse()
      }
      if (returnedDay != day) invalidResponse()
      number(temperatures.single() as? JsonPrimitive)
    }
  }

  private suspend fun <T> request(request: Request, parse: (JsonObject) -> T): T =
    withContext(Dispatchers.IO) {
      requireSuccessfulWeatherResponse(transport(request)).use { response ->
        val body = response.body?.string() ?: invalidResponse()
        val root = try {
          Json.parseToJsonElement(body) as? JsonObject ?: invalidResponse()
        } catch (_: IllegalArgumentException) {
          invalidResponse()
        }
        if ((root["error"] as? JsonPrimitive)?.booleanOrNull == true) {
          throw IOException("Não foi possível consultar o clima: a Open-Meteo recusou a consulta.")
        }
        parse(root)
      }
    }

  private fun text(row: JsonObject, key: String): String =
    (row[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
      ?.takeIf { it.isNotBlank() } ?: invalidResponse()

  private fun number(value: JsonPrimitive?): Double =
    value?.takeUnless { it.isString }?.doubleOrNull?.takeIf { it.isFinite() }
      ?: invalidResponse()

  private fun invalidResponse(): Nothing = throw IOException("Resposta de clima inválida da Open-Meteo.")

  private companion object {
    val client: OkHttpClient by lazy {
      OkHttpClient.Builder()
        .callTimeout(10, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        // 503 e 421 podem repetir mesmo com retryOnConnectionFailure desligado.
        .addNetworkInterceptor { chain ->
          requireSuccessfulWeatherResponse(chain.proceed(chain.request()))
        }
        .build()
    }

    suspend fun execute(request: Request): Response = suspendCancellableCoroutine { continuation ->
      val call = client.newCall(request)
      continuation.invokeOnCancellation { call.cancel() }
      call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
          continuation.resumeWith(Result.failure(e))
        }

        override fun onResponse(call: Call, response: Response) {
          continuation.resume(response) { _, body, _ -> body.close() }
        }
      })
    }
  }
}
