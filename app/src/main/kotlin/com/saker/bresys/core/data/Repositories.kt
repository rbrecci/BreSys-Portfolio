package com.saker.bresys.core.data

import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.events.TimelineFilter
import kotlinx.coroutines.flow.Flow
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime

/**
 * Contratos do nucleo. A interface existe para a camada de notificacao e as telas
 * nao dependerem do Room, e para o remoto entrar depois sem tocar em quem chama.
 */

interface EventRepository {
  fun observeTimeline(filter: TimelineFilter, limit: Int = 500): Flow<List<Event>>

  fun observeDay(date: LocalDate): Flow<List<Event>>

  /** Soma de `quantity` do dia para um tipo. Alimenta o progresso de hidratacao. */
  fun observeDailyTotal(type: EventType, date: LocalDate): Flow<Double>

  fun observeTagsInUse(): Flow<List<String>>

  suspend fun record(event: Event): String

  suspend fun update(event: Event)

  suspend fun confirm(id: String)

  suspend fun dismiss(id: String)

  suspend fun delete(id: String)

  suspend fun byId(id: String): Event?

  /**
   * Horario do ultimo registro confirmado do tipo, ou nulo se nunca houve. E o que
   * a contagem de ignorados usa para saber que a pessoa voltou a responder, nao
   * importa por onde o registro entrou.
   */
  suspend fun lastOccurrenceAt(type: EventType): Instant?

  /** Igual a `lastOccurrenceAt(type)`, so entre os eventos gravados pelo botao desse lembrete. */
  suspend fun lastOccurrenceAt(type: EventType, reminderId: String): Instant?
}

interface ProjectRepository {
  fun observe(): Flow<ProjectRepositoryState>

  suspend fun refresh(force: Boolean = false): ProjectRefreshResult
}

interface FinanceRepository {
  fun observe(): Flow<FinanceRepositoryState>

  suspend fun refresh(force: Boolean = false): FinanceRefreshResult
}

/**
 * Agenda declarada do lembrete. `everyMinutes` com janela de inicio e fim cobre o
 * caso de hidratacao; horario fixo cobre remedio.
 */
data class ReminderSchedule(
  val everyMinutes: Int? = null,
  val from: LocalTime = LocalTime.of(8, 0),
  val to: LocalTime = LocalTime.of(22, 0),
  val atTimes: List<LocalTime> = emptyList(),
)

/** Janela em que nada vibra. Atravessa a meia noite quando `from` e maior que `to`. */
data class SilentWindow(val from: LocalTime, val to: LocalTime)

enum class ReminderKind(val wire: String) {
  WATER("water"),
  STRETCH("stretch"),
  MEDICINE("medicine"),
  CUSTOM("custom");

  companion object {
    fun fromWire(value: String): ReminderKind =
      entries.firstOrNull { it.wire == value } ?: CUSTOM
  }
}

/**
 * Alongamento, remedio e lembrete livre nao tem tipo proprio na timeline, entao
 * caem em `HABIT_CHECK`, que e o tipo de "cumpri o que combinei".
 */
val ReminderKind.eventType: EventType
  get() = when (this) {
    ReminderKind.WATER -> EventType.WATER
    ReminderKind.STRETCH, ReminderKind.MEDICINE, ReminderKind.CUSTOM -> EventType.HABIT_CHECK
  }

/** Chave de `Event.metadata` que liga o evento ao lembrete que o gravou. */
const val REMINDER_ID_KEY: String = "reminder_id"

/**
 * Quando o lembrete foi respondido pela ultima vez. A agua conta por tipo porque o copo
 * manual tambem responde. Os demais compartilham `HABIT_CHECK`, entao contam so o evento
 * que o botao do proprio lembrete gravou.
 */
suspend fun EventRepository.lastRegistrationAt(reminder: Reminder): Instant? =
  if (reminder.kind == ReminderKind.WATER) {
    lastOccurrenceAt(reminder.kind.eventType)
  } else {
    lastOccurrenceAt(reminder.kind.eventType, reminder.id)
  }

