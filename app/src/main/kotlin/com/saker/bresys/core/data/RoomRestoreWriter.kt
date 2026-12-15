package com.saker.bresys.core.data

import com.saker.bresys.core.remote.RestorePageResult
import com.saker.bresys.core.remote.RestoreRow
import com.saker.bresys.core.remote.RestoreEventPayload
import com.saker.bresys.core.remote.RestoreItemPayload
import com.saker.bresys.core.remote.RestoreReminderPayload
import com.saker.bresys.core.remote.RestoreLogPayload
import com.saker.bresys.core.remote.RestoreRulePayload
import com.saker.bresys.core.remote.RestoreTable
import com.saker.bresys.core.remote.contractIssue
import java.time.Clock

class RoomRestoreWriter(
  private val dao: RestoreDao,
  private val queueDao: SyncQueueDao,
  private val policy: RestoreMergePolicy,
  private val clock: Clock,
  private val inTransaction: suspend (suspend () -> Unit) -> Unit,
) {
  suspend fun applyPage(
    table: RestoreTable,
    page: RestorePageResult.Page,
    ownerId: String,
  ) {
    inTransaction {
      val state = checkNotNull(dao.state()) { "Restauração sem checkpoint inicial" }
      check(state.ownerId == ownerId) { "Dono da restauração difere da sessão atual" }
      check(state.phase == table.wire) { "Página não corresponde à etapa da restauração" }
      require(page.lastRemoteId == page.rows.lastOrNull()?.id) { "Cursor não corresponde à página remota" }
      for (row in page.rows) applyRow(table, row, ownerId)
      dao.saveState(state.copy(lastId = page.lastRemoteId ?: state.lastId))
    }
  }

  private suspend fun applyRow(table: RestoreTable, raw: RestoreRow, ownerId: String) {
    val problem = raw.contractIssue(ownerId)
    val row = if (problem != null) RestoreRow.Invalid(raw.id, problem) else raw
    val incoming = if (row is RestoreRow.Invalid) null else row.toLocalRow()
    if (incoming != null && incoming.table != table.wire) {
      saveIssue(table, row.id, null, "Linha não corresponde à tabela solicitada")
      return
    }
    val local = when (row) {
      is RestoreEventPayload -> dao.eventById(row.id)?.let { RestoreLocalRow.Event(it) }
      is RestoreReminderPayload -> dao.reminderById(row.id)?.let { RestoreLocalRow.Reminder(it) }
      is RestoreLogPayload -> dao.logById(row.id)?.let { RestoreLocalRow.Log(it) }
      is RestoreItemPayload -> dao.itemById(row.id)?.let { RestoreLocalRow.Item(it) }
      is RestoreRulePayload -> dao.ruleById(row.id)?.let { RestoreLocalRow.Rule(it) }
      is RestoreRow.Invalid -> null
    }
    val collisionId = when (row) {
      is RestoreEventPayload -> row.dedupeKey?.let { dao.eventByDedupe(it)?.id }
      is RestoreLogPayload -> dao.logBySlot(row.reminderId, row.scheduledAt.restoreInstant())?.id
      else -> null
    }
    val entries = queueDao.forIdentity(table.wire, row.id).map { it.toDomain() }
    val reminderExists = row !is RestoreLogPayload || dao.reminderById(row.reminderId) != null
    val eventExists = row !is RestoreLogPayload || row.eventId == null || dao.eventById(row.eventId) != null
    val decision = policy.decide(row, local, collisionId, entries, reminderExists, eventExists)
    when (decision) {
      RestoreMergeDecision.Insert -> insert(checkNotNull(incoming))
      is RestoreMergeDecision.Update -> update(checkNotNull(incoming), local)
      is RestoreMergeDecision.HydrateVersion -> when (local) {
        is RestoreLocalRow.Reminder -> dao.updateReminder(local.value.copy(
          updatedAt = (incoming as RestoreLocalRow.Reminder).value.updatedAt,
        ))
        is RestoreLocalRow.Log -> dao.updateLog(local.value.copy(
          updatedAt = (incoming as RestoreLocalRow.Log).value.updatedAt,
        ))
        else -> error("Hidratação exige uma versão local desconhecida")
      }
      is RestoreMergeDecision.Keep, is RestoreMergeDecision.Issue -> Unit
    }
    val remoteVersion = when (row) {
      is RestoreEventPayload -> row.updatedAt
      is RestoreReminderPayload -> row.updatedAt
      is RestoreLogPayload -> row.updatedAt
      is RestoreItemPayload -> row.updatedAt
      is RestoreRulePayload -> row.updatedAt
      is RestoreRow.Invalid -> null
    }
    val supersededReason = when (decision) {
      is RestoreMergeDecision.Update -> "Versão local superada pela versão remota de $remoteVersion na restauração"
      else -> "Payload antigo superado pela versão local conservada na restauração"
    }
    decision.supersededQueueIds.chunked(500).forEach { queueDao.markSuperseded(it, supersededReason) }
    when {
      decision is RestoreMergeDecision.Issue -> saveIssue(
        table, row.id, decision.localId,
        if (row is RestoreRow.Invalid) row.reason else decision.reason.message(),
      )
      decision is RestoreMergeDecision.Keep && decision.issue != null ->
        saveIssue(table, row.id, row.id, decision.issue.message())
      else -> dao.removeIssue(table.wire, row.id)
    }
  }

  private suspend fun insert(row: RestoreLocalRow) = when (row) {
    is RestoreLocalRow.Event -> dao.insertEvent(row.value)
    is RestoreLocalRow.Reminder -> dao.insertReminder(row.value)
    is RestoreLocalRow.Log -> dao.insertLog(row.value)
    is RestoreLocalRow.Item -> dao.insertItem(row.value)
    is RestoreLocalRow.Rule -> dao.insertRule(row.value)
  }

  private suspend fun update(row: RestoreLocalRow, local: RestoreLocalRow?) = when (row) {
    is RestoreLocalRow.Event -> dao.updateEvent(row.value)
    is RestoreLocalRow.Reminder -> dao.updateReminder(row.value)
    is RestoreLocalRow.Log -> dao.updateLog(row.value.copy(
      localAlarmExpected = (local as RestoreLocalRow.Log).value.localAlarmExpected,
    ))
    is RestoreLocalRow.Item -> dao.updateItem(row.value)
    is RestoreLocalRow.Rule -> dao.updateRule(row.value)
  }

  private suspend fun saveIssue(table: RestoreTable, id: String, localId: String?, reason: String) {
    dao.saveIssue(RestoreIssueEntity(table.wire, id, localId, reason, clock.instant()))
  }

  private fun RestoreConflict.message(): String = when (this) {
    RestoreConflict.CONTRACT -> "Linha incompatível com o contrato de restauração"
    RestoreConflict.DEDUPE_COLLISION -> "Chave de deduplicação pertence a outra identidade local"
    RestoreConflict.SLOT_COLLISION -> "Horário do lembrete pertence a outra identidade local"
    RestoreConflict.MISSING_DEPENDENCY -> "Lembrete ou evento referenciado não existe localmente"
    RestoreConflict.LEGACY_DIVERGENCE -> "Conteúdo local sem versão conhecida difere do remoto"
    RestoreConflict.LOCAL_WITHOUT_PAYLOAD -> "Versão local conservada sem payload correspondente na fila"
  }
}
