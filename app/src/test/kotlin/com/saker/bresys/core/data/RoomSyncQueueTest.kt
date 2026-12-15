package com.saker.bresys.core.data

import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Duble do DAO. Ele repete o filtro e o efeito de cada `@Query` de verdade, inclusive o
 * estado que cada marcacao grava: fake mais permissivo que o SQL ja escondeu defeito
 * neste projeto, e aqui o ponto do teste e justamente qual estado a entrada assume.
 */
internal class FakeSyncQueueDao : SyncQueueDao {
  val rows = mutableListOf<SyncEntryEntity>()
  val synced = mutableListOf<Long>()
  val revision = MutableStateFlow(0)
  private var nextId = 1L
  var failInsert = false
  var beforeWrite: () -> Unit = {}

  override suspend fun insert(entity: SyncEntryEntity): Long {
    beforeWrite()
    if (failInsert) throw java.io.IOException("falha de insert")
    val id = nextId++
    rows += entity.copy(id = id)
    revision.value++
    return id
  }

  override suspend fun pending(limit: Int): List<SyncEntryEntity> =
    rows.filter { it.state == SyncState.PENDING.name }.sortedWith(compareBy({ it.queuedAt }, { it.id })).take(limit)

  override suspend fun forIdentity(entity: String, entityId: String): List<SyncEntryEntity> =
    rows.filter { it.entity == entity && it.entityId == entityId }.sortedBy { it.id }

  override suspend fun markSuperseded(ids: List<Long>, reason: String) {
    val eligible = rows.filter {
      it.id in ids && it.state in listOf("PENDING", "CONFLICT") && it.operation in listOf("INSERT", "UPDATE")
    }.map { it.id }
    replaceAll(eligible) { it.copy(state = "SUPERSEDED", lastError = reason) }
  }

  override suspend fun markSynced(ids: List<Long>) {
    synced += ids
    replaceAll(ids) { it.copy(state = SyncState.SYNCED.name, lastError = null) }
  }

  override suspend fun markFailed(id: Long, error: String) {
    replaceAll(listOf(id)) { it.copy(attempts = it.attempts + 1, lastError = error) }
  }

  override suspend fun markConflict(id: Long, error: String) {
    replaceAll(listOf(id)) {
      it.copy(state = SyncState.CONFLICT.name, attempts = it.attempts + 1, lastError = error)
    }
  }

  override suspend fun requeueConflicts(): Int {
    val ids = rows.filter { it.state == SyncState.CONFLICT.name }.map { it.id }
    replaceAll(ids) { it.copy(state = SyncState.PENDING.name, lastError = null) }
    return ids.size
  }

  override suspend fun deleteTransactionCategoryUpdates(transactionId: String) {
    beforeWrite()
    rows.removeAll { it.entity == "transactions" && it.entityId == transactionId && it.operation == "UPDATE" }
    revision.value++
  }

  override suspend fun retryTransactionCategoryUpdate(id: Long): Int {
    beforeWrite()
    val ids = rows.filter {
      it.id == id && it.entity == "transactions" && it.operation == "UPDATE" && it.state == "CONFLICT"
    }.map { it.id }
    replaceAll(ids) { it.copy(state = "PENDING", lastError = null) }
    return ids.size
  }

  override fun observePendingCount(): Flow<Int> =
    revision.map { rows.count { row -> row.state == SyncState.PENDING.name } }

  override fun observeConflictCount(): Flow<Int> =
    revision.map { rows.count { row -> row.state == SyncState.CONFLICT.name } }

  private fun replaceAll(ids: List<Long>, transform: (SyncEntryEntity) -> SyncEntryEntity) {
    ids.forEach { id ->
      val index = rows.indexOfFirst { it.id == id }
      if (index >= 0) rows[index] = transform(rows[index])
    }
    revision.value++
  }
}

class RoomSyncQueueTest {
  private val now = Instant.parse("2026-10-05T12:00:00Z")
  private val dao = FakeSyncQueueDao()
  private val queue = RoomSyncQueue(dao, Clock.fixed(now, ZoneOffset.UTC))

