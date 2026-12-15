package com.saker.bresys.feature.today

import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.focus.FocusDaySummary
import com.saker.bresys.core.focus.FocusSession
import com.saker.bresys.feature.FakeEventRepository
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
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
class TodayFocusViewModelTest {

  private var now = Instant.parse("2026-10-21T15:00:00Z")
  private val clock = object : Clock() {
    override fun getZone(): ZoneId = APP_ZONE
    override fun withZone(zone: ZoneId): Clock = Clock.fixed(now, zone)
    override fun instant(): Instant = now
  }
  private val events = FakeEventRepository()
  private val sessions = MutableStateFlow<FocusSession?>(null)

  @Before
  fun setUp() {
    Dispatchers.setMain(StandardTestDispatcher())
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  private fun model() = TodayFocusViewModel(events, sessions, clock, APP_ZONE)

  private fun event(
    id: String,
    at: Instant = now,
    type: EventType = EventType.FOCUS,
    status: EventStatus = EventStatus.CONFIRMED,
    minutes: Double = 25.0,
  ) = Event(
    id = id,
    occurredAt = at,
    type = type,
    source = EventSource.MANUAL,
    status = status,
    quantity = minutes,
    unit = "min",
  )

  @Test
  fun summaryCountsOnlyConfirmedFocusSessionsOnTheLocalDay() = runTest {
    events.record(event("completed"))
    events.record(event("stopped", minutes = 12.0))
    events.record(event("pending", status = EventStatus.PENDING))
    events.record(event("dismissed", status = EventStatus.DISMISSED))
    events.record(event("water", type = EventType.WATER))
    events.record(event("yesterday", at = Instant.parse("2026-10-21T02:59:59Z")))
    events.record(event("tomorrow", at = Instant.parse("2026-10-22T03:00:00Z")))
    val model = model()
    backgroundScope.launch { model.uiState.collect {} }
    runCurrent()

    assertEquals(LocalDate.parse("2026-10-21"), model.uiState.value.date)
    assertEquals(FocusDaySummary(sessions = 2, minutes = 37), model.uiState.value.summary)
    assertNull(model.uiState.value.session)
  }

  @Test
  fun sessionAppearsAndClearsWithoutChangingTheRecordedSummary() = runTest {
    val model = model()
    backgroundScope.launch { model.uiState.collect {} }
    runCurrent()
    val session = FocusSession(startedAt = now, plannedMinutes = 25, title = "Estudar")

    sessions.value = session
    runCurrent()

    assertEquals(session, model.uiState.value.session)
    assertEquals(now.plusSeconds(25 * 60), model.uiState.value.session!!.endsAt)
    assertEquals(FocusDaySummary(sessions = 0, minutes = 0), model.uiState.value.summary)

    events.record(event("finished"))
    sessions.value = null
    runCurrent()

    assertNull(model.uiState.value.session)
    assertEquals(FocusDaySummary(sessions = 1, minutes = 25), model.uiState.value.summary)
  }

  @Test
  fun newSubscriptionAfterMidnightReadsTheNewDay() = runTest {
    events.record(event("today"))
    events.record(event("next-day", at = Instant.parse("2026-10-22T03:00:00Z"), minutes = 15.0))
    val model = model()
    val first = backgroundScope.launch { model.uiState.collect {} }
    runCurrent()
    assertEquals(FocusDaySummary(sessions = 1, minutes = 25), model.uiState.value.summary)

    first.cancel()
    runCurrent()
    advanceTimeBy(5_001)
    runCurrent()
    now = Instant.parse("2026-10-22T03:01:00Z")
    backgroundScope.launch { model.uiState.collect {} }
    runCurrent()

    assertEquals(LocalDate.parse("2026-10-22"), model.uiState.value.date)
    assertEquals(FocusDaySummary(sessions = 1, minutes = 15), model.uiState.value.summary)
  }
}
