package com.saker.bresys.core.notify

import org.junit.Assert.assertEquals
import org.junit.Test

class EscalationTest {

  @Test
  fun `sem ignorado a notificacao segue no canal base`() {
    assertEquals(EscalationLevel.NONE, escalationLevel(0))
  }

  @Test
  fun `um ignorado vai para o canal insistente`() {
    assertEquals(EscalationLevel.LOUD, escalationLevel(1))
  }

  @Test
  fun `dois ignorados vao para o canal urgente`() {
    assertEquals(EscalationLevel.URGENT, escalationLevel(2))
  }

  @Test
  fun `cinco ignorados continuam no urgente`() {
    assertEquals(EscalationLevel.URGENT, escalationLevel(5))
  }

  @Test
  fun `o padrao urgente repete o padrao tres vezes com uma pausa entre as repeticoes`() {
    val base = listOf(0L, 180L, 120L, 180L)

    assertEquals(
      listOf(0L, 180L, 120L, 180L, 600L, 180L, 120L, 180L, 600L, 180L, 120L, 180L),
      NotificationChannels.urgentPatternOf(base),
    )
  }

  @Test
  fun `o padrao urgente de um toque so repete o toque`() {
    assertEquals(
      listOf(0L, 500L, 600L, 500L, 600L, 500L),
      NotificationChannels.urgentPatternOf(listOf(0L, 500L)),
    )
  }
}
