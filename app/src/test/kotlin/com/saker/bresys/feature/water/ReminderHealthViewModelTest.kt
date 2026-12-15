package com.saker.bresys.feature.water

import com.saker.bresys.core.data.ReminderLog
import com.saker.bresys.feature.FakeReminderLogRepository
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReminderHealthViewModelTest {

  private val zone = ZoneId.of("America/Sao_Paulo")
  private val now: Instant = Instant.parse("2026-10-05T15:00:00Z")
  private val clock: Clock = Clock.fixed(now, zone)

  private fun slot(
    index: Int,
    minutesAgo: Long,
    firedDelayMinutes: Long? = 0,
    acted: Boolean = false,
  ): ReminderLog {
    val scheduledAt = now.minusSeconds(minutesAgo * 60)
    val firedAt = firedDelayMinutes?.let { scheduledAt.plusSeconds(it * 60) }
    return ReminderLog(
      id = "slot-$index",
      reminderId = "water",
      scheduledAt = scheduledAt,
      firedAt = firedAt,
      actedAt = if (acted && firedAt != null) firedAt.plusSeconds(120) else null,
    )
  }

  @Before
  fun setUp() {
    Dispatchers.setMain(UnconfinedTestDispatcher())
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  @Test
  fun `horario vencido sem disparo acusa alarme morto pelo sistema`() {
    val logs = listOf(slot(1, 180, firedDelayMinutes = null), slot(2, 120, firedDelayMinutes = null), slot(3, 60, acted = true))

    val state = ReminderHealthViewModel.classify(logs, clock)

    val finding = state.findings.single { it.diagnosis == HealthDiagnosis.KILLED_ALARM }
    assertEquals(2, finding.occurrences)
    assertTrue(finding.diagnosis.permissionRelated)
    assertEquals(3, state.slotsDue)
    assertEquals(1, state.fired)
  }

  @Test
  fun `disparo muito depois do agendado acusa Doze atrasando`() {
    val logs = listOf(slot(1, 180, firedDelayMinutes = 45, acted = true), slot(2, 120, firedDelayMinutes = 2, acted = true))

    val state = ReminderHealthViewModel.classify(logs, clock)

    val finding = state.findings.single { it.diagnosis == HealthDiagnosis.DOZE_DELAY }
    assertEquals(1, finding.occurrences)
    assertTrue(finding.detail.contains("45"))
    assertTrue(state.findings.none { it.diagnosis == HealthDiagnosis.KILLED_ALARM })
  }

  @Test
  fun `atraso dentro da folga de alarme inexato nao acusa nada`() {
    val logs = List(4) { index -> slot(index, 300L - index * 60, firedDelayMinutes = 3, acted = true) }

    val state = ReminderHealthViewModel.classify(logs, clock)

    assertTrue(state.findings.isEmpty())
    assertEquals(1f, state.fireRate, 0.001f)
  }

  @Test
  fun `disparo que nunca vira registro acusa horario ruim e nao permissao`() {
    val logs = List(5) { index -> slot(index, 300L - index * 60, firedDelayMinutes = 1) }

    val state = ReminderHealthViewModel.classify(logs, clock)

    val finding = state.findings.single { it.diagnosis == HealthDiagnosis.BAD_TIME }
    assertEquals(5, finding.occurrences)
    assertFalse(finding.diagnosis.permissionRelated)
    assertEquals(0, state.acted)
  }

  @Test
  fun `um unico ignorado nao e horario ruim, e ruido`() {
    val logs = listOf(slot(1, 120, firedDelayMinutes = 1), slot(2, 60, firedDelayMinutes = 1))

    val state = ReminderHealthViewModel.classify(logs, clock)

    assertTrue(state.findings.isEmpty())
  }

  @Test
  fun `slot que ainda nao venceu fica fora da conta`() {
    val logs = listOf(slot(1, 120, firedDelayMinutes = 1, acted = true), slot(2, -30, firedDelayMinutes = null))

    val state = ReminderHealthViewModel.classify(logs, clock)

    assertEquals(1, state.slotsDue)
    assertTrue(state.findings.isEmpty())
  }

  @Test
  fun `taxa de disparo e a razao entre vibrou e venceu`() {
    val logs =
      listOf(
        slot(1, 300, firedDelayMinutes = 1, acted = true),
        slot(2, 240, firedDelayMinutes = null),
        slot(3, 180, firedDelayMinutes = 1, acted = true),
        slot(4, 120, firedDelayMinutes = null),
      )

    val state = ReminderHealthViewModel.classify(logs, clock)

    assertEquals(0.5f, state.fireRate, 0.001f)
    assertTrue(state.hasData)
  }

  @Test
  fun `sem slot vencido nao existe diagnostico`() {
    val state = ReminderHealthViewModel.classify(emptyList(), clock)

    assertFalse(state.hasData)
    assertEquals(0f, state.fireRate, 0.001f)
    assertTrue(state.findings.isEmpty())
  }

  @Test
  fun `o estado da tela vem do repositorio de log`() = runTest {
    val repository =
      FakeReminderLogRepository(listOf(slot(1, 180, firedDelayMinutes = null), slot(2, 120, firedDelayMinutes = null)))
    val viewModel = ReminderHealthViewModel(repository, clock, "water")

    val job = launch { viewModel.uiState.collect {} }
    advanceUntilIdle()

    assertEquals(2, viewModel.uiState.value.slotsDue)
    assertEquals(
      listOf(HealthDiagnosis.KILLED_ALARM),
      viewModel.uiState.value.findings.map { it.diagnosis },
    )
    job.cancel()
  }

  @Test
  fun importedMissedSlotIsExcludedWhileLocalMissedSlotStillReportsKilledAlarm() {
    val imported = slot(1, 180, firedDelayMinutes = null).copy(localAlarmExpected = false)
    val local = slot(2, 120, firedDelayMinutes = null)

    val state = ReminderHealthViewModel.classify(listOf(imported, local), clock)

    assertEquals(1, state.slotsDue)
    assertEquals(0, state.fired)
    assertEquals(0, state.acted)
    assertEquals(1, state.recoveredSlots)
    assertEquals(1, state.findings.single().occurrences)
    assertEquals(HealthDiagnosis.KILLED_ALARM, state.findings.single().diagnosis)
    assertTrue(state.findings.single().detail.contains("1 de 1"))
  }

  @Test
  fun recoveredHistoryIsReportedSeparatelyWithoutDozeBadTimeOrFireRate() {
    val imported = List(4) { index -> slot(index, 300L + index * 60, firedDelayMinutes = 45)
      .copy(localAlarmExpected = false) }

    val state = ReminderHealthViewModel.classify(imported, clock)

    assertEquals(4, state.recoveredSlots)
    assertEquals(0, state.slotsDue)
    assertEquals(0, state.fired)
    assertEquals(0f, state.fireRate, 0.001f)
    assertFalse(state.hasData)
    assertTrue(state.findings.isEmpty())
  }

  @Test
  fun viewModelExposesRecoveredHistoryCountAlongsideLocalHealth() = runTest {
    val repository = FakeReminderLogRepository(listOf(
      slot(1, 180, firedDelayMinutes = null).copy(localAlarmExpected = false),
      slot(2, 120, acted = true),
    ))
    val viewModel = ReminderHealthViewModel(repository, clock, "water")
    val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }
    runCurrent()

    assertEquals(1, viewModel.uiState.value.recoveredSlots)
    assertEquals(1, viewModel.uiState.value.slotsDue)
    assertEquals(1f, viewModel.uiState.value.fireRate, 0.001f)
    assertTrue(viewModel.uiState.value.findings.isEmpty())
    job.cancel()
  }
}
