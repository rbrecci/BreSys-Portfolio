package com.saker.bresys.core.weather

import java.io.IOException
import java.net.SocketTimeoutException
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.*
import org.junit.Test

class OpenMeteoClientTest {
  private val day = LocalDate.parse("2026-10-20")
  private val city = WeatherCity(3448439, "São Paulo", "São Paulo", "Brasil", -23.55, -46.63, "America/Sao_Paulo")
  private val requests = mutableListOf<Request>()
  private val bodies = mutableListOf<TrackingBody>()
  private var status = 200
  private var payload = forecast()
  private val client = OpenMeteoClient { request ->
    requests += request
    val body = TrackingBody(payload)
    bodies += body
    Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
      .code(status).message("fixture").body(body).build()
  }

  private fun forecast(
    times: String = "[\"2026-10-20\"]",
    temperatures: String = "[32.5]",
    unit: String = "°C",
  ) = """{"daily":{"time":$times,"temperature_2m_max":$temperatures},"daily_units":{"temperature_2m_max":"$unit"}}"""

  private fun cities(admin: String = "\"admin1\":\"São Paulo\",") =
    """{"results":[{"id":3448439,"name":"São Paulo",$admin"country":"Brasil","latitude":-23.55,"longitude":-46.63,"timezone":"America/Sao_Paulo","population":123}]}"""

  private suspend fun failure(block: suspend () -> Unit): IOException {
    try {
      block()
      error("Era esperada uma falha de clima")
    } catch (e: IOException) {
      return e
    }
  }

  @Test
  fun `busca codifica texto e restringe cinco resultados brasileiros em portugues`() = runTest {
    payload = cities()

    assertEquals(listOf(city), client.searchCities("  São Paulo & Santos  "))

    val request = requests.single()
    assertEquals("GET", request.method)
    assertEquals("https://geocoding-api.open-meteo.com/v1/search", request.url.toString().substringBefore('?'))
    assertEquals("São Paulo & Santos", request.url.queryParameter("name"))
    assertEquals(setOf("name", "count", "language", "countryCode"), request.url.queryParameterNames)
    assertEquals("5", request.url.queryParameter("count"))
    assertEquals("pt", request.url.queryParameter("language"))
    assertEquals("BR", request.url.queryParameter("countryCode"))
    assertNull(request.header("Authorization"))
    assertNull(request.header("apikey"))
    assertTrue(bodies.single().closed)
  }

  @Test
  fun `estado e opcional e resultados ausentes significam lista vazia`() = runTest {
    payload = cities("")
    assertEquals(listOf(city.copy(admin1 = null)), client.searchCities("São Paulo"))
    payload = "{}"
    assertTrue(client.searchCities("São Paulo").isEmpty())
    payload = """{"results":[]}"""
    assertTrue(client.searchCities("São Paulo").isEmpty())
  }

  @Test
  fun `consulta curta apos trim nao toca rede`() = runTest {
    assertTrue(client.searchCities(" a ").isEmpty())
    assertTrue(client.searchCities("  ").isEmpty())
    assertTrue(requests.isEmpty())
  }

  @Test
  fun `cidades incompletas e coordenadas invalidas falham`() = runTest {
    val valid = cities()
    val invalid = listOf(
      """{"results":null}""",
      """{"results":{}}""",
      valid.replace("3448439", "\"3448439\""),
      valid.replace("\"name\":\"São Paulo\"", "\"name\":\"\""),
      valid.replace("-23.55", "91"),
      valid.replace("-46.63", "-181"),
      valid.replace("-23.55", "1e309"),
      valid.replace("\"country\":\"Brasil\",", ""),
      valid.replace("\"timezone\":\"America/Sao_Paulo\"", "\"timezone\":\"inválido\""),
      valid.replace("\"admin1\":\"São Paulo\"", "\"admin1\":3"),
    )
    for (body in invalid) {
      payload = body
      failure { client.searchCities("São Paulo") }
      assertTrue(bodies.last().closed)
    }
  }

  @Test
  fun `previsao le maxima e pede um dia no fuso do app`() = runTest {
    assertEquals(32.5, client.fetchWeather(city.copy(timezone = "America/Manaus"), day), 0.0)

    val request = requests.single()
    assertEquals("api.open-meteo.com", request.url.host)
    assertEquals("/v1/forecast", request.url.encodedPath)
    assertEquals("-23.55", request.url.queryParameter("latitude"))
    assertEquals("-46.63", request.url.queryParameter("longitude"))
    assertEquals("temperature_2m_max", request.url.queryParameter("daily"))
    assertEquals("America/Sao_Paulo", request.url.queryParameter("timezone"))
    assertEquals("1", request.url.queryParameter("forecast_days"))
    assertTrue(bodies.single().closed)
  }

