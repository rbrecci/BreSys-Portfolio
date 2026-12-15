package com.saker.bresys.core.data

import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.remote.RestoreEventPayload
import com.saker.bresys.core.remote.RestoreItemPayload
import com.saker.bresys.core.remote.RestoreLogPayload
import com.saker.bresys.core.remote.RestoreReminderPayload
import com.saker.bresys.core.remote.RestoreRulePayload
import com.saker.bresys.core.remote.RestoreRow
import com.saker.bresys.core.remote.contractIssue
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class RestoreMergePolicyTest {
  private val policy = RestoreMergePolicy()
  private val now = RestoreFixtures.now

  @Test
  fun `remoto novo insere sem criar fila`() {
    assertEquals(RestoreMergeDecision.Insert, policy.decide(RestoreFixtures.remote(RestoreFixtures.event()), null))
  }

  @Test
  fun `remoto maior atualiza mesma identidade e supera so upserts elegiveis`() {
    val local = RestoreFixtures.event(at = now.minusSeconds(10))
    val remote = local.copy(title = "Remoto", updatedAt = now)
    val queue = listOf(
      RestoreFixtures.entry(1, local),
      RestoreFixtures.entry(2, local, state = SyncState.CONFLICT),
      RestoreFixtures.entry(3, local, state = SyncState.SYNCED),
      RestoreFixtures.entry(4, local, operation = SyncOperation.DELETE),
      RestoreFixtures.entry(5, local, state = SyncState.SUPERSEDED),
      RestoreFixtures.entry(6, local.copy(id = "other")),
    )

    assertEquals(RestoreMergeDecision.Update(listOf(1L, 2L)),
      policy.decide(RestoreFixtures.remote(remote), RestoreLocalRow.Event(local), queue = queue))
  }

  @Test
  fun `local maior conserva conteudo vencedor e seu payload neutralizando versoes antigas`() {
    val remote = RestoreFixtures.event(at = now.minusSeconds(10))
    val local = remote.copy(title = "Offline", updatedAt = now)
    val queue = listOf(RestoreFixtures.entry(1, remote), RestoreFixtures.entry(2, local))

    assertEquals(RestoreMergeDecision.Keep(listOf(1L)),
      policy.decide(RestoreFixtures.remote(remote), RestoreLocalRow.Event(local), queue = queue))
  }

  @Test
  fun `empate conserva local e fila mesmo quando conteudo remoto difere`() {
    val local = RestoreFixtures.event()
    val remote = local.copy(title = "Mesmo carimbo, outro conteúdo")

    assertEquals(RestoreMergeDecision.Keep(), policy.decide(
      RestoreFixtures.remote(remote), RestoreLocalRow.Event(local), queue = listOf(RestoreFixtures.entry(1, local)),
    ))
  }

  @Test
  fun `diferenca submilissegundo empata nos dois sentidos`() {
    for ((localAt, remoteAt) in listOf(100000L to 900000L, 900000L to 100000L)) {
      val local = RestoreFixtures.event(at = now.plusNanos(localAt))
      val remote = local.copy(title = "Diferença menor que 1 ms", updatedAt = now.plusNanos(remoteAt))
      assertEquals(RestoreMergeDecision.Keep(), policy.decide(
        RestoreFixtures.remote(remote), RestoreLocalRow.Event(local), queue = listOf(RestoreFixtures.entry(1, local)),
      ))
    }
  }

  @Test
  fun `lembrete legacy igual hidrata somente versao`() {
    val local = RestoreFixtures.reminder(at = null)
    val remote = local.copy(updatedAt = now)

    assertEquals(RestoreMergeDecision.HydrateVersion(),
      policy.decide(RestoreFixtures.remote(remote), RestoreLocalRow.Reminder(local)))
  }

  @Test
  fun `hidratacao supera payload antigo reenfileiravel e conserva o que bate com o conteudo atual`() {
    val local = RestoreFixtures.reminder(at = null)
    val stale = local.copy(name = "Configuração antiga")
    val remote = local.copy(updatedAt = now)
    fun entry(id: Long, row: ReminderEntity, state: SyncState) =
      SyncEntry(id, "reminders", row.id, SyncOperation.UPDATE, row.toSyncPayload(), state, 2, null, now)
    val queue = listOf(
      entry(1, stale, SyncState.CONFLICT),
      entry(2, stale, SyncState.PENDING),
      entry(3, local, SyncState.PENDING),
      entry(4, local, SyncState.SYNCED),
    )

    assertEquals(RestoreMergeDecision.HydrateVersion(listOf(1L, 2L)),
      policy.decide(RestoreFixtures.remote(remote), RestoreLocalRow.Reminder(local), queue = queue))
  }

  @Test
  fun `lembrete legacy diferente registra pendencia sem inventar versao`() {
    val local = RestoreFixtures.reminder(at = null)
    val remote = local.copy(name = "Outra configuração", updatedAt = now)

    assertEquals(RestoreMergeDecision.Issue(RestoreConflict.LEGACY_DIVERGENCE, local.id),
      policy.decide(RestoreFixtures.remote(remote), RestoreLocalRow.Reminder(local)))
  }

  @Test
  fun `log legacy igual ignora proveniencia local ao comparar conteudo sincronizavel`() {
    val local = RestoreFixtures.log(at = null).copy(localAlarmExpected = true)

    assertEquals(RestoreMergeDecision.HydrateVersion(), policy.decide(
      RestoreFixtures.remote(local.copy(updatedAt = now)), RestoreLocalRow.Log(local),
    ))
  }

  @Test
  fun `log legacy com desfecho diferente fica pendente`() {
    val local = RestoreFixtures.log(at = null)

    assertEquals(RestoreMergeDecision.Issue(RestoreConflict.LEGACY_DIVERGENCE, local.id), policy.decide(
      RestoreFixtures.remote(local.copy(outcome = "fired", firedAt = now, updatedAt = now)), RestoreLocalRow.Log(local),
    ))
  }

  @Test
  fun `dedupe nula nao identifica eventos distintos como iguais`() {
    for (id in listOf("a", "b")) {
      val row = RestoreFixtures.event(id).copy(dedupeKey = null)
      assertEquals(RestoreMergeDecision.Insert, policy.decide(RestoreFixtures.remote(row), null))
    }
  }

  @Test
  fun `dedupe igual com id diferente bloqueia insercao mesmo com remoto mais recente`() {
    val remote = RestoreFixtures.event("remote").copy(dedupeKey = "voice:same")

    assertEquals(RestoreMergeDecision.Issue(RestoreConflict.DEDUPE_COLLISION, "local"),
      policy.decide(RestoreFixtures.remote(remote), null, collisionId = "local"))
  }

  @Test
  fun `colisao de dedupe tambem bloqueia update de identidade ja existente`() {
    val local = RestoreFixtures.event("remote", now.minusSeconds(10))
    val remote = local.copy(dedupeKey = "voice:other", updatedAt = now)

    assertEquals(RestoreMergeDecision.Issue(RestoreConflict.DEDUPE_COLLISION, "other"),
      policy.decide(RestoreFixtures.remote(remote), RestoreLocalRow.Event(local), collisionId = "other"))
  }

  @Test
  fun `dedupe encontrada na mesma identidade nao e colisao`() {
    val local = RestoreFixtures.event().copy(dedupeKey = "voice:same")

    assertEquals(RestoreMergeDecision.Keep(), policy.decide(
      RestoreFixtures.remote(local), RestoreLocalRow.Event(local), collisionId = local.id,
      queue = listOf(RestoreFixtures.entry(1, local)),
    ))
  }

  @Test
  fun `slot igual com id diferente conserva as duas origens sem remapear`() {
    val remote = RestoreFixtures.log("remote")

    assertEquals(RestoreMergeDecision.Issue(RestoreConflict.SLOT_COLLISION, "local"),
      policy.decide(RestoreFixtures.remote(remote), null, collisionId = "local"))
  }

  @Test
  fun `delete conhecido em qualquer estado protege ausencia pela ultima operacao por id`() {
    val row = RestoreFixtures.event()
    for (state in SyncState.entries) {
      val queue = listOf(
        RestoreFixtures.entry(9, row, state = state, operation = SyncOperation.DELETE),
        RestoreFixtures.entry(1, row),
      )
      assertEquals(state.name, RestoreMergeDecision.Keep(),
        policy.decide(RestoreFixtures.remote(row), null, queue = queue))
    }
  }

  @Test
  fun `delete antigo nao impede versao posterior quando entidade existe novamente`() {
    val local = RestoreFixtures.event(at = now.minusSeconds(10))
    val queue = listOf(
      RestoreFixtures.entry(1, local, operation = SyncOperation.DELETE), RestoreFixtures.entry(2, local),
    )

    assertEquals(RestoreMergeDecision.Update(listOf(2L)), policy.decide(
      RestoreFixtures.remote(local.copy(updatedAt = now)), RestoreLocalRow.Event(local), queue = queue,
    ))
  }

  @Test
  fun `log sem lembrete ou evento referenciado nao entra`() {
    val row = RestoreFixtures.remote(RestoreFixtures.log().copy(eventId = "missing-event"))
    assertEquals(RestoreMergeDecision.Issue(RestoreConflict.MISSING_DEPENDENCY),
      policy.decide(row, null, reminderExists = false))
    assertEquals(RestoreMergeDecision.Issue(RestoreConflict.MISSING_DEPENDENCY),
      policy.decide(row, null, eventExists = false))
  }

  @Test
  fun `dependencia ausente tambem bloqueia update de log sem apagar referencia`() {
    val local = RestoreFixtures.log(at = now.minusSeconds(60))
    val remote = local.copy(eventId = "missing-event", updatedAt = now)

    assertEquals(RestoreMergeDecision.Issue(RestoreConflict.MISSING_DEPENDENCY),
      policy.decide(RestoreFixtures.remote(remote), RestoreLocalRow.Log(local), eventExists = false))
  }

  @Test
  fun `Pluggy aceita autoridade remota mesmo com relogio local maior`() {
    val local = RestoreFixtures.event().copy(source = "pluggy", amountCents = 9999)
    val remote = local.copy(amountCents = 2500, updatedAt = now.minusSeconds(60))

    assertEquals(RestoreMergeDecision.Update(listOf(1L)), policy.decide(
      RestoreFixtures.remote(remote), RestoreLocalRow.Event(local), queue = listOf(RestoreFixtures.entry(1, local)),
    ))
  }

  @Test
  fun `autoridade Pluggy nao ultrapassa colisao de dedupe nem tombstone`() {
    val row = RestoreFixtures.event().copy(source = "pluggy", dedupeKey = "pluggy:tx")
    assertEquals(RestoreMergeDecision.Issue(RestoreConflict.DEDUPE_COLLISION, "other"),
      policy.decide(RestoreFixtures.remote(row), null, collisionId = "other"))
    assertEquals(RestoreMergeDecision.Keep(), policy.decide(
      RestoreFixtures.remote(row), null,
      queue = listOf(RestoreFixtures.entry(1, row, state = SyncState.SYNCED, operation = SyncOperation.DELETE)),
    ))
  }

  @Test
  fun `local maior sem payload nao fabrica escrita e sinaliza divergencia`() {
    val local = RestoreFixtures.event()

    assertEquals(RestoreMergeDecision.Keep(issue = RestoreConflict.LOCAL_WITHOUT_PAYLOAD), policy.decide(
      RestoreFixtures.remote(local.copy(updatedAt = now.minusSeconds(10))), RestoreLocalRow.Event(local),
    ))
  }

  @Test
  fun `item arquivado no servidor vence local vivo mais antigo`() {
    val local = RestoreFixtures.item(at = now.minusSeconds(10))
    val remote = local.copy(archivedAt = now, updatedAt = now)

    assertEquals(RestoreMergeDecision.Update(), policy.decide(
      RestoreFixtures.remote(remote), RestoreLocalRow.Item(local),
    ))
  }

  @Test
  fun `item arquivado no local mais novo nao e ressuscitado pelo remoto vivo`() {
    val remote = RestoreFixtures.item(at = now.minusSeconds(10))
    val local = remote.copy(archivedAt = now, updatedAt = now)
    val entry = SyncEntry(1, "items", local.id, SyncOperation.UPDATE, local.toSyncPayload(), SyncState.PENDING, 0, null, now)

    assertEquals(RestoreMergeDecision.Keep(), policy.decide(
      RestoreFixtures.remote(remote), RestoreLocalRow.Item(local), queue = listOf(entry),
    ))
  }

  @Test
  fun `item arquivado ausente no local entra arquivado`() {
    val remote = RestoreFixtures.item().copy(archivedAt = now)

    assertEquals(RestoreMergeDecision.Insert, policy.decide(RestoreFixtures.remote(remote), null))
    assertEquals(now, (RestoreFixtures.remote(remote).toLocalRow() as RestoreLocalRow.Item).value.archivedAt)
  }

  @Test
  fun `item com kind desconhecido e restaurado e nao vira pendencia`() {
    val remote = RestoreFixtures.remote(RestoreFixtures.item().copy(kind = "tipo_de_versao_futura"))

    assertNull(remote.contractIssue(RestoreFixtures.owner))
    assertEquals(RestoreMergeDecision.Insert, policy.decide(remote, null))
    assertEquals("tipo_de_versao_futura", (remote.toLocalRow() as RestoreLocalRow.Item).value.kind)
  }

  @Test
  fun `item com repeticao fora do contrato vira pendencia em vez de derrubar a leitura`() {
    val remote = RestoreFixtures.remote(RestoreFixtures.item().copy(repeat = "weekly"))

    assertNotNull(remote.contractIssue(RestoreFixtures.owner))
  }

  @Test
  fun `regra ausente no local entra sem fila e sem entrada de envio`() {
    val remote = RestoreFixtures.remote(RestoreFixtures.rule(queueEntryId = 7))

    assertNull(remote.contractIssue(RestoreFixtures.owner))
    assertEquals(RestoreMergeDecision.Insert, policy.decide(remote, null))
    val local = (remote.toLocalRow() as RestoreLocalRow.Rule).value
    assertNull(local.queueEntryId)
    assertEquals(mapOf("merchant_equals" to "mercado x", "direction" to "expense"), local.match)
    assertEquals(mapOf("set_category" to "mercado"), local.action)
  }

  @Test
  fun `regra desabilitada no servidor vence local vivo mais antigo`() {
    val local = RestoreFixtures.rule(at = now.minusSeconds(10))
    val remote = local.copy(enabled = false, updatedAt = now)

    assertEquals(RestoreMergeDecision.Update(), policy.decide(
      RestoreFixtures.remote(remote), RestoreLocalRow.Rule(local),
    ))
  }

  @Test
  fun `regra local pendente mais nova nao e sobrescrita pelo remoto mais antigo`() {
    val remote = RestoreFixtures.rule(at = now.minusSeconds(10)).copy(action = mapOf("set_category" to "lazer"))
    val local = RestoreFixtures.rule(queueEntryId = 1)
    val entry = SyncEntry(1, "rules", local.id, SyncOperation.INSERT, RestoreFixtures.RULE_QUEUE_PAYLOAD, SyncState.PENDING, 0, null, now)

    assertEquals(RestoreMergeDecision.Keep(), policy.decide(
      RestoreFixtures.remote(remote), RestoreLocalRow.Rule(local), queue = listOf(entry),
    ))
  }

  @Test
  fun `regra local pendente superada pelo remoto mais novo tem a entrada supersedida`() {
    val local = RestoreFixtures.rule(at = now.minusSeconds(10), queueEntryId = 1)
    val remote = local.copy(enabled = false, updatedAt = now)
    val entry = SyncEntry(1, "rules", local.id, SyncOperation.UPDATE, RestoreFixtures.RULE_QUEUE_PAYLOAD, SyncState.PENDING, 0, null, now)

    assertEquals(RestoreMergeDecision.Update(listOf(1)), policy.decide(
      RestoreFixtures.remote(remote), RestoreLocalRow.Rule(local), queue = listOf(entry),
    ))
  }

  @Test
  fun `regra com horario invalido vira pendencia em vez de derrubar a leitura`() {
    val remote = RestoreFixtures.remote(RestoreFixtures.rule()).copy(createdAt = "ontem")

    assertNotNull(remote.contractIssue(RestoreFixtures.owner))
  }

  @Test
  fun `payload da regra local bate com o que o repositorio enfileira`() {
    assertEquals(
      dataJson.parseToJsonElement(RestoreFixtures.RULE_QUEUE_PAYLOAD),
      dataJson.parseToJsonElement(RestoreFixtures.rule().toSyncPayload()),
    )
  }

  @Test
  fun `linha invalida produz pendencia de contrato`() {
    assertEquals(RestoreMergeDecision.Issue(RestoreConflict.CONTRACT),
      policy.decide(RestoreRow.Invalid("id", "Origem desconhecida"), null))
  }
}

