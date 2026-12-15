package com.saker.bresys.feature.reminders

import java.time.LocalTime
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReminderFormTest {

  private val eightAm = listOf(LocalTime.of(8, 0))

  @Test
  fun `sem horario fixo e sem intervalo o salvar fica desabilitado`() {
    assertFalse(canSaveReminder("Alongar", emptyList(), null))
  }

  @Test
  fun `horario fixo ou intervalo valido habilita o salvar`() {
    assertTrue(canSaveReminder("Alongar", eightAm, null))
    assertTrue(canSaveReminder("Alongar", emptyList(), 60))
  }

  @Test
  fun `intervalo fora da faixa so vale se houver horario fixo`() {
    assertFalse(canSaveReminder("Alongar", emptyList(), 4))
    assertFalse(canSaveReminder("Alongar", emptyList(), 481))
    assertTrue(canSaveReminder("Alongar", eightAm, 4))
  }

  @Test
  fun `nome em branco desabilita o salvar`() {
    assertFalse(canSaveReminder("   ", eightAm, 60))
  }
}
