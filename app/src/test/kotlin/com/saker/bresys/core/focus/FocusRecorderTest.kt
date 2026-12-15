package com.saker.bresys.core.focus

import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.data.EventRepository
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventType
import com.saker.bresys.feature.FakeEventRepository
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusRecorderTest {
  // 10:00:00 em Sao Paulo, quarta 2026-10-21.
  private val start = Instant.parse("2026-10-21T13:00:00Z")
  private val clock = MutableClock(start)
  private val events = FakeEventRepository()
  private var stored: FocusSession? = null
  private var clears = 0
  private val recorder = recorderOver(events)

  private fun recorderOver(repo: EventRepository) =
    FocusRecorder(
      events = repo,
      clock = clock,
      load = { stored },
      save = { stored = it },
      clear = {
        clears++
        stored = null
      },
    )

  private fun focusEvents() = events.events.value.filter { it.type == EventType.FOCUS }

  @Test
  fun `iniciar salva a sessao no instante do relogio`() = runTest {
    val session = recorder.start(25, itemId = "t1", title = "Relatorio")

    assertEquals(FocusSession(start, 25, "t1", "Relatorio"), session)
    assertEquals(session, stored)
  }

  @Test
  fun `iniciar corta o instante em milissegundos para a chave sobreviver ao DataStore`() = runTest {
    clock.now = start.plusNanos(123_456_789)

    val session = recorder.start(25, itemId = null, title = null)

    assertEquals(0, session.startedAt.nano % 1_000_000)
    assertEquals(start.plusMillis(123), session.startedAt)
  }

  @Test
  fun `iniciar com sessao ativa devolve a ativa e nao cria outra`() = runTest {
    val first = recorder.start(25, itemId = null, title = "A")
    clock.now = start.plusSeconds(60)

    val second = recorder.start(50, itemId = "t2", title = "B")

    assertEquals(first, second)
    assertEquals(first, stored)
  }

  @Test
  fun `titulo em branco vira nulo`() = runTest {
    assertNull(recorder.start(25, itemId = null, title = "   ").title)
  }

  @Test
  fun `duracao zero ou negativa e recusada`() = runTest {
    assertTrue(runCatching { recorder.start(0, null, null) }.exceptionOrNull() is IllegalArgumentException)
    assertNull(stored)
  }

  @Test
  fun `parar com 12 minutos e 40 segundos grava 12 e limpa a sessao`() = runTest {
    recorder.start(25, itemId = null, title = null)
    clock.now = start.plusSeconds(12 * 60 + 40)

    val event = recorder.finish(FocusOutcome.STOPPED)

    assertEquals(12.0, event!!.quantity!!, 0.0)
    assertEquals(12.0, focusEvents().single().quantity!!, 0.0)
    assertNull(stored)
  }

  @Test
  fun `parar com 59 segundos nao grava, mas limpa a sessao`() = runTest {
    recorder.start(25, itemId = null, title = null)
    clock.now = start.plusSeconds(59)

    assertNull(recorder.finish(FocusOutcome.STOPPED))

    assertTrue(focusEvents().isEmpty())
    assertNull(stored)
  }

  @Test
  fun `terminar grava o planejado mesmo com o relogio adiante`() = runTest {
    recorder.start(25, itemId = null, title = null)
    clock.now = start.plusSeconds(25 * 60 + 200)

    val event = recorder.finish(FocusOutcome.COMPLETED)

    assertEquals(25.0, event!!.quantity!!, 0.0)
    assertNull(stored)
  }

  @Test
  fun `finish duas vezes grava um evento so`() = runTest {
    recorder.start(25, itemId = null, title = null)
    clock.now = start.plusSeconds(25 * 60)

    assertNotNull(recorder.finish(FocusOutcome.COMPLETED))
    assertNull(recorder.finish(FocusOutcome.COMPLETED))
    assertNull(recorder.finish(FocusOutcome.STOPPED))

    assertEquals(1, focusEvents().size)
  }

  @Test
  fun `finish concorrente grava um evento so`() = runTest {
    recorder.start(25, itemId = null, title = null)
    clock.now = start.plusSeconds(25 * 60)

    val results = listOf(async { recorder.finish(FocusOutcome.COMPLETED) }, async { recorder.finish(FocusOutcome.COMPLETED) }).awaitAll()

    assertEquals(1, results.count { it != null })
    assertEquals(1, focusEvents().size)
  }

  @Test
  fun `finish sem sessao devolve nulo e nada grava`() = runTest {
    assertNull(recorder.finish(FocusOutcome.COMPLETED))
    assertTrue(events.events.value.isEmpty())
  }

  @Test
  fun `queda entre record e clear devolve o mesmo evento na proxima abertura`() = runTest {
    val session = recorder.start(25, itemId = null, title = null)
    clock.now = start.plusSeconds(25 * 60)
    val first = recorder.finish(FocusOutcome.COMPLETED)!!
    // simula a queda: o evento ficou gravado e a sessao nao foi limpa
    stored = session

    clock.now = start.plusSeconds(40 * 60)
    val second = recorder.finish(FocusOutcome.COMPLETED)

    assertEquals(first.id, second!!.id)
    assertEquals(1, focusEvents().size)
    assertNull(stored)
  }

  @Test
  fun `record que falha mantem a sessao para a proxima tentativa`() = runTest {
    val failing =
      object : EventRepository by events {
        override suspend fun record(event: Event): String = error("disco cheio")
      }
    val broken = recorderOver(failing)
    broken.start(25, itemId = null, title = null)
    clock.now = start.plusSeconds(25 * 60)

    assertTrue(runCatching { broken.finish(FocusOutcome.COMPLETED) }.exceptionOrNull() is IllegalStateException)

    assertNotNull(stored)
    assertEquals(0, clears)
  }

  @Test
  fun `finishIfDue antes do fim nao faz nada`() = runTest {
    recorder.start(25, itemId = null, title = null)
    clock.now = start.plusSeconds(25 * 60 - 1)

    assertNull(recorder.finishIfDue())

    assertNotNull(stored)
    assertTrue(focusEvents().isEmpty())
  }

  @Test
  fun `finishIfDue no fim grava o planejado`() = runTest {
    recorder.start(25, itemId = null, title = null)
    clock.now = start.plusSeconds(25 * 60)

    val event = recorder.finishIfDue()

    assertEquals(25.0, event!!.quantity!!, 0.0)
    assertNull(stored)
  }

  @Test
  fun `finishIfDue sem sessao devolve nulo`() = runTest {
    assertNull(recorder.finishIfDue())
  }

  @Test
  fun `descartar limpa a sessao sem gravar evento`() = runTest {
    recorder.start(25, itemId = null, title = null)
    clock.now = start.plusSeconds(25 * 60)

    recorder.discard()

    assertNull(stored)
    assertEquals(1, clears)
    assertTrue(focusEvents().isEmpty())
  }

  @Test
  fun `descartar sem sessao nao faz nada`() = runTest {
    recorder.discard()

    assertEquals(0, clears)
  }

  private class MutableClock(var now: Instant) : Clock() {
    override fun getZone(): ZoneId = APP_ZONE

    override fun withZone(zone: ZoneId): Clock = this

    override fun instant(): Instant = now
  }
}
