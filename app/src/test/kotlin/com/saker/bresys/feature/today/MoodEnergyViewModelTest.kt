package com.saker.bresys.feature.today

import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import com.saker.bresys.feature.FakeEventRepository
import java.time.Clock
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MoodEnergyViewModelTest {

  // 12:00 em Sao Paulo, quarta 2026-10-21.
  private val now = Instant.parse("2026-10-21T15:00:00Z")
  private val clock = Clock.fixed(now, APP_ZONE)
  private val events = FakeEventRepository()

  @Before
  fun setUp() {
    Dispatchers.setMain(StandardTestDispatcher())
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  private fun model() = MoodEnergyViewModel(events, clock, APP_ZONE)

  private fun scale(
    id: String,
    type: EventType,
    value: Double,
    minutesAgo: Long = 0,
    status: EventStatus = EventStatus.CONFIRMED,
  ) =
    Event(
      id = id,
      occurredAt = now.minusSeconds(minutesAgo * 60),
      type = type,
      source = EventSource.MANUAL,
      status = status,
      quantity = value,
      unit = "scale5",
    )

  private fun TestScope.watch(model: MoodEnergyViewModel) {
    backgroundScope.launch { model.uiState.collect {} }
    runCurrent()
  }

  @Test
  fun `sem registro hoje nao ha ultimo`() = runTest {
    val model = model()
    watch(model)

    assertNull(model.uiState.value.mood)
    assertNull(model.uiState.value.energy)
  }

  @Test
  fun `o ultimo do dia vence por tipo`() = runTest {
    events.record(scale("m1", EventType.MOOD, 2.0, minutesAgo = 90))
    events.record(scale("m2", EventType.MOOD, 4.0, minutesAgo = 10))
    events.record(scale("e1", EventType.ENERGY, 5.0, minutesAgo = 30))
    val model = model()
    watch(model)

    assertEquals(4, model.uiState.value.mood!!.value)
    assertEquals(now.minusSeconds(600), model.uiState.value.mood!!.at)
    assertEquals(5, model.uiState.value.energy!!.value)
  }

  @Test
  fun `pendente de voz e registro de ontem nao contam`() = runTest {
    events.record(scale("m1", EventType.MOOD, 5.0, status = EventStatus.PENDING))
    events.record(scale("m2", EventType.MOOD, 1.0, minutesAgo = 24 * 60))
    events.record(scale("e1", EventType.ENERGY, 3.0, status = EventStatus.DISMISSED))
    val model = model()
    watch(model)

    assertNull(model.uiState.value.mood)
    assertNull(model.uiState.value.energy)
  }

  @Test
  fun `um toque grava um evento manual confirmado e vira o ultimo`() = runTest {
    val model = model()
    watch(model)

    model.record(EventType.ENERGY, 2)
    runCurrent()

    val saved = events.events.value.single()
    assertEquals(EventType.ENERGY, saved.type)
    assertEquals(EventSource.MANUAL, saved.source)
    assertEquals(EventStatus.CONFIRMED, saved.status)
    assertEquals(2.0, saved.quantity!!, 0.0)
    assertEquals(2, model.uiState.value.energy!!.value)
    assertNull(model.uiState.value.mood)
  }

  @Test
  fun `dois toques seguidos gravam dois eventos`() = runTest {
    val model = model()
    watch(model)

    model.record(EventType.MOOD, 3)
    model.record(EventType.MOOD, 4)
    runCurrent()

    assertEquals(2, events.events.value.size)
  }
}
