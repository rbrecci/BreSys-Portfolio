package com.saker.bresys.core.notify

import org.junit.Assert.assertEquals
import org.junit.Test

class WidgetProgressTest {

  @Test
  fun `sem meta a barra fica vazia`() {
    assertEquals(0, progressPercent(total = 1000.0, target = null))
  }

  @Test
  fun `total zero fica em zero`() {
    assertEquals(0, progressPercent(total = 0.0, target = 2000.0))
  }

  @Test
  fun `metade da meta e cinquenta por cento`() {
    assertEquals(50, progressPercent(total = 1000.0, target = 2000.0))
  }

  @Test
  fun `passar da meta limita em cem`() {
    assertEquals(100, progressPercent(total = 3500.0, target = 2000.0))
  }

  @Test
  fun `meta zero nao divide por zero`() {
    assertEquals(0, progressPercent(total = 500.0, target = 0.0))
  }

  @Test
  fun `meta negativa conta como sem meta`() {
    assertEquals(0, progressPercent(total = 500.0, target = -100.0))
  }

  @Test
  fun `fracao e truncada para baixo`() {
    assertEquals(33, progressPercent(total = 1.0, target = 3.0))
  }
}
