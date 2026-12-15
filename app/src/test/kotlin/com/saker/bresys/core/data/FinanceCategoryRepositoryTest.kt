package com.saker.bresys.core.data

import java.io.IOException
import java.time.Clock
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class FinanceCategoryRepositoryTest {
  private val now = Instant.parse("2026-10-15T12:00:00Z")
  private val categoryA = FinanceCategory("a", "mercado", "Mercado", true)
  private val categoryB = FinanceCategory("b", "transferencia", "Transferência", false)
  private val transaction = FinanceTransaction("t", "account", now, -1200, "Compra", "Loja", null, "Food", false)
  private val queue = FakeSyncQueueDao()
  private val choices = CategoryChoiceDao(queue)
  private var snapshot: FinanceRepositoryState = FinanceRepositoryState.Cached(
    FinanceDashboard(emptyList(), listOf(transaction), listOf(categoryA, categoryB), emptyList(), null), now,
  )
  private var transactions = 0
  private var insideTransaction = false
  private val repository = RoomFinanceCategoryRepository(choices, queue, Clock.fixed(now, APP_ZONE),
    { snapshot }, { block ->
      transactions++
      val oldRows = queue.rows.toList()
      val oldChoices = choices.rows.value.toMap()
      insideTransaction = true
      try { block() } catch (failure: Throwable) {
        queue.rows.clear()
        queue.rows.addAll(oldRows)
        choices.rows.value = oldChoices
        throw failure
      } finally { insideTransaction = false }
    })

  @Test
  fun `salva comando restrito com id gerado e escolha no mesmo bloco transacional`() = runTest {
    queue.beforeWrite = { assertTrue(insideTransaction) }
    choices.beforeWrite = { assertTrue(insideTransaction) }
    repository.save("t", "a")

    val command = queue.rows.single()
    val choice = choices.rows.value.getValue("t")
    assertEquals(1, transactions)
    assertEquals("transactions", command.entity)
    assertEquals("t", command.entityId)
    assertEquals("UPDATE", command.operation)
    assertEquals("PENDING", command.state)
    assertEquals(0, command.attempts)
    assertNull(command.lastError)
    assertEquals(now, command.queuedAt)
    assertTrue(command.id > 0)
    assertEquals(Json.parseToJsonElement("""{"category_id":"a","category_source":"manual","essential":true}"""),
      Json.parseToJsonElement(command.payload))
    assertEquals(TransactionCategoryOverrideEntity("t", "a", "mercado", "Mercado", true, command.id, now), choice)
  }

  @Test
  @OptIn(ExperimentalCoroutinesApi::class)
  fun `observacao acompanha fila atual sem duplicar estado na escolha`() = runTest {
    repository.save("t", "a")
    val received = mutableListOf<List<TransactionCategoryOverrideWithSync>>()
    backgroundScope.launch { repository.observe().collect { received += it } }
    runCurrent()
    val choice = choices.rows.value.getValue("t")
    assertEquals("PENDING", received.last().single().queueState)
    queue.markFailed(choice.queueEntryId, "offline")
    runCurrent()
    assertEquals("PENDING", received.last().single().queueState)
    assertEquals("offline", received.last().single().lastError)
    queue.markConflict(choice.queueEntryId, "recusada")
    runCurrent()
    assertEquals("CONFLICT", received.last().single().queueState)
    assertEquals("recusada", received.last().single().lastError)
    queue.markSynced(listOf(choice.queueEntryId))
    runCurrent()
    assertEquals("SYNCED", received.last().single().queueState)
    assertNull(received.last().single().lastError)
    assertEquals(choice, choices.rows.value["t"])
  }

  @Test
  fun `categoria ausente nao altera escolha nem fila`() = runTest {
    val failure = failure { repository.save("t", "missing") }
    assertNotNull(failure)
    assertTrue(choices.rows.value.isEmpty())
    assertTrue(queue.rows.isEmpty())
  }

  @Test
  fun `transacao ausente nao grava`() = runTest {
    assertNotNull(failure { repository.save("missing", "a") })
    assertTrue(choices.rows.value.isEmpty())
    assertTrue(queue.rows.isEmpty())
  }

  @Test
  fun `transacao bancaria pendente nao grava`() = runTest {
    val cached = snapshot as FinanceRepositoryState.Cached
    snapshot = cached.copy(dashboard = cached.dashboard.copy(transactions = listOf(transaction.copy(pending = true))))
    assertNotNull(failure { repository.save("t", "a") })
    assertTrue(choices.rows.value.isEmpty())
    assertTrue(queue.rows.isEmpty())
  }

  @Test
  fun `sem snapshot e sem catalogo nao grava`() = runTest {
    val cached = snapshot as FinanceRepositoryState.Cached
    snapshot = FinanceRepositoryState.Empty
    assertNotNull(failure { repository.save("t", "a") })
    snapshot = cached.copy(dashboard = cached.dashboard.copy(categories = emptyList()))
    assertNotNull(failure { repository.save("t", "a") })
    assertTrue(queue.rows.isEmpty())
  }

  @Test
  fun `mesma categoria pendente ou enviada e no-op e conserva ponteiro e horario`() = runTest {
    repository.save("t", "a")
    val saved = choices.rows.value.getValue("t")
    val pending = queue.rows.toList()
    repository.save("t", "a")
    assertEquals(pending, queue.rows)
    queue.markSynced(listOf(saved.queueEntryId))
    val synced = queue.rows.toList()
    repository.save("t", "a")
    assertEquals(synced, queue.rows)
    assertEquals(saved, choices.rows.value["t"])
  }

  @Test
  fun `mesma categoria recusada nao tenta implicitamente`() = runTest {
    repository.save("t", "a")
    queue.markConflict(choices.rows.value.getValue("t").queueEntryId, "recusada")
    val before = queue.rows.toList()
    repository.save("t", "a")
    assertEquals(before, queue.rows)
    assertEquals("CONFLICT", repository.observe().first().single().queueState)
  }

  @Test
  fun `B substitui somente UPDATE de t e aceite de A nao confirma B`() = runTest {
    repository.save("t", "a")
    val oldId = choices.rows.value.getValue("t").queueEntryId
    val protected = listOf(
      queue.insert(categoryCommand("events", "t")), queue.insert(categoryCommand("reminders", "t")),
      queue.insert(categoryCommand("reminder_logs", "t")), queue.insert(categoryCommand("transactions", "other")),
      queue.insert(categoryCommand("transactions", "t").copy(operation = "INSERT")),
      queue.insert(categoryCommand("transactions", "t").copy(operation = "DELETE")),
    )
    val protectedRows = queue.rows.filter { it.id in protected }
    repository.save("t", "b")
    val choice = choices.rows.value.getValue("t")
    assertNotEquals(oldId, choice.queueEntryId)
    assertEquals("b", choice.categoryId)
    assertFalse(choice.essential)
    assertFalse(queue.rows.any { it.id == oldId })
    assertEquals(protectedRows, queue.rows.filter { it.id in protected })
    queue.markSynced(listOf(oldId))
    assertEquals("PENDING", repository.observe().first().single().queueState)
  }

  @Test
  fun `falha de insert propaga e rollback conserva A e seu comando`() = runTest {
    repository.save("t", "a")
    val oldRows = queue.rows.toList()
    val oldChoices = choices.rows.value.toMap()
    queue.failInsert = true
    assertTrue(failure { repository.save("t", "b") } is IOException)
    assertEquals(oldRows, queue.rows)
    assertEquals(oldChoices, choices.rows.value)
  }

  @Test
  fun `falha de override desfaz comando novo e restaura A`() = runTest {
    repository.save("t", "a")
    val oldRows = queue.rows.toList()
    val oldChoices = choices.rows.value.toMap()
    choices.failWrite = true
    assertTrue(failure { repository.save("t", "b") } is IOException)
    assertEquals(oldRows, queue.rows)
    assertEquals(oldChoices, choices.rows.value)
  }

  @Test
  fun `retry altera somente conflito apontado conservando tentativas e escolha`() = runTest {
    repository.save("t", "a")
    val choice = choices.rows.value.getValue("t")
    queue.markConflict(choice.queueEntryId, "recusada")
    val other = queue.insert(categoryCommand("transactions", "other").copy(state = "CONFLICT", lastError = "outro"))
    val protected = queue.rows.single { it.id == other }
    repository.retry("t")
    val current = queue.rows.single { it.id == choice.queueEntryId }
    assertEquals("PENDING", current.state)
    assertNull(current.lastError)
    assertEquals(1, current.attempts)
    assertEquals(choice, choices.rows.value["t"])
    assertEquals(protected, queue.rows.single { it.id == other })
    assertEquals(2, queue.rows.size)
    assertEquals(2, transactions)
  }

  @Test
  fun `retry nao ressuscita versao antiga nem altera enviada ou pendente`() = runTest {
    repository.save("t", "a")
    val old = choices.rows.value.getValue("t").queueEntryId
    queue.markConflict(old, "velha")
    repository.save("t", "b")
    val current = choices.rows.value.getValue("t").queueEntryId
    val before = queue.rows.toList()
    repository.retry("t")
    assertEquals(before, queue.rows)
    queue.markSynced(listOf(current))
    val synced = queue.rows.toList()
    repository.retry("t")
    assertEquals(synced, queue.rows)
    assertFalse(queue.rows.any { it.id == old })
  }

  @Test
  fun `ponteiro sem entrada e visivel como integridade invalida e retry nao cria comando`() = runTest {
    repository.save("t", "a")
    queue.rows.clear()
    val row = repository.observe().first().single()
    assertEquals(TransactionCategoryOverrideState.INVALID_INTEGRITY, row.readState())
    assertNotNull(failure { repository.retry("t") })
    assertTrue(queue.rows.isEmpty())
  }

  private suspend fun failure(block: suspend () -> Unit): Throwable? =
    try { block(); null } catch (cancelled: CancellationException) { throw cancelled } catch (error: Exception) { error }

  private fun categoryCommand(entity: String, entityId: String) = SyncEntryEntity(
    entity = entity, entityId = entityId, operation = "UPDATE", payload = "{}", state = "PENDING",
    attempts = 0, lastError = null, queuedAt = now,
  )
}

internal class CategoryChoiceDao(private val queue: FakeSyncQueueDao) : TransactionCategoryOverrideDao {
  val rows = MutableStateFlow<Map<String, TransactionCategoryOverrideEntity>>(emptyMap())
  var failWrite = false
  var beforeWrite: () -> Unit = {}
  override suspend fun upsert(entity: TransactionCategoryOverrideEntity) {
    beforeWrite()
    if (failWrite) throw IOException("falha de override")
    rows.value = rows.value + (entity.transactionId to entity)
  }
  override suspend fun byId(transactionId: String): TransactionCategoryOverrideEntity? = rows.value[transactionId]
  override fun observeAll(): Flow<List<TransactionCategoryOverrideWithSync>> = combine(rows, queue.revision) { entries, _ ->
    entries.values.map { choice ->
      val command = queue.rows.singleOrNull { it.id == choice.queueEntryId }
      TransactionCategoryOverrideWithSync(choice, command?.state, command?.lastError)
    }
  }
}
