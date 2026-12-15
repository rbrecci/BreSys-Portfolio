package com.saker.bresys.core.data

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test

class TransactionCategoryOverrideTest {
  private val choice = TransactionCategoryOverrideEntity(
    transactionId = "a3a7ec6b-158c-4729-83e1-069ce65559f8",
    categoryId = "817bb1ae-ae3b-46b7-aaf4-7a2cb79d548c",
    categorySlug = "mercado",
    categoryName = "Mercado",
    essential = true,
    queueEntryId = 42,
    updatedAt = Instant.parse("2026-10-15T12:00:00Z"),
  )

  @Test
  fun `PENDING continua pendente sem erro`() {
    val row = TransactionCategoryOverrideWithSync(choice, "PENDING", null)

    assertEquals(TransactionCategoryOverrideState.PENDING, row.readState())
  }

  @Test
  fun `falha de rede com PENDING nao vira conflito`() {
    val row = TransactionCategoryOverrideWithSync(choice, "PENDING", "sem rede")

    assertEquals(TransactionCategoryOverrideState.PENDING, row.readState())
    assertEquals("sem rede", row.lastError)
  }

  @Test
  fun `SYNCED com erro nulo significa escolha enviada`() {
    val row = TransactionCategoryOverrideWithSync(choice, "SYNCED", null)

    assertEquals(TransactionCategoryOverrideState.SYNCED, row.readState())
  }

  @Test
  fun `CONFLICT significa recusa e preserva o motivo da fila`() {
    val row = TransactionCategoryOverrideWithSync(choice, "CONFLICT", "HTTP 403: 42501")

    assertEquals(TransactionCategoryOverrideState.CONFLICT, row.readState())
    assertEquals("HTTP 403: 42501", row.lastError)
  }

  @Test
  fun `vinculo ausente e integridade invalida mesmo sem erro`() {
    val row = TransactionCategoryOverrideWithSync(choice, null, null)

    assertEquals(TransactionCategoryOverrideState.INVALID_INTEGRITY, row.readState())
  }
}