  @Test
  fun `descarte financeiro remove so UPDATE da transacao em todos os estados`() = runTest {
    val targetIds = mutableListOf<Long>()
    for (state in listOf("PENDING", "SYNCED", "CONFLICT")) {
      targetIds += dao.insert(categoryRow().copy(state = state))
    }
    val keep = listOf(
      categoryRow().copy(entity = "events"), categoryRow().copy(entity = "reminders"),
      categoryRow().copy(entity = "reminder_logs"), categoryRow().copy(entityId = "other"),
      categoryRow().copy(operation = "INSERT"), categoryRow().copy(operation = "DELETE"),
    )
    keep.forEach { dao.insert(it) }
    val protected = dao.rows.filterNot { it.id in targetIds }

    dao.deleteTransactionCategoryUpdates("t")

    assertEquals(protected, dao.rows)
  }

  @Test
  fun `retry financeiro filtra id entidade operacao e conflito sem limpar tentativas`() = runTest {
    val target = dao.insert(categoryRow().copy(state = "CONFLICT", attempts = 3, lastError = "recusada"))
    val keep = listOf(
      categoryRow().copy(entity = "events", state = "CONFLICT"),
      categoryRow().copy(operation = "INSERT", state = "CONFLICT"),
      categoryRow().copy(operation = "DELETE", state = "CONFLICT"),
      categoryRow().copy(entityId = "other", state = "CONFLICT"),
      categoryRow().copy(state = "PENDING", lastError = "offline"),
      categoryRow().copy(state = "SYNCED"),
    )
    val ids = keep.map { dao.insert(it) }
    val protected = dao.rows.filter { it.id in ids }

    assertEquals(1, dao.retryTransactionCategoryUpdate(target))
    val row = dao.rows.single { it.id == target }
    assertEquals("PENDING", row.state)
    assertEquals(3, row.attempts)
    assertNull(row.lastError)
    assertEquals(now, row.queuedAt)
    assertEquals(protected, dao.rows.filter { it.id in ids })
    assertEquals(0, dao.retryTransactionCategoryUpdate(target))
    assertEquals(0, dao.retryTransactionCategoryUpdate(999L))
    for (row in protected.filter {
      it.entity != "transactions" || it.operation != "UPDATE" || it.state != "CONFLICT"
    }) {
      assertEquals(0, dao.retryTransactionCategoryUpdate(row.id))
    }
    assertEquals(protected, dao.rows.filter { it.id in ids })
  }

  private fun categoryRow() = SyncEntryEntity(entity = "transactions", entityId = "t", operation = "UPDATE",
    payload = "{}", state = "PENDING", attempts = 0, lastError = null, queuedAt = now)

  @Test
  fun `entrada nasce pendente sem tentativa e com o horario do relogio injetado`() = runTest {
    queue.enqueue("events", "evt-1", SyncOperation.INSERT, "{}")

    val entry = queue.pending().single()

    assertEquals("events", entry.entity)
    assertEquals("evt-1", entry.entityId)
    assertEquals(SyncOperation.INSERT, entry.operation)
    assertEquals(SyncState.PENDING, entry.state)
    assertEquals(0, entry.attempts)
    assertEquals(null, entry.lastError)
    assertEquals(now, entry.queuedAt)
  }

  @Test
  fun `marcar sincronizado com lista vazia nao chama o banco`() = runTest {
    queue.markSynced(emptyList())

    assertEquals(emptyList<Long>(), dao.synced)
  }

  @Test
  fun `entrada em conflito guarda o erro e conta a tentativa`() = runTest {
    queue.enqueue("events", "evt-1", SyncOperation.INSERT, "{}")

    queue.markConflict(1L, "400: violates foreign key")

    val row = dao.rows.single()
    assertEquals(SyncState.CONFLICT.name, row.state)
    assertEquals(1, row.attempts)
    assertEquals("400: violates foreign key", row.lastError)
  }

  @Test
  fun `entrada em conflito sai da fila de trabalho e nao volta em pending`() = runTest {
    // Esta e a razao de o estado existir: sem ele, uma linha que o servidor recusa por
    // formato volta em todo ciclo, falha o lote inteiro e trava a fila para sempre.
    queue.enqueue("events", "evt-1", SyncOperation.INSERT, "{}")
    queue.enqueue("events", "evt-2", SyncOperation.INSERT, "{}")

    queue.markConflict(1L, "400: coluna desconhecida")

    val restantes = queue.pending()
    assertEquals(1, restantes.size)
    assertEquals("evt-2", restantes.single().entityId)
  }

  @Test
  fun `falha de envio mantem a entrada pendente, conflito nao`() = runTest {
    queue.enqueue("events", "evt-1", SyncOperation.INSERT, "{}")
    queue.enqueue("events", "evt-2", SyncOperation.INSERT, "{}")

    queue.markFailed(1L, "sem rede")
    queue.markConflict(2L, "400: recusado")

    val pendentes = queue.pending()
    assertEquals(1, pendentes.size)
    assertEquals("evt-1", pendentes.single().entityId)
    assertEquals(1, pendentes.single().attempts)
  }

