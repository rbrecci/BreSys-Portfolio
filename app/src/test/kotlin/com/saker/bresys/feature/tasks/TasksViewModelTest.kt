package com.saker.bresys.feature.tasks

import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.data.EventRepository
import com.saker.bresys.core.data.Item
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.items.POSTPONED_KEY
import com.saker.bresys.core.items.TASK_KIND
import com.saker.bresys.core.items.TaskActions
import com.saker.bresys.feature.FakeEventRepository
import com.saker.bresys.feature.FakeItemRepository
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TasksViewModelTest {

  // 12:00 em Sao Paulo, quarta 2026-10-21.
  private val now = Instant.parse("2026-10-21T15:00:00Z")
  private val clock = Clock.fixed(now, APP_ZONE)
  private val fakeEvents = FakeEventRepository()
  private val items = FakeItemRepository(now = now)

  private var recordCalls = 0
  private var gate: CompletableDeferred<Unit>? = null
  private val events: EventRepository =
    object : EventRepository by fakeEvents {
      override suspend fun record(event: Event): String {
        recordCalls += 1
        gate?.await()
        return fakeEvents.record(event)
      }
    }

  private val viewModel = { TasksViewModel(TaskActions(events, items, clock, APP_ZONE), items, clock, APP_ZONE) }

  @Before
  fun setUp() {
    Dispatchers.setMain(StandardTestDispatcher())
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  private fun task(id: String = "t1", due: String? = null) =
    Item(id = id, kind = TASK_KIND, title = "Tarefa $id", dueOn = due?.let(LocalDate::parse))

  private suspend fun stored(item: Item): Item {
    items.save(item)
    return item
  }

  private fun TestScope.watch(model: TasksViewModel) {
    backgroundScope.launch { model.uiState.collect {} }
    runCurrent()
  }

  private fun doneEvents() = fakeEvents.events.value.filter { it.type == EventType.TASK_DONE }

  @Test
  fun blankQuickAddSavesNothing() = runTest {
    val model = viewModel()
    model.quickAdd("   ")
    runCurrent()

    assertTrue(items.items.value.isEmpty())
  }

  @Test
  fun quickAddLandsInTheInbox() = runTest {
    val model = viewModel()
    watch(model)
    model.quickAdd("Comprar pilha")
    runCurrent()

    assertEquals(listOf("Comprar pilha"), model.uiState.value.board.inbox.map { it.title })
  }

  @Test
  fun doubleTapOnCompleteRunsTheActionOnce() = runTest {
    val item = stored(task(due = "2026-10-20"))
    val model = viewModel()
    watch(model)

    model.complete(item)
    model.complete(item)
    runCurrent()

    assertEquals(1, recordCalls)
    assertEquals(1, doneEvents().size)
    assertNotNull(items.byId("t1")!!.archivedAt)
  }

  @Test
  fun theTaskIsBusyOnlyWhileTheActionRuns() = runTest {
    val item = stored(task())
    val model = viewModel()
    watch(model)
    val open = CompletableDeferred<Unit>()
    gate = open

    model.complete(item)
    model.complete(item)
    runCurrent()
    assertEquals(setOf("t1"), model.uiState.value.busy)
    assertEquals(1, recordCalls)

    open.complete(Unit)
    runCurrent()
    assertTrue(model.uiState.value.busy.isEmpty())
  }

  @Test
  fun completingAnnouncesTheReceiptAndUndoBringsTheTaskBack() = runTest {
    val item = stored(task(due = "2026-10-20"))
    val model = viewModel()
    watch(model)

    model.complete(item)
    runCurrent()
    val notice = model.notice.value!!
    assertEquals("Tarefa t1", notice.title)
    assertTrue(model.uiState.value.board.overdue.isEmpty())

    model.undo(notice.receipt)
    runCurrent()

    assertNull(model.notice.value)
    assertEquals(item, items.byId("t1"))
    assertEquals(EventStatus.DISMISSED, fakeEvents.byId(notice.receipt.eventId)!!.status)
    assertEquals(listOf("t1"), model.uiState.value.board.overdue.map { it.id })
  }

  @Test
  fun theUndoWindowClosesAfterSixSecondsAndTheTaskStaysDone() = runTest {
    val item = stored(task())
    val model = viewModel()
    watch(model)

    model.complete(item)
    runCurrent()
    val receipt = model.notice.value!!.receipt
    advanceTimeBy(5_900)
    assertNotNull(model.notice.value)
    advanceTimeBy(200)

    assertNull(model.notice.value)
    assertEquals(EventStatus.CONFIRMED, fakeEvents.byId(receipt.eventId)!!.status)
    assertNotNull(items.byId("t1")!!.archivedAt)
  }

  @Test
  fun aNewCompletionReplacesTheNoticeAndRestartsTheWindow() = runTest {
    val first = stored(task("t1"))
    val second = stored(task("t2"))
    val model = viewModel()
    watch(model)

    model.complete(first)
    runCurrent()
    advanceTimeBy(4_000)
    model.complete(second)
    runCurrent()
    advanceTimeBy(4_000)

    assertEquals("Tarefa t2", model.notice.value!!.title)
  }

  @Test
  fun postponeMovesTheDateOnceEvenWithADoubleTap() = runTest {
    val item = stored(task(due = "2026-10-25"))
    val model = viewModel()
    watch(model)

    model.postpone(item)
    model.postpone(item)
    runCurrent()

    val moved = items.byId("t1")!!
    assertEquals(LocalDate.parse("2026-10-26"), moved.dueOn)
    assertEquals("1", moved.data[POSTPONED_KEY])
  }

  @Test
  fun givingUpArchivesWithoutRecordingAnEvent() = runTest {
    val item = stored(task(due = "2026-10-20"))
    val model = viewModel()
    watch(model)

    model.giveUp(item)
    runCurrent()

    assertNotNull(items.byId("t1")!!.archivedAt)
    assertTrue(doneEvents().isEmpty())
    assertNull(model.notice.value)
  }
}
