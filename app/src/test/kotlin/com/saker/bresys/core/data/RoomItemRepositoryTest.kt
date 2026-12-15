package com.saker.bresys.core.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

private class FakeItemDao(private val insideTransaction: () -> Boolean) : ItemDao {
  val rows = linkedMapOf<String, ItemEntity>()

  override suspend fun upsert(entity: ItemEntity) {
    check(insideTransaction()) { "Escrita de item fora da transacao" }
    rows[entity.id] = entity
  }

  override suspend fun byId(id: String): ItemEntity? = rows[id]

  override fun observeByKind(kind: String): Flow<List<ItemEntity>> =
    flowOf(rows.values.filter { it.kind == kind && it.archivedAt == null }.sortedBy { it.title })

  override fun observeDated(): Flow<List<ItemEntity>> =
    flowOf(rows.values.filter { it.archivedAt == null && it.dueOn != null }.sortedBy { it.dueOn })

  override suspend fun archive(id: String, archivedAt: Instant, updatedAt: Instant) {
    check(insideTransaction()) { "Escrita de item fora da transacao" }
    rows[id]?.let { rows[id] = it.copy(archivedAt = archivedAt, updatedAt = updatedAt) }
  }

  override suspend fun delete(id: String) {
    check(insideTransaction()) { "Escrita de item fora da transacao" }
    rows.remove(id)
  }
}

class RoomItemRepositoryTest {
  private val now = Instant.parse("2026-10-19T12:00:00Z")
  private val clock = Clock.fixed(now, ZoneOffset.UTC)
  private var inside = false
  private val items = FakeItemDao { inside }
  private val queueDao = FakeSyncQueueDao()
  private val queue = RoomSyncQueue(queueDao, clock)
  private val repository = RoomItemRepository(items, queue, clock, ::inTransaction)

  private suspend fun inTransaction(block: suspend () -> Unit) {
    val oldItems = items.rows.toMap()
    val oldQueue = queueDao.rows.toList()
    inside = true
    try {
      block()
    } catch (error: Throwable) {
      items.rows.clear()
      items.rows.putAll(oldItems)
      queueDao.rows.clear()
      queueDao.rows.addAll(oldQueue)
      throw error
    } finally {
      inside = false
    }
  }

  private fun item(id: String = "item-1") = Item(
    id = id,
    kind = "document",
    title = "Passaporte",
    data = mapOf("number" to "AB123"),
    dueOn = LocalDate.parse("2027-03-01"),
    notifyDaysBefore = 30,
  )

  @Test
  fun `save grava item e fila dentro da mesma transacao`() = runTest {
    queueDao.beforeWrite = { check(inside) { "Enqueue fora da transacao" } }

    val id = repository.save(item())

    assertEquals("item-1", id)
    val saved = items.rows.getValue("item-1")
    assertEquals(now, saved.createdAt)
    assertEquals(now, saved.updatedAt)
    val entry = queueDao.rows.single()
    assertEquals("items", entry.entity)
    assertEquals("item-1", entry.entityId)
    assertEquals("INSERT", entry.operation)
    assertEquals(saved.toSyncPayload(), entry.payload)
    val payload = Json.parseToJsonElement(entry.payload).jsonObject
    assertEquals("2027-03-01", payload["due_on"]?.jsonPrimitive?.content)
    assertEquals("AB123", payload.getValue("data").jsonObject["number"]?.jsonPrimitive?.content)
    assertFalse(payload.containsKey("updated_at"))
  }

  @Test
  fun `save de item existente vira UPDATE e conserva created_at`() = runTest {
    repository.save(item())
    val clockLater = RoomItemRepository(items, queue, Clock.fixed(now.plusSeconds(60), ZoneOffset.UTC), ::inTransaction)

    clockLater.save(item().copy(title = "Passaporte novo"))

    val saved = items.rows.getValue("item-1")
    assertEquals("Passaporte novo", saved.title)
    assertEquals(now, saved.createdAt)
    assertEquals(now.plusSeconds(60), saved.updatedAt)
    assertEquals(listOf("INSERT", "UPDATE"), queueDao.rows.map { it.operation })
  }

  @Test
  fun `observeByKind devolve o created_at gravado`() = runTest {
    repository.save(item())
    val later = RoomItemRepository(items, queue, Clock.fixed(now.plusSeconds(60), ZoneOffset.UTC), ::inTransaction)
    later.save(item().copy(title = "Novo"))

    assertEquals(now, repository.observeByKind("document").first().single().createdAt)
    assertNull(Item(id = "x", kind = "document", title = "T").createdAt)
  }