  @Test
  fun `as contagens separam o que espera do que travou`() = runTest {
    queue.enqueue("events", "evt-1", SyncOperation.INSERT, "{}")
    queue.enqueue("events", "evt-2", SyncOperation.INSERT, "{}")
    queue.enqueue("events", "evt-3", SyncOperation.INSERT, "{}")

    queue.markConflict(2L, "400: recusado")
    queue.markSynced(listOf(3L))

    assertEquals(1, queue.observePendingCount().first())
    assertEquals(1, queue.observeConflictCount().first())
  }

  @Test
  fun `requeue devolve o conflito para pendente e ele volta a contar e a subir`() = runTest {
    queue.enqueue("events", "evt-1", SyncOperation.INSERT, "{}")
    queue.markConflict(1L, "400: uuid invalido")

    val voltaram = queue.requeueConflicts()

    assertEquals(1, voltaram)
    assertEquals(SyncState.PENDING.name, dao.rows.single().state)
    assertEquals("evt-1", queue.pending().single().entityId)
    assertEquals(1, queue.observePendingCount().first())
    assertEquals(0, queue.observeConflictCount().first())
  }

  @Test
  fun `requeue nao mexe em entrada pendente nem em sincronizada`() = runTest {
    queue.enqueue("events", "evt-1", SyncOperation.INSERT, "{}")
    queue.enqueue("events", "evt-2", SyncOperation.INSERT, "{}")
    queue.enqueue("events", "evt-3", SyncOperation.INSERT, "{}")
    queue.markFailed(1L, "sem rede")
    queue.markSynced(listOf(2L))
    queue.markConflict(3L, "400: recusado")
    val antes = dao.rows.take(2)

    queue.requeueConflicts()

    assertEquals(antes, dao.rows.take(2))
    assertEquals(SyncState.SYNCED.name, dao.rows[1].state)
  }

  @Test
  fun `requeue limpa o erro e preserva as tentativas`() = runTest {
    queue.enqueue("events", "evt-1", SyncOperation.INSERT, "{}")
    queue.markFailed(1L, "sem rede")
    queue.markConflict(1L, "400: uuid invalido")

    queue.requeueConflicts()

    val row = dao.rows.single()
    assertNull(row.lastError)
    assertEquals(2, row.attempts)
  }

  @Test
  fun `requeue devolve quantas voltaram e zero quando nao ha conflito`() = runTest {
    queue.enqueue("events", "evt-1", SyncOperation.INSERT, "{}")
    queue.enqueue("events", "evt-2", SyncOperation.INSERT, "{}")
    queue.enqueue("events", "evt-3", SyncOperation.INSERT, "{}")

    assertEquals(0, queue.requeueConflicts())

    queue.markConflict(1L, "400: recusado")
    queue.markConflict(3L, "400: recusado")

    assertEquals(2, queue.requeueConflicts())
    assertEquals(0, queue.requeueConflicts())
  }

  @Test
  fun `depois do requeue pending segue a ordem de queued_at e depois de id`() = runTest {
    // Inseridos fora de ordem de proposito: id 1 e o mais novo, id 2 e 3 empatam no horario.
    val base = SyncEntryEntity(
      entity = "events",
      entityId = "x",
      operation = SyncOperation.INSERT.name,
      payload = "{}",
      state = SyncState.PENDING.name,
      attempts = 0,
      lastError = null,
      queuedAt = now,
    )
    dao.insert(base.copy(entityId = "novo", queuedAt = now.plusSeconds(60)))
    dao.insert(base.copy(entityId = "velho-a", queuedAt = now))
    dao.insert(base.copy(entityId = "velho-b", queuedAt = now))
    queue.markConflict(1L, "400: recusado")
    queue.markConflict(3L, "400: recusado")

    queue.requeueConflicts()

    assertEquals(listOf("velho-a", "velho-b", "novo"), queue.pending().map { it.entityId })
  }

  @Test
  fun `sincronizar limpa o erro que tinha ficado da tentativa anterior`() = runTest {
    queue.enqueue("events", "evt-1", SyncOperation.INSERT, "{}")
    queue.markFailed(1L, "sem rede")

    queue.markSynced(listOf(1L))

    assertNull(dao.rows.single().lastError)
  }
}
