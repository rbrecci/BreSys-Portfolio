package com.saker.bresys.feature.focus

import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.data.Item
import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.focus.FocusOutcome
import com.saker.bresys.core.focus.FocusRecorder
import com.saker.bresys.core.focus.FocusSession
import com.saker.bresys.core.focus.FocusStatus
import com.saker.bresys.core.items.TASK_KIND
import com.saker.bresys.feature.FakeEventRepository
import com.saker.bresys.feature.FakeItemRepository
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FocusViewModelTest {

  // 10:00:00 em Sao Paulo, quarta 2026-10-21.
  private val start = Instant.parse("2026-10-21T13:00:00Z")
  private val clock = MutableClock(start)
  private val events = FakeEventRepository()
  private val items = FakeItemRepository(now = start)
  private val stored = MutableStateFlow<FocusSession?>(null)

  private var alive = true
  private val started = mutableListOf<FocusSession>()
  private var stops = 0
  private var alarmCancels = 0

  private val recorder =
    FocusRecorder(
      events = events,
      clock = clock,
      load = { stored.value },
      save = { stored.value = it },
      clear = { stored.value = null },
    )

  private fun model() =
    FocusViewModel(
      recorder = recorder,
      sessions = stored,
      events = events,
      items = items,
      clock = clock,
      zone = APP_ZONE,
      serviceAlive = { alive },
      startService = { started += it },
      stopService = { stops++ },
      cancelAlarm = { alarmCancels++ },
    )

  @Before
  fun setUp() {
    Dispatchers.setMain(StandardTestDispatcher())
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  private fun TestScope.watch(model: FocusViewModel) {
    backgroundScope.launch { model.uiState.collect {} }
    runCurrent()
  }

  /** Move o relogio e deixa o ticker de um segundo recalcular o estado. */
  private fun TestScope.at(seconds: Long) {
    clock.now = start.plusSeconds(seconds)
    advanceTimeBy(1_000)
    runCurrent()
  }

  private fun focusEvents() = events.events.value.filter { it.type == EventType.FOCUS }

  private fun session25(itemId: String? = null, title: String? = null) =
    FocusSession(startedAt = start, plannedMinutes = 25, itemId = itemId, title = title)

  private fun task(id: String, title: String = "Tarefa $id") = Item(id = id, kind = TASK_KIND, title = title)

  @Test
  fun `sem sessao o estado e IDLE`() = runTest {
    val model = model()
    watch(model)

    assertEquals(FocusStatus.IDLE, model.uiState.value.status)
    assertNull(model.uiState.value.session)
  }

  @Test
  fun `sessao com servico vivo antes do fim e RUNNING com a contagem regressiva`() = runTest {
    stored.value = session25()
    val model = model()
    watch(model)

    at(10 * 60)

    val state = model.uiState.value
    assertEquals(FocusStatus.RUNNING, state.status)
    assertEquals(15 * 60L, state.remainingSeconds)
  }

  @Test
  fun `servico morto antes do fim e INTERRUPTED com os minutos que passaram`() = runTest {
    stored.value = session25()
    alive = false
    val model = model()
    watch(model)

    at(12 * 60 + 40)

    val state = model.uiState.value
    assertEquals(FocusStatus.INTERRUPTED, state.status)
    assertEquals(12, state.elapsedMinutes)
  }

  @Test
  fun `servico morto depois do fim e ENDED_UNRECORDED`() = runTest {
    stored.value = session25()
    alive = false
    val model = model()
    watch(model)

    at(40 * 60)

    assertEquals(FocusStatus.ENDED_UNRECORDED, model.uiState.value.status)
    assertEquals(0L, model.uiState.value.remainingSeconds)
  }

  @Test
  fun `servico vivo ate 30 segundos depois do fim ainda e RUNNING e depois disso nao`() = runTest {
    stored.value = session25()
    val model = model()
    watch(model)

    at(25 * 60 + 20)
    assertEquals(FocusStatus.RUNNING, model.uiState.value.status)

    at(25 * 60 + 31)
    assertEquals(FocusStatus.ENDED_UNRECORDED, model.uiState.value.status)
  }

  @Test
  fun `iniciar grava a sessao e liga o servico com ela`() = runTest {
    val model = model()
    watch(model)

    model.start(50, task("t1", "Relatorio"))
    runCurrent()

    val expected = FocusSession(start, 50, itemId = "t1", title = "Relatorio")
    assertEquals(expected, stored.value)
    assertEquals(listOf(expected), started)
    assertEquals(FocusStatus.RUNNING, model.uiState.value.status)
  }

  @Test
  fun `iniciar sem tarefa nao guarda item nem titulo`() = runTest {
    val model = model()

    model.start(25, null)
    runCurrent()

    assertEquals(FocusSession(start, 25), stored.value)
  }

  @Test
  fun `iniciar de novo recusa a segunda sessao e nao religa o servico`() = runTest {
    val model = model()
    watch(model)
    model.start(25, task("t1"))
    runCurrent()

    at(60)
    model.start(50, task("t2"))
    runCurrent()

    assertEquals(FocusSession(start, 25, itemId = "t1", title = "Tarefa t1"), stored.value)
    assertEquals(1, started.size)
  }

  @Test
  fun `dois toques seguidos em iniciar abrem uma sessao so`() = runTest {
    val model = model()

    model.start(25, null)
    model.start(50, null)
    runCurrent()

    assertEquals(25, stored.value!!.plannedMinutes)
    assertEquals(1, started.size)
  }

  @Test
  fun `enquanto o servico sobe a sessao nova nao aparece como interrompida`() = runTest {
    alive = false
    val model = model()
    watch(model)
    model.start(25, null)
    runCurrent()

    at(3)
    assertEquals(FocusStatus.RUNNING, model.uiState.value.status)

    at(6)
    assertEquals(FocusStatus.INTERRUPTED, model.uiState.value.status)
  }

  @Test
  fun `parar pede ao servico e com 12 minutos nao avisa`() = runTest {
    stored.value = session25()
    val model = model()
    watch(model)
    at(12 * 60 + 40)

    model.stop()
    runCurrent()

    assertEquals(1, stops)
    assertNull(model.notice.value)
  }

  @Test
  fun `parar com menos de 1 minuto avisa que nao conta`() = runTest {
    stored.value = session25()
    val model = model()
    watch(model)
    at(59)

    model.stop()
    runCurrent()

    assertEquals(1, stops)
    assertEquals("Menos de 1 minuto não conta.", model.notice.value)
  }

  @Test
  fun `parar sem sessao nao chama o servico`() = runTest {
    val model = model()

    model.stop()
    runCurrent()

    assertEquals(0, stops)
  }

  @Test
  fun `retomar religa o servico com a sessao e o endsAt originais`() = runTest {
    val session = session25(itemId = "t1", title = "Relatorio")
    stored.value = session
    alive = false
    val model = model()
    watch(model)
    at(10 * 60)
    assertEquals(FocusStatus.INTERRUPTED, model.uiState.value.status)

    model.resume()
    runCurrent()

    assertEquals(listOf(session), started)
    assertEquals(session.endsAt, started.single().endsAt)
    assertEquals(session, stored.value)
  }

  @Test
  fun `retomar com o fim ja passado nao liga o servico`() = runTest {
    stored.value = session25()
    alive = false
    val model = model()
    watch(model)
    at(24 * 60 + 59)
    assertEquals(FocusStatus.INTERRUPTED, model.uiState.value.status)

    // o toque chega entre dois ticks, depois do fim
    clock.now = start.plusSeconds(25 * 60 + 30)
    model.resume()
    runCurrent()

    assertTrue(started.isEmpty())
    assertEquals(0, alarmCancels)

    at(25 * 60 + 31)
    assertEquals(FocusStatus.ENDED_UNRECORDED, model.uiState.value.status)
  }

  @Test
  fun `registrar e encerrar uma interrupcao grava os minutos que passaram`() = runTest {
    stored.value = session25(itemId = "t1", title = "Relatorio")
    alive = false
    val model = model()
    watch(model)
    at(12 * 60 + 40)

    model.registerAndClose()
    runCurrent()

    val recorded = focusEvents().single()
    assertEquals(12.0, recorded.quantity!!, 0.0)
    assertEquals("stopped", recorded.metadata["outcome"])
    assertEquals("t1", recorded.metadata["item_id"])
    assertNull(stored.value)
    assertEquals(1, alarmCancels)
    assertEquals(FocusStatus.IDLE, model.uiState.value.status)
  }

  @Test
  fun `registrar e encerrar um foco terminado grava o planejado`() = runTest {
    stored.value = session25()
    alive = false
    val model = model()
    watch(model)
    at(40 * 60)

    model.registerAndClose()
    runCurrent()

    val recorded = focusEvents().single()
    assertEquals(25.0, recorded.quantity!!, 0.0)
    assertEquals("completed", recorded.metadata["outcome"])
    assertNull(stored.value)
    assertEquals(1, alarmCancels)
  }

  @Test
  fun `registrar e encerrar duas vezes grava uma vez so`() = runTest {
    stored.value = session25()
    alive = false
    val model = model()
    watch(model)
    at(40 * 60)

    model.registerAndClose()
    model.registerAndClose()
    runCurrent()
    model.registerAndClose()
    runCurrent()

    assertEquals(1, focusEvents().size)
    assertNull(model.notice.value)
  }

  @Test
  fun `registrar e encerrar com menos de 1 minuto limpa sem evento e avisa`() = runTest {
    stored.value = session25()
    alive = false
    val model = model()
    watch(model)
    at(30)

    model.registerAndClose()
    runCurrent()

    assertTrue(focusEvents().isEmpty())
    assertNull(stored.value)
    assertEquals(1, alarmCancels)
    assertEquals("Menos de 1 minuto não conta.", model.notice.value)
  }

  @Test
  fun `descartar limpa a sessao sem evento e cancela o alarme`() = runTest {
    stored.value = session25()
    alive = false
    val model = model()
    watch(model)
    at(40 * 60)

    model.discard()
    runCurrent()

    assertTrue(focusEvents().isEmpty())
    assertNull(stored.value)
    assertEquals(1, alarmCancels)
    assertEquals(FocusStatus.IDLE, model.uiState.value.status)
  }

  @Test
  fun `o aviso some quando a tela o consome`() = runTest {
    stored.value = session25()
    val model = model()
    watch(model)
    at(10)
    model.stop()
    runCurrent()

    model.dismissNotice()

    assertNull(model.notice.value)
  }

  @Test
  fun `o resumo de hoje conta as sessoes confirmadas do dia`() = runTest {
    val model = model()
    watch(model)
    model.start(25, null)
    runCurrent()
    at(25 * 60)
    recorder.finish(FocusOutcome.COMPLETED)
    runCurrent()

    assertEquals(1, model.uiState.value.summary.sessions)
    assertEquals(25, model.uiState.value.summary.minutes)
  }

  @Test
  fun `as tarefas abertas aparecem para escolher e as arquivadas nao`() = runTest {
    items.save(task("t1"))
    items.save(task("t2"))
    items.save(task("t3"))
    items.archive("t3")
    val model = model()
    watch(model)

    assertEquals(setOf("t1", "t2"), model.uiState.value.tasks.map { it.id }.toSet())
  }

  @Test
  fun `a lista de tarefas para escolher tem no maximo 10`() = runTest {
    (1..12).forEach { items.save(task("t$it")) }
    val model = model()
    watch(model)

    assertEquals(10, model.uiState.value.tasks.size)
  }

  private class MutableClock(var now: Instant) : Clock() {
    override fun getZone(): ZoneId = APP_ZONE

    override fun withZone(zone: ZoneId): Clock = this

    override fun instant(): Instant = now
  }
}
