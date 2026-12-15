package com.saker.bresys.core.hydration

import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WaterGoalTest {
  private val today = LocalDate.of(2026, 10, 20)
  private val now = Instant.parse("2026-10-21T02:30:00Z")
  private val cityId = 3448439L
  private val currentWeather = WaterGoalWeather(cityId, today, 32.0, "°C")

  @Test
  fun `exemplo de 70 kg e 32 graus soma apenas o ajuste de peso a base`() {
    assertEquals(
      WaterGoal(2000.0, 450.0, 250.0, 2700.0, WaterGoalReason.ADAPTIVE),
      goal(),
    )
  }

  @Test
  fun `fronteiras de calor do plano sao inclusivas em 30 e 35 graus`() {
    listOf(
      Triple(29.9, 0.0, 2450.0),
      Triple(30.0, 250.0, 2700.0),
      Triple(34.9, 250.0, 2700.0),
      Triple(35.0, 500.0, 2950.0),
      Triple(40.0, 500.0, 2950.0),
    ).forEach { (temperature, heat, effective) ->
      assertEquals(
        WaterGoal(2000.0, 450.0, heat, effective, WaterGoalReason.ADAPTIVE),
        goal(weather = currentWeather.copy(maxCelsius = temperature)),
      )
    }
  }

  @Test
  fun `sem peso usa a base e acrescenta somente o calor`() {
    listOf(29.9 to 0.0, 30.0 to 250.0, 35.0 to 500.0).forEach { (temperature, heat) ->
      assertEquals(
        WaterGoal(2000.0, 0.0, heat, 2000.0 + heat, WaterGoalReason.ADAPTIVE),
        goal(lastWeightKg = null, weather = currentWeather.copy(maxCelsius = temperature)),
      )
    }
  }

  @Test
  fun `50 kg nao reduz a base e ainda permite a parcela de calor`() {
    listOf(29.0 to 0.0, 35.0 to 500.0).forEach { (temperature, heat) ->
      assertEquals(
        WaterGoal(2000.0, 0.0, heat, 2000.0 + heat, WaterGoalReason.ADAPTIVE),
        goal(lastWeightKg = 50.0, weather = currentWeather.copy(maxCelsius = temperature)),
      )
    }
  }

  @Test
  fun `base de 2001 sem peso arredonda para 2050 apenas com clima utilizavel`() {
    assertEquals(
      WaterGoal(2001.0, 0.0, 0.0, 2050.0, WaterGoalReason.ADAPTIVE),
      goal(baseMl = 2001.0, lastWeightKg = null, weather = currentWeather.copy(maxCelsius = 29.0)),
    )
    assertFallback(WaterGoalReason.OFFLINE, goal(baseMl = 2001.0, lastWeightKg = null, isOnline = false), 2001.0)
  }

  @Test
  fun `arredonda apenas a soma final sem arredondar a parcela de peso`() {
    val result = goal(lastWeightKg = 70.01)
    assertEquals(450.35, result.weightAdjustmentMl, 1e-9)
    assertEquals(250.0, result.heatAdjustmentMl, 0.0)
    assertEquals(2750.0, result.effectiveMl!!, 0.0)
  }

  @Test
  fun `peso invalido equivale a peso ausente sem bloquear o clima`() {
    listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY).forEach { weight ->
      assertEquals(goal(lastWeightKg = null), goal(lastWeightKg = weight))
    }
  }

  @Test
  fun `base nula zero negativa ou nao finita nao tem meta efetiva`() {
    listOf(null, 0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY).forEach { base ->
      val result = goal(baseMl = base)
      assertEquals(base, result.baseMl)
      assertNull(result.effectiveMl)
      assertEquals(0.0, result.weightAdjustmentMl, 0.0)
      assertEquals(0.0, result.heatAdjustmentMl, 0.0)
      assertEquals(WaterGoalReason.INVALID_BASE, result.reason)
    }
  }

  @Test
  fun `adaptacao desligada preserva a base sem aplicar peso calor ou arredondamento`() {
    assertFallback(WaterGoalReason.DISABLED, goal(baseMl = 2001.0, adaptiveEnabled = false), 2001.0)
  }

  @Test
  fun `sem cidade ou offline preserva a base em todos os exemplos de peso e calor`() {
    listOf(70.0, 50.0, null).forEach { weight ->
      listOf(29.0, 29.9, 30.0, 32.0, 35.0).forEach { temperature ->
        val weather = currentWeather.copy(maxCelsius = temperature)
        assertFallback(WaterGoalReason.NO_CITY, goal(lastWeightKg = weight, selectedCityId = null, weather = weather))
        assertFallback(WaterGoalReason.OFFLINE, goal(lastWeightKg = weight, isOnline = false, weather = weather))
      }
    }
  }

  @Test
  fun `peso sozinho sem clima nao aumenta a meta`() {
    assertFallback(WaterGoalReason.NO_CURRENT_WEATHER, goal(baseMl = 2001.0, weather = null), 2001.0)
  }

  @Test
  fun `falha da ultima consulta invalida ate cache de hoje da mesma cidade`() {
    assertFallback(WaterGoalReason.NO_CURRENT_WEATHER, goal(baseMl = 2001.0, lastUpdateFailed = true), 2001.0)
  }

  @Test
  fun `cache de ontem ou de data futura nao aumenta a meta`() {
    listOf(today.minusDays(1), today.plusDays(1)).forEach { date ->
      assertFallback(WaterGoalReason.NO_CURRENT_WEATHER, goal(weather = currentWeather.copy(day = date)))
    }
  }

  @Test
  fun `cidade trocada invalida cache mesmo com data atual`() {
    assertFallback(WaterGoalReason.NO_CURRENT_WEATHER, goal(selectedCityId = cityId + 1))
  }

  @Test
  fun `maxima ausente ou nao finita nao autoriza nem a parcela de peso`() {
    listOf(null, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY).forEach { temperature ->
      assertFallback(WaterGoalReason.NO_CURRENT_WEATHER, goal(weather = currentWeather.copy(maxCelsius = temperature)))
    }
  }

  @Test
  fun `unidade diferente de Celsius nao e convertida nem utilizada`() {
    listOf("°F", "K", "C", "").forEach { unit ->
      assertFallback(WaterGoalReason.NO_CURRENT_WEATHER, goal(weather = currentWeather.copy(unit = unit)))
    }
  }

  @Test
  fun `temperatura negativa finita continua sendo clima utilizavel`() {
    assertEquals(
      WaterGoal(2000.0, 450.0, 0.0, 2450.0, WaterGoalReason.ADAPTIVE),
      goal(weather = currentWeather.copy(maxCelsius = -5.0)),
    )
  }

  @Test
  fun `dia e conferido em Sao Paulo na virada de UTC e na meia noite local`() {
    assertEquals(WaterGoalReason.ADAPTIVE, goal().reason)
    val midnight = Instant.parse("2026-10-21T03:00:00Z")
    assertFallback(WaterGoalReason.NO_CURRENT_WEATHER, goal(at = midnight))
    assertEquals(
      WaterGoalReason.ADAPTIVE,
      goal(at = midnight, weather = currentWeather.copy(day = today.plusDays(1))).reason,
    )
  }

  @Test
  fun `motivos seguem prioridade base invalida desligado sem cidade offline e clima`() {
    assertEquals(
      WaterGoalReason.INVALID_BASE,
      goal(baseMl = null, adaptiveEnabled = false, selectedCityId = null, isOnline = false, weather = null).reason,
    )
    assertFallback(
      WaterGoalReason.DISABLED,
      goal(adaptiveEnabled = false, selectedCityId = null, isOnline = false, weather = null),
    )
    assertFallback(WaterGoalReason.NO_CITY, goal(selectedCityId = null, isOnline = false, weather = null))
    assertFallback(WaterGoalReason.OFFLINE, goal(isOnline = false, weather = null, lastUpdateFailed = true))
  }

  @Test
  fun `mesmas entradas produzem o mesmo resultado sem alterar o clima recebido`() {
    val original = currentWeather.copy()
    val first = goal()
    assertEquals(first, goal())
    assertEquals(original, currentWeather)
    assertEquals(2000.0, first.baseMl!!, 0.0)
  }

  private fun assertFallback(reason: WaterGoalReason, result: WaterGoal, baseMl: Double = 2000.0) {
    assertEquals(WaterGoal(baseMl, 0.0, 0.0, baseMl, reason), result)
  }

  private fun goal(
    baseMl: Double? = 2000.0,
    adaptiveEnabled: Boolean = true,
    lastWeightKg: Double? = 70.0,
    selectedCityId: Long? = cityId,
    isOnline: Boolean = true,
    weather: WaterGoalWeather? = currentWeather,
    lastUpdateFailed: Boolean = false,
    at: Instant = now,
  ): WaterGoal = calculateWaterGoal(
    baseMl = baseMl,
    adaptiveEnabled = adaptiveEnabled,
    lastWeightKg = lastWeightKg,
    cityId = selectedCityId,
    isOnline = isOnline,
    weather = weather,
    lastUpdateFailed = lastUpdateFailed,
    now = at,
  )
}
