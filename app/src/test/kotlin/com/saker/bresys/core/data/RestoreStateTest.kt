package com.saker.bresys.core.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

class RestoreStateTest {
  @Test
  fun `base nova fica pendente antes de qualquer registro offline`() {
    val state = initialRestoreState(RestoreBaseContents())

    assertEquals(RestoreStateEntity(phase = RestorePhase.PENDING), state)
    assertEquals(1, state.id)
    assertNull(state.ownerId)
  }

  @Test
  fun `cada tabela de dominio preenchida impede restauracao automatica na migration`() {
    for (contents in listOf(
      RestoreBaseContents(events = 1),
      RestoreBaseContents(reminders = 1),
      RestoreBaseContents(reminderLogs = 1),
      RestoreBaseContents(items = 1),
      RestoreBaseContents(rules = 1),
    )) {
      assertEquals(contents.toString(), RestoreStateEntity(phase = RestorePhase.SKIPPED), initialRestoreState(contents))
    }
  }

  @Test
  fun `somente fila preenchida tambem marca skipped`() {
    assertEquals(
      RestoreStateEntity(phase = RestorePhase.SKIPPED),
      initialRestoreState(RestoreBaseContents(syncQueue = 1)),
    )
  }

  @Test
  fun `somente cache preenchido conserva restauracao pendente`() {
    assertEquals(
      RestoreStateEntity(phase = RestorePhase.PENDING),
      initialRestoreState(RestoreBaseContents(remoteCache = 12)),
    )
  }

  @Test
  fun `falha conserva cursor fase dono e ultimo sucesso inclusive em nova falha`() {
    val started = Instant.parse("2026-10-15T12:00:00Z")
    val previousSuccess = started.minusSeconds(3600)
    val attempt = started.plusSeconds(60)
    val state = RestoreStateEntity(
      ownerId = "owner-1",
      phase = RestorePhase.EVENTS,
      lastId = "event-200",
      startedAt = started,
      lastAttemptAt = started,
      lastSuccessAt = previousSuccess,
    )

    val failed = state.failed(attempt, "Sem conexão")

    assertEquals(
      state.copy(
        phase = RestorePhase.FAILED,
        lastAttemptAt = attempt,
        lastError = "Sem conexão",
        resumePhase = RestorePhase.EVENTS,
        resumeId = "event-200",
      ),
      failed,
    )
    assertEquals(
      failed.copy(lastAttemptAt = attempt.plusSeconds(60), lastError = "Tempo esgotado"),
      failed.failed(attempt.plusSeconds(60), "Tempo esgotado"),
    )
  }
}