internal object RestoreFixtures {
  val now: Instant = Instant.parse("2026-10-17T12:00:00Z")
  const val owner = "owner-1"

  fun event(id: String = "event-1", at: Instant = now): EventEntity = Event(
    id = id, occurredAt = now.minusSeconds(600), type = EventType.WATER, source = EventSource.MANUAL,
    title = "Água", quantity = 250.0, unit = "ml", createdAt = now.minusSeconds(600), updatedAt = at,
  ).toEntity()

  fun reminder(id: String = "water", at: Instant? = now): ReminderEntity = Reminder(
    id = id, name = "Água", kind = ReminderKind.WATER, schedule = ReminderSchedule(everyMinutes = 45),
  ).toEntity().copy(updatedAt = at)

  fun log(id: String = "log-1", at: Instant? = now): ReminderLogEntity = ReminderLogEntity(
    id = id, reminderId = "water", scheduledAt = now.minusSeconds(60), firedAt = null, actedAt = null,
    outcome = null, eventId = null, updatedAt = at,
  )

  fun remote(row: EventEntity) = RestoreEventPayload(
    id = row.id, ownerId = owner, occurredAt = row.occurredAt.toString(), type = row.type, source = row.source,
    title = row.title, amountCents = row.amountCents, quantity = row.quantity, unit = row.unit, tags = row.tags,
    rawText = row.rawText, confidence = row.confidence, status = row.status, externalId = row.externalId,
    dedupeKey = row.dedupeKey, metadata = row.metadata, createdAt = row.createdAt.toString(), updatedAt = row.updatedAt.toString(),
  )