  @Test
  fun `temperatura zero e negativa sao valores validos`() = runTest {
    payload = forecast(temperatures = "[0]")
    assertEquals(0.0, client.fetchWeather(city, day), 0.0)
    payload = forecast(temperatures = "[-5.5]")
    assertEquals(-5.5, client.fetchWeather(city, day), 0.0)
  }

  @Test
  fun `previsao exige listas unitarias alinhadas numero finito data e unidade`() = runTest {
    val invalid = listOf(
      "{", "[]", "{}",
      forecast(times = "[]"),
      forecast(temperatures = "[]"),
      forecast(times = "[\"2026-10-20\",\"2026-10-21\"]", temperatures = "[32,33]"),
      forecast(temperatures = "[32,33]"),
      forecast(times = "[\"2026-10-19\"]"),
      forecast(times = "[\"20/10/2026\"]"),
      forecast(times = "[null]"),
      forecast(temperatures = "[null]"),
      forecast(temperatures = "[\"32.5\"]"),
      forecast(temperatures = "[true]"),
      forecast(temperatures = "[1e309]"),
      forecast(unit = "°F"),
      forecast().replace("\"daily_units\"", "\"ignored_units\""),
    )
    for (body in invalid) {
      payload = body
      failure { client.fetchWeather(city, day) }
      assertTrue(bodies.last().closed)
    }
  }

  @Test
  fun `erro declarado pelo provedor nao vira sucesso mesmo com status 200`() = runTest {
    payload = """{"error":true,"reason":"Invalid coordinates"}"""
    failure { client.fetchWeather(city, day) }
    failure { client.searchCities("São Paulo") }
    assertTrue(bodies.all { it.closed })
  }

  @Test
  fun `400 429 e 5xx falham e fecham resposta sem repetir`() = runTest {
    payload = """{"error":true,"reason":"Invalid coordinates"}"""
    for (code in listOf(400, 429, 500, 503)) {
      status = code
      failure { client.fetchWeather(city, day) }
      failure { client.searchCities("São Paulo") }
    }
    assertEquals(8, requests.size)
    assertTrue(bodies.all { it.closed })
  }

  @Test
  fun `503 com retry imediato e 421 sao fechados antes dos follow ups`() = runTest {
    val request = Request.Builder().url("https://api.open-meteo.com/v1/forecast").build()
    for (code in listOf(503, 421)) {
      val body = TrackingBody("indisponível")
      val response = Response.Builder().request(request).protocol(Protocol.HTTP_2)
        .code(code).message("fixture").header("Retry-After", "0").body(body).build()

      val error = failure { requireSuccessfulWeatherResponse(response) }

      assertEquals("Não foi possível consultar o clima (HTTP $code).", error.message)
      assertTrue(body.closed)
    }
  }

  @Test
  fun `resposta bem sucedida atravessa filtro de rede sem fechar o corpo`() {
    val request = Request.Builder().url("https://api.open-meteo.com/v1/forecast").build()
    val body = TrackingBody(forecast())
    val response = Response.Builder().request(request).protocol(Protocol.HTTP_2)
      .code(200).message("fixture").body(body).build()

    requireSuccessfulWeatherResponse(response).use { accepted ->
      assertSame(response, accepted)
      assertFalse(body.closed)
      assertEquals(forecast(), accepted.body?.string())
    }
    assertTrue(body.closed)
  }

  @Test
  fun `timeout e falha de transporte permanecem falhas sem retry`() = runTest {
    for (cause in listOf(SocketTimeoutException("timeout"), IOException("offline"))) {
      var attempts = 0
      val failing = OpenMeteoClient {
        attempts++
        throw cause
      }
      val thrown = failure { failing.fetchWeather(city, day) }
      assertEquals(cause.javaClass, thrown.javaClass)
      assertEquals(cause.message, thrown.message)
      assertEquals(1, attempts)
    }
  }

  @Test
  fun `cancelamento de transporte e propagado`() = runTest {
    val cause = CancellationException("cancelado")
    val cancelled = OpenMeteoClient { throw cause }
    try {
      cancelled.fetchWeather(city, day)
      fail("Cancelamento deveria ser propagado")
    } catch (e: CancellationException) {
      assertEquals(cause.message, e.message)
    }
  }

  private class TrackingBody(text: String) : ResponseBody() {
    var closed = false
    private val input = object : ForwardingSource(Buffer().writeUtf8(text)) {
      override fun close() {
        closed = true
        super.close()
      }
    }.buffer()

    override fun contentType(): MediaType? = null
    override fun contentLength(): Long = -1
    override fun source(): BufferedSource = input
  }
}
