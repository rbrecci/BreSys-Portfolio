package com.saker.bresys.core.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class FormattingTest {

  @Test
  fun `inteiro fica sem casa decimal`() {
    assertEquals("250", formatQuantity(250.0))
  }

  @Test
  fun `uma casa decimal fica sem zero a direita`() {
    assertEquals("7,5", formatQuantity(7.5))
  }

  @Test
  fun `duas casas decimais preservam os minutos de sono`() {
    assertEquals("7,25", formatQuantity(7.25))
  }

  @Test
  fun `fracao menor que um usa virgula decimal`() {
    assertEquals("0,1", formatQuantity(0.1))
  }

  @Test
  fun `mais de duas casas decimais arredondam para duas`() {
    assertEquals("333,33", formatQuantity(333.3333))
  }
}