  @Test
  fun `save com id em branco gera id e enfileira com ele`() = runTest {
    val id = repository.save(item(id = ""))

    assertTrue(id.isNotBlank())
    assertEquals(setOf(id), items.rows.keys)
    assertEquals(id, queueDao.rows.single().entityId)
  }

  @Test
  fun `falha de enqueue desfaz o item novo`() = runTest {
    queue.enqueue("items", "preservado", SyncOperation.INSERT, "{}")
    val oldQueue = queueDao.rows.toList()
    val failure = IOException("Falha de enqueue")
    queueDao.beforeWrite = { throw failure }

    val thrown = runCatching { repository.save(item()) }.exceptionOrNull()

    assertSame(failure, thrown)
    assertTrue("Item nao pode ficar gravado sem a fila", items.rows.isEmpty())
    assertEquals(oldQueue, queueDao.rows)
  }

  @Test
  fun `falha de enqueue desfaz a edicao e conserva a versao antiga`() = runTest {
    repository.save(item())
    val before = items.rows.toMap()
    assertEquals(1, before.size)
    val oldQueue = queueDao.rows.toList()
    queueDao.beforeWrite = { throw IOException("Falha de enqueue") }

    runCatching { repository.save(item().copy(title = "Depois")) }

    assertEquals(before, items.rows)
    assertEquals(oldQueue, queueDao.rows)
  }

  @Test
  fun `repeticao em dias sem intervalo positivo e recusada sem gravar nada`() = runTest {
    listOf(null, 0, -3).forEach { every ->
      val thrown = runCatching { repository.save(item().copy(repeat = ItemRepeat.DAYS, repeatEvery = every)) }
        .exceptionOrNull()
      assertTrue("repeat_every=$every", thrown is IllegalArgumentException)
    }
    assertTrue(items.rows.isEmpty())
    assertTrue(queueDao.rows.isEmpty())

    repository.save(item().copy(repeat = ItemRepeat.DAYS, repeatEvery = 14))
    assertEquals(14, items.rows.getValue("item-1").repeatEvery)
  }

  @Test
  fun `arquivar atualiza archived_at em vez de apagar`() = runTest {
    repository.save(item())
    val clockLater = RoomItemRepository(items, queue, Clock.fixed(now.plusSeconds(60), ZoneOffset.UTC), ::inTransaction)

    clockLater.archive("item-1")

    val archived = items.rows.getValue("item-1")
    assertEquals(now.plusSeconds(60), archived.archivedAt)
    assertEquals(now.plusSeconds(60), archived.updatedAt)
    assertEquals(now, archived.createdAt)
    assertEquals(listOf("INSERT", "UPDATE"), queueDao.rows.map { it.operation })
    val payload = Json.parseToJsonElement(queueDao.rows.last().payload).jsonObject
    assertEquals(now.plusSeconds(60).toString(), payload["archived_at"]?.jsonPrimitive?.content)
  }

  @Test
  fun `arquivar item inexistente ou ja arquivado nao enfileira`() = runTest {
    repository.archive("nao-existe")
    assertTrue(queueDao.rows.isEmpty())

    repository.save(item())
    repository.archive("item-1")
    repository.archive("item-1")
    assertEquals(2, queueDao.rows.size)
  }

  @Test
  fun `data vazio grava objeto vazio e nunca nulo`() = runTest {
    repository.save(item().copy(data = emptyMap()))

    val saved = items.rows.getValue("item-1")
    assertEquals(emptyMap<String, String>(), saved.data)
    assertEquals("{}", Converters().stringMapToJson(saved.data))
    val payload = Json.parseToJsonElement(queueDao.rows.single().payload).jsonObject
    assertEquals(JsonObject(emptyMap()), payload["data"])
  }

  @Test
  fun `delete apaga e enfileira DELETE com o conteudo existente`() = runTest {
    repository.save(item())
    val existing = items.rows.getValue("item-1")

    repository.delete("item-1")

    assertTrue(items.rows.isEmpty())
    assertEquals("DELETE", queueDao.rows.last().operation)
    assertEquals(existing.toSyncPayload(), queueDao.rows.last().payload)
  }
}
