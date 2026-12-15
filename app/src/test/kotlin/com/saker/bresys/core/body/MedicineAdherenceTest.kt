package com.saker.bresys.core.body

import com.saker.bresys.core.data.REMINDER_ID_KEY
import com.saker.bresys.core.data.Reminder
import com.saker.bresys.core.data.ReminderKind
import com.saker.bresys.core.data.ReminderLog
import com.saker.bresys.core.data.ReminderOutcome
import com.saker.bresys.core.data.ReminderSchedule
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class MedicineAdherenceTest {
  private val now = Instant.parse("2026-10-20T15:00:00Z")
  private val medicine = Reminder(
    id = "medicine",
    name = "Remédio",
    kind = ReminderKind.MEDICINE,
    schedule = ReminderSchedule(atTimes = listOf(LocalTime.of(8, 0))),
  )

  @Test
  fun `exemplo do plano com quatro slots tres disparos e dois registros resulta em 67 por cento`() {
    val logs = listOf(
      slot("first", 1, acted = true),
      slot("second", 2, acted = true),
      slot("third", 3),
      slot("fourth", 4).copy(firedAt = null, outcome = ReminderOutcome.MISSED),
    )
    val result = calculateMedicineAdherence(medicine, logs, logs.take(2).map { response(it) }, now)

    assertEquals(3, result.firedCount)
    assertEquals(2, result.registeredCount)
    assertEquals(1, result.notFiredCount)
    assertEquals(1, result.unregisteredCount)
    assertEquals(0, result.recoveredExcludedCount)
    assertEquals(67, result.percentage!!)
  }

  @Test
  fun `percentual arredonda metades para cima e tambem representa zero e cem`() {
    listOf(8 to 13, 16 to 6, 6 to 17).forEach { (count, percentage) ->
      val logs = (1..count).map { slot("slot-$it", it.toLong(), acted = it == 1) }
      val result = calculateMedicineAdherence(medicine, logs, listOf(response(logs.first())), now)
      assertEquals(percentage, result.percentage!!)
    }
    val log = slot("single", acted = true)
    assertEquals(0, calculateMedicineAdherence(medicine, listOf(log), emptyList(), now).percentage!!)
    assertEquals(100, calculateMedicineAdherence(medicine, listOf(log), listOf(response(log)), now).percentage!!)
  }

  @Test
  fun `sem logs nao inventa disparos nem percentual`() {
    val result = calculateMedicineAdherence(medicine, emptyList(), emptyList(), now)

    assertEquals(MedicineAdherence(0, 0, 0, 0), result)
    assertEquals(0, result.unregisteredCount)
    assertNull(result.percentage)
  }

  @Test
  fun `sem disparo nem mesmo um evento ligado ao log comprova registro`() {
    val log = slot("not-fired", acted = true).copy(firedAt = null)
    val result = calculateMedicineAdherence(medicine, listOf(log), listOf(response(log)), now)

    assertEquals(MedicineAdherence(0, 0, 1, 0), result)
    assertNull(result.percentage)
  }

  @Test
  fun `separa dois remedios pelo id mesmo com nomes iguais e inclui suplemento MEDICINE`() {
    val supplement = medicine.copy(id = "supplement")
    val first = slot("first", acted = true)
    val second = first.copy(id = "second", reminderId = supplement.id, eventId = "event-second")
    val stretch = first.copy(id = "stretch", reminderId = "stretch", eventId = "event-stretch")
    val logs = listOf(first, second, stretch)
    val events = listOf(response(first), response(stretch))

    val firstResult = calculateMedicineAdherence(medicine, logs, events, now)
    val secondResult = calculateMedicineAdherence(supplement, logs, events, now)
    assertEquals(MedicineAdherence(1, 1, 0, 0), firstResult)
    assertEquals(MedicineAdherence(1, 0, 0, 0), secondResult)
    assertEquals(100, firstResult.percentage!!)
    assertEquals(0, secondResult.percentage!!)
  }

  @Test
  fun `calculo aceita somente lembrete MEDICINE`() {
    ReminderKind.entries.filter { it != ReminderKind.MEDICINE }.forEach { kind ->
      assertThrows(IllegalArgumentException::class.java) {
        calculateMedicineAdherence(medicine.copy(kind = kind), emptyList(), emptyList(), now)
      }
    }
  }

  @Test
  fun `janela movel inclui exatamente sete dias atras e cinco minutos atras`() {
    val start = now.minus(Duration.ofDays(7))
    val end = now.minus(Duration.ofMinutes(5))
    val logs = listOf(start, end).mapIndexed { index, at ->
      slot("limit-$index", acted = true).copy(scheduledAt = at, firedAt = at, actedAt = now)
    }

    assertEquals(
      MedicineAdherence(2, 2, 0, 0),
      calculateMedicineAdherence(medicine, logs, logs.map { response(it) }, now),
    )
  }

  @Test
  fun `exclui um nanossegundo fora dos limites e slots futuros de todas as contagens`() {
    val times = listOf(
      now.minus(Duration.ofDays(7)).minusNanos(1),
      now.minus(Duration.ofMinutes(5)).plusNanos(1),
      now,
      now.plusSeconds(3600),
    )
    val local = times.mapIndexed { index, at -> slot("outside-$index", acted = true).copy(scheduledAt = at) }
    val recovered = local.map { it.copy(id = "restored-${it.id}", localAlarmExpected = false) }

    assertEquals(
      MedicineAdherence(0, 0, 0, 0),
      calculateMedicineAdherence(medicine, local + recovered, local.map { response(it) }, now),
    )
  }

  @Test
  fun `janela usa scheduledAt e nao o instante de disparo ou resposta`() {
    val old = slot("old", acted = true).copy(scheduledAt = now.minus(Duration.ofDays(8)), actedAt = now)
    val recent = slot("recent", 2, acted = true).copy(actedAt = now)

    assertEquals(
      MedicineAdherence(1, 1, 0, 0),
      calculateMedicineAdherence(medicine, listOf(old, recent), listOf(response(old), response(recent)), now),
    )
  }

  @Test
  fun `logs apenas recuperados ficam separados sem falso zero de adesao`() {
    val logs = listOf(slot("first", acted = true), slot("second", 2).copy(firedAt = null))
      .map { it.copy(localAlarmExpected = false) }
    val result = calculateMedicineAdherence(medicine, logs, listOf(response(logs.first())), now)

    assertEquals(MedicineAdherence(0, 0, 0, 2), result)
    assertNull(result.percentage)
  }

  @Test
  fun `recuperados sao contados por slot da janela e do remedio consultado`() {
    val log = slot("restored", acted = true).copy(localAlarmExpected = false)
    val logs = listOf(
      log,
      log.copy(id = "duplicate"),
      log.copy(id = "other-medicine", reminderId = "other"),
      log.copy(id = "old", scheduledAt = now.minus(Duration.ofDays(8))),
    )

    assertEquals(MedicineAdherence(0, 0, 0, 1), calculateMedicineAdherence(medicine, logs, emptyList(), now))
  }

  @Test
  fun `duplicata local prevalece sobre recuperada independentemente da ordem e do id`() {
    val local = slot("z-local")
    val recovered = local.copy(
      id = "a-recovered",
      actedAt = now,
      outcome = ReminderOutcome.ACTED,
      eventId = "recovered-event",
      localAlarmExpected = false,
    )
    listOf(listOf(local, recovered), listOf(recovered, local)).forEach { logs ->
      assertEquals(
        MedicineAdherence(1, 0, 0, 0),
        calculateMedicineAdherence(medicine, logs, listOf(response(recovered)), now),
      )
    }
  }

  @Test
  fun `empate entre locais usa menor id e nao a resposta mais favoravel`() {
    val selected = slot("a")
    val other = slot("z", acted = true)
    listOf(listOf(selected, other), listOf(other, selected)).forEach { logs ->
      assertEquals(
        MedicineAdherence(1, 0, 0, 0),
        calculateMedicineAdherence(medicine, logs, listOf(response(other)), now),
      )
    }
  }

  @Test
  fun `empate entre locais usa menor id mesmo quando o outro nao disparou`() {
    val selected = slot("a", acted = true)
    val other = selected.copy(id = "z", firedAt = null, actedAt = null, outcome = null, eventId = null)
    listOf(listOf(selected, other), listOf(other, selected)).forEach { logs ->
      assertEquals(
        MedicineAdherence(1, 1, 0, 0),
        calculateMedicineAdherence(medicine, logs, listOf(response(selected)), now),
      )
    }
  }

  @Test
  fun `registro exige evento existente confirmado HABIT_CHECK do mesmo reminder_id`() {
    val log = slot("acted", acted = true)
    val valid = response(log)
    val invalidEvents = listOf(
      emptyList(),
      listOf(valid.copy(id = "unlinked")),
      listOf(valid.copy(status = EventStatus.DISMISSED)),
      listOf(valid.copy(status = EventStatus.PENDING)),
      listOf(valid.copy(type = EventType.WATER)),
      listOf(valid.copy(metadata = emptyMap())),
      listOf(valid.copy(metadata = mapOf(REMINDER_ID_KEY to "other-medicine"))),
      listOf(valid.copy(metadata = mapOf("item_id" to medicine.id))),
    )
    invalidEvents.forEach { events ->
      assertEquals(MedicineAdherence(1, 0, 0, 0), calculateMedicineAdherence(medicine, listOf(log), events, now))
    }
    assertEquals(
      MedicineAdherence(1, 0, 0, 0),
      calculateMedicineAdherence(medicine, listOf(log.copy(eventId = null)), listOf(valid), now),
    )
  }

  @Test
  fun `outro check confirmado do mesmo remedio nao substitui eventId ausente ou descartado`() {
    val log = slot("acted", acted = true)
    val other = response(log).copy(id = "other-event")
    val dismissed = response(log).copy(status = EventStatus.DISMISSED)

    assertEquals(
      MedicineAdherence(1, 0, 0, 0),
      calculateMedicineAdherence(medicine, listOf(log), listOf(other, dismissed), now),
    )
  }

  @Test
  fun `disparo futuro nao entra no denominador mesmo com resposta e evento`() {
    val log = slot("future-fire", acted = true).copy(firedAt = now.plusNanos(1))

    assertEquals(
      MedicineAdherence(0, 0, 1, 0),
      calculateMedicineAdherence(medicine, listOf(log), listOf(response(log)), now),
    )
  }

  @Test
  fun `actedAt ausente ou futuro e outcome diferente de ACTED nao comprovam resposta`() {
    val log = slot("acted", acted = true)
    val invalid = listOf(log.copy(actedAt = null), log.copy(actedAt = now.plusNanos(1))) +
      listOf(null, ReminderOutcome.FIRED, ReminderOutcome.IGNORED, ReminderOutcome.MISSED)
        .map { log.copy(outcome = it) }
    invalid.forEach { candidate ->
      assertEquals(
        MedicineAdherence(1, 0, 0, 0),
        calculateMedicineAdherence(medicine, listOf(candidate), listOf(response(log)), now),
      )
    }
  }

  @Test
  fun `disparo e resposta exatamente em now sao inclusivos`() {
    val log = slot("now", acted = true).copy(firedAt = now, actedAt = now)

    assertEquals(
      MedicineAdherence(1, 1, 0, 0),
      calculateMedicineAdherence(medicine, listOf(log), listOf(response(log)), now),
    )
  }

  @Test
  fun `slot FIRED vencido fica sem registro ate uma resposta tardia comprovada`() {
    val log = slot("late")
    val initial = calculateMedicineAdherence(medicine, listOf(log), emptyList(), now)
    assertEquals(MedicineAdherence(1, 0, 0, 0), initial)
    assertEquals(1, initial.unregisteredCount)

    val later = now.plusSeconds(3600)
    val acted = log.copy(actedAt = later, outcome = ReminderOutcome.ACTED, eventId = "late-event")
    val event = response(acted).copy(occurredAt = later)
    assertEquals(MedicineAdherence(1, 0, 0, 0), calculateMedicineAdherence(medicine, listOf(acted), listOf(event), now))
    val updated = calculateMedicineAdherence(medicine, listOf(acted), listOf(event), later)
    assertEquals(MedicineAdherence(1, 1, 0, 0), updated)
    assertEquals(0, updated.unregisteredCount)
    assertEquals(100, updated.percentage!!)
  }

  @Test
  fun `desligar ou pausar por ignorados preserva historico sem inventar slots da agenda`() {
    val log = slot("acted", acted = true)
    val paused = medicine.copy(skipAfterIgnored = 1)
    val disabled = medicine.copy(enabled = false, schedule = ReminderSchedule(atTimes = emptyList()))
    listOf(medicine, paused, disabled).forEach { reminder ->
      assertEquals(
        MedicineAdherence(1, 1, 0, 0),
        calculateMedicineAdherence(reminder, listOf(log), listOf(response(log)), now),
      )
      assertEquals(MedicineAdherence(0, 0, 0, 0), calculateMedicineAdherence(reminder, emptyList(), emptyList(), now))
    }
  }

  private fun slot(id: String, hoursAgo: Long = 1, acted: Boolean = false): ReminderLog {
    val at = now.minus(Duration.ofHours(hoursAgo))
    return ReminderLog(
      id = id,
      reminderId = medicine.id,
      scheduledAt = at,
      firedAt = at.plusSeconds(10),
      actedAt = if (acted) at.plusSeconds(20) else null,
      outcome = if (acted) ReminderOutcome.ACTED else ReminderOutcome.FIRED,
      eventId = if (acted) "event-$id" else null,
    )
  }

  private fun response(log: ReminderLog): Event = Event(
    id = requireNotNull(log.eventId),
    occurredAt = log.actedAt ?: now,
    type = EventType.HABIT_CHECK,
    source = EventSource.REMINDER,
    metadata = mapOf(REMINDER_ID_KEY to log.reminderId),
  )
}
