package com.saker.bresys.core.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.LocalTime

class ConvertersTest {
  private val converters = Converters()

  @Test
  fun `instant volta igual depois de virar millis`() {
    val value = Instant.parse("2026-10-05T14:32:07Z")

    val stored = converters.instantToMillis(value)

    assertEquals(0L, converters.instantToMillis(Instant.EPOCH))
    assertEquals(value, converters.millisToInstant(stored))
  }

  @Test
  fun `instant nulo nao vira zero`() {
    assertNull(converters.instantToMillis(null))
    assertNull(converters.millisToInstant(null))
  }

  @Test
  fun `lista de tags volta igual e na mesma ordem`() {
    val tags = listOf("agua", "casa", "sem acento")

    val stored = converters.stringListToJson(tags)

    assertEquals(tags, converters.jsonToStringList(stored))
  }

  @Test
  fun `lista de tags vazia nao vira nulo`() {
    val stored = converters.stringListToJson(emptyList())

    assertEquals("[]", stored)
    assertEquals(emptyList<String>(), converters.jsonToStringList(stored))
  }

  @Test
  fun `padrao de vibracao volta igual`() {
    val pattern = listOf(0L, 180L, 120L, 180L)

    val stored = converters.longListToJson(pattern)

    assertEquals(pattern, converters.jsonToLongList(stored))
  }

  @Test
  fun `metadata volta igual com chave e valor preservados`() {
    val metadata = mapOf("merchant" to "iFood", "installment" to "2/10")

    val stored = converters.stringMapToJson(metadata)

    assertEquals(metadata, converters.jsonToStringMap(stored))
  }

  @Test
  fun `schedule de intervalo volta igual`() {
    val schedule = ReminderSchedule(
      everyMinutes = 90,
      from = LocalTime.of(8, 0),
      to = LocalTime.of(22, 30),
    )

    val stored = converters.scheduleToJson(schedule)

    assertEquals(schedule, converters.jsonToSchedule(stored))
  }

  @Test
  fun `schedule de horario fixo volta igual`() {
    val schedule = ReminderSchedule(
      everyMinutes = null,
      from = LocalTime.of(0, 0),
      to = LocalTime.of(23, 59),
      atTimes = listOf(LocalTime.of(7, 30), LocalTime.of(19, 45)),
    )

    val stored = converters.scheduleToJson(schedule)

    assertEquals(schedule, converters.jsonToSchedule(stored))
  }

  @Test
  fun `janela de silencio que atravessa a meia noite volta igual`() {
    val windows = listOf(
      SilentWindow(from = LocalTime.of(23, 0), to = LocalTime.of(7, 0)),
      SilentWindow(from = LocalTime.of(13, 0), to = LocalTime.of(14, 0)),
    )

    val stored = converters.silentWindowsToJson(windows)

    assertEquals(windows, converters.jsonToSilentWindows(stored))
  }
}
