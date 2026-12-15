package com.saker.bresys.feature.insights

import com.saker.bresys.core.data.EventRepository
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import com.saker.bresys.feature.FakeEventRepository
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SleepEntryViewModelTest {

  private val zone = ZoneId.of("America/Sao_Paulo")
  private val now = Instant.parse("2026-10-12T15:00:00Z")
  private val clock: Clock = Clock.fixed(now, zone)
  private val validationError = "Informe de 1 minuto a 24 horas"

  @Before
  fun setUp() {
    Dispatchers.setMain(StandardTestDispatcher())
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  private fun viewModel(events: EventRepository) = SleepEntryViewModel(events, clock, zone)

  @Test
  fun `sono de hoje grava o contrato completo e limpa o formulario`() = runTest {
    val events = FakeEventRepository()
    val model = viewModel(events)
    model.editHours("7")
    model.editMinutes("30")

    model.save()
    assertTrue(model.state.value.saving)
    runCurrent()

    val event = events.events.value.single()
    assertTrue(event.id.isNotBlank())
    assertEquals(now, event.occurredAt)
    assertEquals(EventType.SLEEP, event.type)
    assertEquals(EventSource.MANUAL, event.source)
    assertEquals(EventStatus.CONFIRMED, event.status)
    assertEquals(7.5, event.quantity!!, 0.0)
    assertEquals("hour", event.unit)
    assertNull(event.dedupeKey)
    assertEquals(SleepEntryState(savedMessage = "Sono registrado."), model.state.value)
  }

  @Test
  fun `sono de ontem grava o instante um dia antes`() = runTest {
    val events = FakeEventRepository()
    val model = viewModel(events)
    model.editHours("6")
    model.chooseDay(SleepDay.YESTERDAY)

    model.save()
    runCurrent()

    val event = events.events.value.single()
    assertEquals(Instant.parse("2026-10-11T15:00:00Z"), event.occurredAt)
    assertEquals(6.0, event.quantity!!, 0.0)
  }

  @Test
  fun `campo vazio conta como zero e so os minutos bastam`() = runTest {
    val events = FakeEventRepository()
    val model = viewModel(events)
    model.editMinutes("45")

    model.save()
    runCurrent()

    assertEquals(0.75, events.events.value.single().quantity!!, 0.0)
  }

  @Test
  fun `vinte e quatro horas exatas passam`() = runTest {
    val events = FakeEventRepository()
    val model = viewModel(events)
    model.editHours("24")

    model.save()
    runCurrent()

    assertEquals(24.0, events.events.value.single().quantity!!, 0.0)
  }

  @Test
  fun `total fora de um minuto a vinte e quatro horas e recusado sem gravar`() = runTest {
    val events = FakeEventRepository()
    val model = viewModel(events)
    val invalid =
      listOf(
        "25" to "",
        "24" to "30",
        "" to "",
        "0" to "0",
        "1" to "60",
        "abc" to "",
        "" to "xx",
        "-1" to "",
      )

    for ((hours, minutes) in invalid) {
      model.editHours(hours)
      model.editMinutes(minutes)
      model.save()
      runCurrent()

      assertTrue("gravou com '$hours' e '$minutes'", events.events.value.isEmpty())
      assertEquals(validationError, model.state.value.error)
      assertEquals(hours, model.state.value.hoursText)
      assertEquals(minutes, model.state.value.minutesText)
      assertFalse(model.state.value.saving)
    }
  }

  @Test
  fun `editar um campo limpa o erro de validacao`() = runTest {
    val model = viewModel(FakeEventRepository())
    model.save()
    runCurrent()
    assertEquals(validationError, model.state.value.error)

    model.editHours("8")

    assertNull(model.state.value.error)
  }

  @Test
  fun `toque duplo antes da corrotina comecar grava um evento so`() = runTest {
    val events = FakeEventRepository()
    val model = viewModel(events)
    model.editHours("7")

    model.save()
    model.save()
    runCurrent()

    assertEquals(1, events.events.value.size)
  }

  @Test
  fun `toque durante a escrita nao duplica nem limpa antes da hora`() = runTest {
    val saved = FakeEventRepository()
    val gate = CompletableDeferred<Unit>()
    val events =
      object : EventRepository by saved {
        override suspend fun record(event: Event): String {
          gate.await()
          return saved.record(event)
        }
      }
    val model = viewModel(events)
    model.editHours("7")

    model.save()
    runCurrent()
    model.save()
    model.editHours("9")
    model.chooseDay(SleepDay.YESTERDAY)
    runCurrent()

    assertTrue(saved.events.value.isEmpty())
    assertEquals("7", model.state.value.hoursText)
    assertEquals(SleepDay.TODAY, model.state.value.day)
    assertTrue(model.state.value.saving)

    gate.complete(Unit)
    runCurrent()

    assertEquals(1, saved.events.value.size)
    assertEquals(SleepEntryState(savedMessage = "Sono registrado."), model.state.value)
  }

  @Test
  fun `duas gravacoes no mesmo dia ficam as duas`() = runTest {
    val events = FakeEventRepository()
    val model = viewModel(events)

    model.editHours("6")
    model.save()
    runCurrent()
    model.editMinutes("30")
    model.save()
    runCurrent()

    assertEquals(listOf(6.0, 0.5), events.events.value.map { it.quantity })
    assertEquals(2, events.events.value.map { it.id }.distinct().size)
  }

  @Test
  fun `dispensar a mensagem limpa so a mensagem`() = runTest {
    val model = viewModel(FakeEventRepository())
    model.editHours("7")
    model.save()
    runCurrent()
    assertNotNull(model.state.value.savedMessage)

    model.dismissMessage()

    assertEquals(SleepEntryState(), model.state.value)
  }

  @Test
  fun `falha local preserva o formulario e permite tentar de novo`() = runTest {
    val saved = FakeEventRepository()
    var fail = true
    val events =
      object : EventRepository by saved {
        override suspend fun record(event: Event): String {
          if (fail) throw IllegalStateException("falha local")
          return saved.record(event)
        }
      }
    val model = viewModel(events)
    model.editHours("7")
    model.chooseDay(SleepDay.YESTERDAY)

    model.save()
    runCurrent()

    assertTrue(saved.events.value.isEmpty())
    assertEquals("7", model.state.value.hoursText)
    assertEquals(SleepDay.YESTERDAY, model.state.value.day)
    assertEquals("Não foi possível registrar. Tente novamente.", model.state.value.error)
    assertNull(model.state.value.savedMessage)
    assertFalse(model.state.value.saving)

    fail = false
    model.save()
    runCurrent()

    assertEquals(1, saved.events.value.size)
    assertEquals(SleepEntryState(savedMessage = "Sono registrado."), model.state.value)
  }
}