data class Reminder(
  val id: String,
  val name: String,
  val kind: ReminderKind,
  val enabled: Boolean = true,
  val schedule: ReminderSchedule,
  /** Pares de espera e vibracao em milissegundos, no formato que o canal aceita. */
  val vibrationPattern: List<Long> = listOf(0, 180, 120, 180),
  val silentWindows: List<SilentWindow> = emptyList(),
  val escalate: Boolean = false,
  val skipAfterIgnored: Int = 3,
  /** Quanto cada acao registra. Um copo de 250 ml, por exemplo. */
  val stepQuantity: Double = 1.0,
  val stepUnit: String = "cup",
  /** Meta do dia na mesma unidade de `stepQuantity`. */
  val dailyTarget: Double? = null,
  /** Canal de notificacao em uso, versionado porque canal criado e imutavel. */
  val channelId: String = "water_v1",
)

interface ReminderRepository {
  fun observeAll(): Flow<List<Reminder>>

  fun observeEnabled(): Flow<List<Reminder>>

  suspend fun byId(id: String): Reminder?

  suspend fun upsert(reminder: Reminder): String

  suspend fun setEnabled(id: String, enabled: Boolean)

  suspend fun delete(id: String)
}

enum class ItemRepeat(val wire: String) {
  NONE("none"),
  YEARLY("yearly"),
  MONTHLY("monthly"),
  DAYS("days");

  companion object {
    fun fromWire(value: String): ItemRepeat =
      entries.firstOrNull { it.wire == value } ?: error("Repeticao de item desconhecida: $value")
  }
}

/**
 * Registro de configuracao de qualquer tipo (documento, garantia, aniversario e afins).
 * O que e especifico do tipo mora em `data`, e as datas ficam como campo proprio porque a
 * agenda as le em todo tipo.
 */
data class Item(
  val id: String,
  val kind: String,
  val title: String,
  val data: Map<String, String> = emptyMap(),
  val dueOn: LocalDate? = null,
  val repeat: ItemRepeat = ItemRepeat.NONE,
  /** Intervalo em dias quando `repeat` e `DAYS`. */
  val repeatEvery: Int? = null,
  val notifyDaysBefore: Int? = null,
  val projectSlug: String? = null,
  val archivedAt: Instant? = null,
  /** Preenchido na leitura; `save` ignora e mantem o `created_at` da linha. */
  val createdAt: Instant? = null,
)

interface ItemRepository {
  /** Itens do tipo que nao foram arquivados. */
  fun observeByKind(kind: String): Flow<List<Item>>

  /** Itens nao arquivados, de qualquer tipo, que tem `dueOn`. */
  fun observeDated(): Flow<List<Item>>

  /** Id em branco cria item novo. Recusa `DAYS` sem `repeatEvery` maior que zero. */
  suspend fun save(item: Item): String

  /** Marca como arquivado em vez de apagar, para a restauracao nao ressuscitar o item. */
  suspend fun archive(id: String)

  suspend fun delete(id: String)
}

enum class ReminderOutcome(val wire: String) {
  /** Vibrou. */
  FIRED("fired"),
  /** Passou da hora e nao vibrou. Assinatura do sistema matando o alarme. */
  MISSED("missed"),
  /** Vibrou e nao houve registro antes do disparo seguinte. */
  IGNORED("ignored"),
  /** Vibrou e voce registrou. */
  ACTED("acted");

  companion object {
    fun fromWire(value: String): ReminderOutcome? = entries.firstOrNull { it.wire == value }
  }
}

data class ReminderLog(
  val id: String,
  val reminderId: String,
  val scheduledAt: Instant,
  val firedAt: Instant? = null,
  val actedAt: Instant? = null,
  val outcome: ReminderOutcome? = null,
  val eventId: String? = null,
  val localAlarmExpected: Boolean = true,
)

/**
 * O log de disparo nao e luxo: e a diferenca entre "nao disparei" e "disparei e
 * voce ignorou", que tem solucao oposta.
 */
interface ReminderLogRepository {
  /** Grava o compromisso antes de agendar, para o slot existir mesmo se nunca disparar. */
  suspend fun planSlot(reminderId: String, scheduledAt: Instant): String

  suspend fun markFired(reminderId: String, scheduledAt: Instant, firedAt: Instant)

