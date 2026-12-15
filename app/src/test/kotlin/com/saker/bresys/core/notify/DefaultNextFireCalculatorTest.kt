package com.saker.bresys.core.notify

import com.saker.bresys.core.data.Reminder
import com.saker.bresys.core.data.ReminderKind
import com.saker.bresys.core.data.ReminderSchedule
import com.saker.bresys.core.data.SilentWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

class DefaultNextFireCalculatorTest {

  private val zone = ZoneId.of("America/Sao_Paulo")
  private val calculator = DefaultNextFireCalculator(zone)

  @Test
  fun `dispara no proximo slot dentro da janela`() {
    val now = clockAt("2026-10-05T09:10").instant()

    val next = calculator.next(hydration(), now, consecutiveIgnored = 0)

    assertEquals(at("2026-10-05T10:00"), next)
  }

  @Test
  fun `depois do fim da janela pula para o inicio do dia seguinte`() {
    val now = clockAt("2026-10-05T22:30").instant()

    val next = calculator.next(hydration(), now, consecutiveIgnored = 0)

    assertEquals(at("2026-10-06T08:00"), next)
  }

  @Test
  fun `slot dentro da janela de silencio e descartado`() {
    val reminder = hydration(
      silentWindows = listOf(SilentWindow(LocalTime.of(13, 0), LocalTime.of(14, 0))),
    )
    val now = clockAt("2026-10-05T12:10").instant()

    val next = calculator.next(reminder, now, consecutiveIgnored = 0)

    assertEquals(at("2026-10-05T14:00"), next)
  }

  @Test
  fun `janela de silencio que atravessa a meia noite segura ate o fim dela`() {
    val reminder = hydration(
      schedule = ReminderSchedule(
        everyMinutes = 60,
        from = LocalTime.of(0, 0),
        to = LocalTime.of(23, 0),
      ),
      silentWindows = listOf(SilentWindow(LocalTime.of(22, 0), LocalTime.of(7, 0))),
    )
    val now = clockAt("2026-10-05T21:30").instant()

    val next = calculator.next(reminder, now, consecutiveIgnored = 0)

    assertEquals(at("2026-10-06T07:00"), next)
  }

  @Test
  fun `tres ignorados seguidos pausam o lembrete`() {
    val now = clockAt("2026-10-05T09:10").instant()

    val next = calculator.next(hydration(), now, consecutiveIgnored = 3)

    assertNull(next)
  }

  @Test
  fun `registro zera o contador e o lembrete volta a agendar`() {
    val now = clockAt("2026-10-05T09:10").instant()
    val paused = calculator.next(hydration(), now, consecutiveIgnored = 3)

    val resumed = calculator.next(hydration(), now, consecutiveIgnored = 0)

    assertNull(paused)
    assertEquals(at("2026-10-05T10:00"), resumed)
  }

  @Test
  fun `horario fixo usa a lista de horarios e nao o intervalo`() {
    val reminder = hydration(
      kind = ReminderKind.MEDICINE,
      schedule = ReminderSchedule(
        everyMinutes = 60,
        atTimes = listOf(LocalTime.of(8, 0), LocalTime.of(12, 0), LocalTime.of(20, 0)),
      ),
    )
    val now = clockAt("2026-10-05T12:05").instant()

    val next = calculator.next(reminder, now, consecutiveIgnored = 0)

    assertEquals(at("2026-10-05T20:00"), next)
  }

  @Test
  fun `horario fixo passado do ultimo do dia cai no primeiro do dia seguinte`() {
    val reminder = hydration(
      kind = ReminderKind.MEDICINE,
      schedule = ReminderSchedule(
        atTimes = listOf(LocalTime.of(8, 0), LocalTime.of(20, 0)),
      ),
    )
    val now = clockAt("2026-10-05T20:01").instant()

    val next = calculator.next(reminder, now, consecutiveIgnored = 0)

    assertEquals(at("2026-10-06T08:00"), next)
  }

  private fun hydration(
    kind: ReminderKind = ReminderKind.WATER,
    schedule: ReminderSchedule = ReminderSchedule(
      everyMinutes = 60,
      from = LocalTime.of(8, 0),
      to = LocalTime.of(22, 0),
    ),
    silentWindows: List<SilentWindow> = emptyList(),
  ) = Reminder(
    id = "reminder-water",
    name = "Água",
    kind = kind,
    schedule = schedule,
    silentWindows = silentWindows,
  )

  private fun clockAt(localDateTime: String): Clock = Clock.fixed(at(localDateTime), zone)

  private fun at(localDateTime: String): Instant =
    LocalDateTime.parse(localDateTime).atZone(zone).toInstant()
}
