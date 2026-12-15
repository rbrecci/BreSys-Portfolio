package com.saker.bresys.feature.today

import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.data.Item
import com.saker.bresys.core.items.POSTPONED_KEY
import com.saker.bresys.core.items.TASK_KIND
import com.saker.bresys.core.items.TaskActions
import com.saker.bresys.feature.FakeEventRepository
import com.saker.bresys.feature.FakeItemRepository
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TodayTasksViewModelTest {

  // 12:00 em Sao Paulo, quarta 2026-10-21.
  private val now = Instant.parse("2026-10-21T15:00:00Z")
  private val clock = Clock.fixed(now, APP_ZONE)
  private val events = FakeEventRepository()
  private val items = FakeItemRepository(now = now)

  @Before
  fun setUp() {
    Dispatchers.setMain(StandardTestDispatcher())
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  private fun model() = TodayTasksViewModel(TaskActions(events, items, clock, APP_ZONE), items, clock, APP_ZONE)

  private fun task(id: String, due: String? = null, data: Map<String, String> = emptyMap()) =
    Item(id = id, kind = TASK_KIND, title = "Tarefa $id", data = data, dueOn = due?.let(LocalDate::parse))

  private fun TestScope.watch(model: TodayTasksViewModel) {
    backgroundScope.launch { model.uiState.collect {} }
    runCurrent()
  }

  @Test
  fun showsFiveOverdueAndDueTasksAndCountsTheRest() = runTest {
    listOf("a" to "2026-10-19", "b" to "2026-10-20", "c" to "2026-10-21", "d" to "2026-10-21", "e" to "2026-10-21", "f" to "2026-10-21", "g" to "2026-10-21")
      .forEach { (id, due) -> items.save(task(id, due)) }
    val model = model()
    watch(model)

    val state = model.uiState.value
    assertEquals(5, state.shown.size)
    assertEquals(listOf("a", "b"), state.shown.take(2).map { it.id })
    assertEquals(2, state.extra)
  }

  @Test
  fun upcomingTasksDoNotAppearInTheCard() = runTest {
    items.save(task("future", "2026-10-22"))
    val model = model()
    watch(model)

    assertTrue(model.uiState.value.shown.isEmpty())
    assertEquals(0, model.uiState.value.extra)
  }

  @Test
  fun inboxAndZombiesAreCountedAndAZombieDueTodayIsNotListed() = runTest {
    items.save(task("inbox-1"))
    items.save(task("inbox-2"))
    items.save(task("zombie", "2026-10-21", mapOf(POSTPONED_KEY to "3")))
    items.save(task("normal", "2026-10-21"))
    val model = model()
    watch(model)

    val state = model.uiState.value
    assertEquals(listOf("normal"), state.shown.map { it.id })
    assertEquals(2, state.inbox)
    assertEquals(1, state.zombies)
  }

  @Test
  fun doubleTapOnCompleteRecordsOneEvent() = runTest {
    val item = task("t1", "2026-10-21")
    items.save(item)
    val model = model()
    watch(model)

    model.complete(item)
    model.complete(item)
    runCurrent()

    assertEquals(1, events.events.value.size)
    assertNotNull(items.byId("t1")!!.archivedAt)
    assertTrue(model.uiState.value.shown.isEmpty())
  }
}