  /**
   * Reivindica o ultimo slot que vibrou e ficou em aberto. Devolve `false` quando nao
   * havia nenhum, e e isso que impede o toque duplo no botao de registrar: o segundo
   * toque nao acha slot em aberto e quem chama sabe que nao deve gravar o evento.
   */
  suspend fun markActed(reminderId: String, actedAt: Instant, eventId: String): Boolean

  /**
   * Apaga o slot de `from` para frente que nunca vibrou. Reagendar e desligar matam o
   * alarme, e sem apagar o slot que ele prometia a tela de saude acusaria o sistema
   * por um descarte do proprio app.
   */
  suspend fun discardOpenSlotsFrom(reminderId: String, from: Instant)

  suspend fun clearFutureLocalExpectations(reminderId: String, from: Instant)

  /** Fecha como `MISSED` ou `IGNORED` todo slot vencido que ficou em aberto. */
  suspend fun closeStaleSlots(now: Instant)

  /**
   * `registeredAt` e o horario do ultimo registro confirmado do tipo do lembrete.
   * Slot anterior a ele nao conta: beber e a prova de que a pessoa voltou a
   * responder, venha o registro da notificacao ou da tela.
   */
  suspend fun consecutiveIgnored(reminderId: String, registeredAt: Instant? = null): Int

  fun observeRecent(reminderId: String? = null, window: Duration = Duration.ofDays(7)): Flow<List<ReminderLog>>
}

/** Estado de uma escrita local na fila de sincronizacao. */
enum class SyncState { PENDING, SYNCED, CONFLICT, SUPERSEDED }

enum class SyncOperation { INSERT, UPDATE, DELETE }

data class SyncEntry(
  val id: Long,
  val entity: String,
  val entityId: String,
  val operation: SyncOperation,
  val payload: String,
  val state: SyncState,
  val attempts: Int,
  val lastError: String?,
  val queuedAt: Instant,
)

/**
 * Fila de escrita local. Room e a verdade imediata, Postgres e a verdade duravel,
 * e a fila e a ponte. Enquanto nao existir projeto no Supabase, o destino remoto e
 * um `RemoteSink` que nao faz nada, e a fila continua registrando.
 */
interface SyncQueue {
  suspend fun enqueue(entity: String, entityId: String, operation: SyncOperation, payload: String)

  suspend fun pending(limit: Int = 200): List<SyncEntry>

  suspend fun markSynced(ids: List<Long>)

  suspend fun markFailed(id: Long, error: String)

  /**
   * Tira a entrada da fila de trabalho porque o servidor recusou o conteudo dela. Nao
   * serve para falha de rede, que e temporaria e volta pelo `markFailed`.
   */
  suspend fun markConflict(id: Long, error: String)

  /**
   * Devolve todo conflito para a fila de trabalho depois que a causa da recusa foi
   * corrigida no servidor. Responde quantas voltaram.
   */
  suspend fun requeueConflicts(): Int

  fun observePendingCount(): Flow<Int>

  /** Entradas que pararam de tentar. Conflito que ninguem ve e dado perdido em silencio. */
  fun observeConflictCount(): Flow<Int>
}

/** Entrada que o servidor recusou pelo conteudo, com o motivo que vai para `last_error`. */
data class ConflictedEntry(val id: Long, val reason: String)

/**
 * O que um ciclo de envio produziu.
 *
 * As tres listas sao independentes de proposito. Um ciclo pode subir metade da fila,
 * esbarrar numa linha recusada e ainda assim perder a rede no fim, e cada grupo precisa
 * de um destino diferente: aceito sai da fila, recusado para de tentar, e o resto volta.
 * `stoppedBy` preenchido significa que o ciclo nao chegou ao fim, e o que ja foi aceito
 * continua valendo.
 */
data class PushOutcome(
  val accepted: List<Long> = emptyList(),
  val conflicted: List<ConflictedEntry> = emptyList(),
  val stoppedBy: Throwable? = null,
)

/** Destino remoto da fila. */
interface RemoteSink {
  val isConfigured: Boolean

  suspend fun push(entries: List<SyncEntry>): PushOutcome
}