  fun remote(row: ReminderEntity) = RestoreReminderPayload(
    id = row.id, ownerId = owner, name = row.name, kind = row.kind, enabled = row.enabled, schedule = row.schedule,
    vibrationPattern = row.vibrationPattern, silentWindows = row.silentWindows, escalate = row.escalate,
    skipAfterIgnored = row.skipAfterIgnored, stepQuantity = row.stepQuantity, stepUnit = row.stepUnit,
    dailyTarget = row.dailyTarget, channelId = row.channelId, updatedAt = requireNotNull(row.updatedAt).toString(),
  )

  fun remote(row: ReminderLogEntity) = RestoreLogPayload(
    id = row.id, ownerId = owner, reminderId = row.reminderId, scheduledAt = row.scheduledAt.toString(),
    firedAt = row.firedAt?.toString(), actedAt = row.actedAt?.toString(), outcome = row.outcome, eventId = row.eventId,
    updatedAt = requireNotNull(row.updatedAt).toString(),
  )

  fun item(id: String = "item-1", at: Instant = now): ItemEntity = ItemEntity(
    id = id, kind = "document", title = "Passaporte", data = mapOf("numero" to "001"),
    dueOn = LocalDate.of(2030, 5, 1), repeat = "none", repeatEvery = null, notifyDaysBefore = 30,
    projectSlug = null, archivedAt = null, createdAt = now.minusSeconds(600), updatedAt = at,
  )

