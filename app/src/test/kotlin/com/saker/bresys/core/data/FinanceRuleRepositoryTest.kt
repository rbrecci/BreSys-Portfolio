package com.saker.bresys.core.data

import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class FinanceRuleRepositoryTest {
  private val start = Instant.parse("2026-10-19T12:00:00Z")
  private var current = start
  private val clock = object : Clock() {
    override fun getZone(): ZoneId = APP_ZONE
    override fun withZone(zone: ZoneId?): Clock = this
    override fun instant(): Instant = current
  }
  private val groceries = FinanceCategory("a", "mercado", "Mercado", true)
  private val transfer = FinanceCategory("b", "transferencia", "Transferência", false)
  private val bakery = FinanceTransaction("t1", "acc", start, -1200, "Compra", "Padaria Pão", null, "Food", false)
  private val bakeryOther = bakery.copy(id = "t2", merchant = " PADARIA  PAO ")
  private val bakeryIncome = bakery.copy(id = "t3", amountCents = 1200)
  private val queue = FakeSyncQueueDao()
  private val rules = RuleFakeDao(queue)
  private var snapshot: FinanceRepositoryState = cached(listOf(bakery, bakeryOther, bakeryIncome))
  private var transactions = 0
  private var insideTransaction = false
  private val repository = RoomFinanceRuleRepository(rules, queue, clock, { snapshot }, { block ->
    transactions++
    val oldRows = queue.rows.toList()
    val oldRules = rules.rows.value.toMap()
    insideTransaction = true
    try { block() } catch (failure: Throwable) {
      queue.rows.clear()
      queue.rows.addAll(oldRows)
      rules.rows.value = oldRules
      throw failure
    } finally { insideTransaction = false }
  })

  private fun cached(list: List<FinanceTransaction>) = FinanceRepositoryState.Cached(
    FinanceDashboard(emptyList(), list, listOf(groceries, transfer), emptyList(), null), start,
  )

  private fun withTransactions(vararg list: FinanceTransaction) {
    snapshot = cached(list.toList())
  }

  @Test
  fun `regra nova vira INSERT com id gerado, payload completo e regra local no mesmo bloco`() = runTest {
    queue.beforeWrite = { assertTrue(insideTransaction) }
    rules.beforeWrite = { assertTrue(insideTransaction) }
    repository.save("t1", "a")

    val command = queue.rows.single()
    val rule = rules.rows.value.values.single()
    assertEquals(1, transactions)
    assertEquals(rule.id, UUID.fromString(rule.id).toString())
    assertEquals("rules", command.entity)
    assertEquals(rule.id, command.entityId)
    assertEquals("INSERT", command.operation)
    assertEquals("PENDING", command.state)
    assertEquals(0, command.attempts)
    assertNull(command.lastError)
    assertEquals(start, command.queuedAt)
    assertEquals(
      Json.parseToJsonElement(
        """{"id":"${rule.id}","name":"Estabelecimento Padaria Pão","enabled":true,"priority":100,
          "match":{"merchant_equals":"padaria pao","direction":"expense"},
          "action":{"set_category":"mercado"},"created_at":"2026-10-19T12:00:00Z"}"""
      ),
      Json.parseToJsonElement(command.payload),
    )
    assertEquals(
      RuleEntity(
        rule.id, "Estabelecimento Padaria Pão", true, 100,
        mapOf("merchant_equals" to "padaria pao", "direction" to "expense"),
        mapOf("set_category" to "mercado"), start, start, command.id,
      ),
      rule,
    )
  }

  @Test
  fun `mesmo par com categoria nova reusa id e created_at e vira UPDATE`() = runTest {
    repository.save("t1", "a")
    val first = rules.rows.value.values.single()
    current = start.plusSeconds(3600)
    repository.save("t2", "b")

    val rule = rules.rows.value.values.single()
    val commands = queue.rows
    assertEquals(first.id, rule.id)
    assertEquals(first.createdAt, rule.createdAt)
    assertEquals(current, rule.updatedAt)
    assertEquals(mapOf("set_category" to "transferencia"), rule.action)
    assertEquals(2, commands.size)
    val update = commands.last()
    assertEquals("UPDATE", update.operation)
    assertEquals(first.id, update.entityId)
    assertEquals(update.id, rule.queueEntryId)
    assertNotEquals(commands.first().id, update.id)
    val payload = Json.parseToJsonElement(update.payload).toString()
    assertTrue(payload, payload.contains(""""created_at":"2026-10-19T12:00:00Z""""))
    assertTrue(payload, payload.contains(""""set_category":"transferencia""""))
  }

  @Test
  fun `duas regras locais do mesmo par atualizam a restaurada, mesmo mais antiga que a conflitada`() = runTest {
    repository.save("t1", "a")
    val conflicted = rules.rows.value.values.single()
    val restored = localRule("restored", queueEntryId = null, updatedAt = start.minusSeconds(60))
    rules.rows.value = rules.rows.value + (restored.id to restored)
    current = start.plusSeconds(3600)

    repository.save("t2", "b")

    val updated = rules.rows.value.getValue("restored")
    val update = queue.rows.last()
    assertEquals(conflicted, rules.rows.value.getValue(conflicted.id))
    assertEquals(mapOf("set_category" to "transferencia"), updated.action)
    assertEquals(restored.createdAt, updated.createdAt)
    assertEquals(current, updated.updatedAt)
    assertEquals(update.id, updated.queueEntryId)
    assertEquals("UPDATE", update.operation)
    assertEquals("restored", update.entityId)
  }

  @Test
  fun `sem restaurada, duas regras locais do mesmo par atualizam a de updated_at mais recente`() = runTest {
    val older = localRule("older", queueEntryId = 5, updatedAt = start.minusSeconds(60))
    val newer = localRule("newer", queueEntryId = 6, updatedAt = start)
    rules.rows.value = mapOf(older.id to older, newer.id to newer)

    repository.save("t1", "b")

    assertEquals(older, rules.rows.value.getValue("older"))
    assertEquals(mapOf("set_category" to "transferencia"), rules.rows.value.getValue("newer").action)
    assertEquals("newer", queue.rows.single().entityId)
  }

  @Test
  fun `a decisao de no-op olha a regra canonica e nao a conflitada`() = runTest {
    val conflicted = localRule("conflicted", queueEntryId = 5, updatedAt = start.plusSeconds(60), category = "transferencia")
    val restored = localRule("restored", queueEntryId = null, updatedAt = start, category = "mercado")
    rules.rows.value = mapOf(conflicted.id to conflicted, restored.id to restored)

    repository.save("t1", "a")

    assertTrue(queue.rows.isEmpty())
    assertEquals(mapOf(conflicted.id to conflicted, restored.id to restored), rules.rows.value)
  }

  @Test
  fun `direcao diferente do mesmo estabelecimento e outra regra`() = runTest {
    repository.save("t1", "a")
    repository.save("t3", "a")
    val saved = rules.rows.value.values.toList()
    assertEquals(2, saved.size)
    assertNotEquals(saved[0].id, saved[1].id)
    assertEquals(setOf("expense", "income"), saved.map { it.match.getValue("direction") }.toSet())
    assertEquals(listOf("INSERT", "INSERT"), queue.rows.map { it.operation })
  }

  @Test
  fun `mesma categoria com regra ativa e no-op e conserva fila, ponteiro e horario`() = runTest {
    repository.save("t1", "a")
    val rule = rules.rows.value.values.single()
    val commands = queue.rows.toList()
    current = start.plusSeconds(60)
    repository.save("t2", "a")
    repository.save("t1", "a")
    assertEquals(commands, queue.rows)
    assertEquals(rule, rules.rows.value.values.single())
  }

  @Test
  fun `mesma categoria com regra desabilitada reativa por UPDATE`() = runTest {
    repository.save("t1", "a")
    val rule = rules.rows.value.values.single()
    rules.rows.value = mapOf(rule.id to rule.copy(enabled = false))
    repository.save("t1", "a")
    val updated = rules.rows.value.values.single()
    assertTrue(updated.enabled)
    assertEquals(rule.id, updated.id)
    assertEquals("UPDATE", queue.rows.last().operation)
    assertEquals(2, queue.rows.size)
  }

  @Test
  fun `percentual, ponto e parenteses viram chave literal`() = runTest {
    withTransactions(bakery.copy(merchant = "50% Loja (A.B)"))
    repository.save("t1", "a")
    val rule = rules.rows.value.values.single()
    assertEquals("50% loja (a.b)", rule.match["merchant_equals"])
    assertEquals("Estabelecimento 50% Loja (A.B)", rule.name)
  }

  @Test
  fun `falha no insert da fila desfaz a regra local`() = runTest {
    repository.save("t1", "a")
    val oldRules = rules.rows.value.toMap()
    val oldRows = queue.rows.toList()
    queue.failInsert = true
    assertTrue(failure { repository.save("t1", "b") } is IOException)
    assertEquals(oldRows, queue.rows)
    assertEquals(oldRules, rules.rows.value)
  }

  @Test
  fun `falha no upsert da regra desfaz a entrada da fila`() = runTest {
    rules.failWrite = true
    assertTrue(failure { repository.save("t1", "a") } is IOException)
    assertTrue(queue.rows.isEmpty())
    assertTrue(rules.rows.value.isEmpty())
  }

  @Test
  fun `sem snapshot recusa com orientacao`() = runTest {
    snapshot = FinanceRepositoryState.Empty
    assertEquals("Atualize as contas antes de criar uma regra.", failure { repository.save("t1", "a") }?.message)
    assertNothingWritten()
  }

  @Test
  fun `transacao ausente, pendente ou categoria ausente nao gravam`() = runTest {
    assertNotNull(failure { repository.save("missing", "a") })
    assertNotNull(failure { repository.save("t1", "missing") })
    withTransactions(bakery.copy(pending = true))
    assertNotNull(failure { repository.save("t1", "a") })
    assertNothingWritten()
  }

  @Test
  fun `estabelecimento nulo, vazio ou so de espacos nao grava mesmo com descricao`() = runTest {
    for (merchant in listOf(null, "", "   ", "\t\n")) {
      withTransactions(bakery.copy(merchant = merchant, description = "Compra na Padaria"))
      assertNotNull(merchant, failure { repository.save("t1", "a") })
    }
    assertNothingWritten()
  }

  @Test
  fun `valor zero nao tem direcao e nao grava`() = runTest {
    withTransactions(bakery.copy(amountCents = 0))
    assertNotNull(failure { repository.save("t1", "a") })
    assertNothingWritten()
  }

  private fun localRule(id: String, queueEntryId: Long?, updatedAt: Instant, category: String = "mercado") = RuleEntity(
    id, "Estabelecimento Padaria Pão", true, 100,
    mapOf("merchant_equals" to "padaria pao", "direction" to "expense"),
    mapOf("set_category" to category), start, updatedAt, queueEntryId,
  )

  private fun assertNothingWritten() {
    assertTrue(queue.rows.isEmpty())
    assertTrue(rules.rows.value.isEmpty())
  }

  private suspend fun failure(block: suspend () -> Unit): Throwable? =
    try { block(); null } catch (cancelled: CancellationException) { throw cancelled } catch (error: Exception) { error }
}

internal class RuleFakeDao(private val queue: FakeSyncQueueDao) : RuleDao {
  val rows = MutableStateFlow<Map<String, RuleEntity>>(emptyMap())
  var failWrite = false
  var beforeWrite: () -> Unit = {}
  override suspend fun upsert(entity: RuleEntity) {
    beforeWrite()
    if (failWrite) throw IOException("falha de regra")
    rows.value = rows.value + (entity.id to entity)
  }
  override suspend fun byId(id: String): RuleEntity? = rows.value[id]
  override fun observeAll(): Flow<List<RuleWithSync>> = combine(rows, queue.revision) { entries, _ ->
    entries.values.map { rule ->
      val command = queue.rows.singleOrNull { it.id == rule.queueEntryId }
      RuleWithSync(rule, command?.state, command?.lastError)
    }
  }
}