  fun remote(row: ItemEntity) = RestoreItemPayload(
    id = row.id, ownerId = owner, kind = row.kind, title = row.title, data = row.data,
    dueOn = row.dueOn?.toString(), repeat = row.repeat, repeatEvery = row.repeatEvery,
    notifyDaysBefore = row.notifyDaysBefore, projectSlug = row.projectSlug,
    archivedAt = row.archivedAt?.toString(), createdAt = row.createdAt.toString(), updatedAt = row.updatedAt.toString(),
  )

  fun rule(id: String = "rule-1", at: Instant = now, queueEntryId: Long? = null): RuleEntity = RuleEntity(
    id = id, name = "Estabelecimento Mercado X", enabled = true, priority = 100,
    match = mapOf("merchant_equals" to "mercado x", "direction" to "expense"),
    action = mapOf("set_category" to "mercado"),
    createdAt = now.minusSeconds(600), updatedAt = at, queueEntryId = queueEntryId,
  )

  // Mesmo formato que RoomFinanceRuleRepository.save grava na fila para a regra de rule().
  const val RULE_QUEUE_PAYLOAD = """{"id":"rule-1","name":"Estabelecimento Mercado X","enabled":true,"priority":100,"match":{"merchant_equals":"mercado x","direction":"expense"},"action":{"set_category":"mercado"},"created_at":"2026-10-17T11:50:00Z"}"""

  fun remote(row: RuleEntity) = RestoreRulePayload(
    id = row.id, ownerId = owner, name = row.name, enabled = row.enabled, priority = row.priority,
    match = row.match, action = row.action, createdAt = row.createdAt.toString(), updatedAt = row.updatedAt.toString(),
  )

  fun entry(
    id: Long,
    row: EventEntity,
    state: SyncState = SyncState.PENDING,
    operation: SyncOperation = SyncOperation.UPDATE,
  ) = SyncEntry(id, "events", row.id, operation, row.toSyncPayload(), state, 2, null, row.updatedAt)
}
