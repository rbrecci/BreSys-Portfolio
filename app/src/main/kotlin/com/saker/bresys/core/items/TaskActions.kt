package com.saker.bresys.core.items

import com.saker.bresys.core.data.EventRepository
import com.saker.bresys.core.data.Item
import com.saker.bresys.core.data.ItemRepeat
import com.saker.bresys.core.data.ItemRepository
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** `original` e o item como estava antes de concluir, que e o que o desfazer regrava. */
data class CompletionReceipt(val eventId: String, val original: Item)

class TaskActions(
  private val events: EventRepository,
  private val items: ItemRepository,
  private val clock: Clock,
  private val zone: ZoneId,
) {
  private fun today(): LocalDate = clock.instant().atZone(zone).toLocalDate()

  suspend fun quickAdd(title: String): String? {
    val trimmed = title.trim()
    if (trimmed.isEmpty()) return null
    return items.save(Item(id = "", kind = TASK_KIND, title = trimmed))
  }

  /**
   * O item nasce na confirmacao da Hoje, nao ao salvar o card: descartar o pendente nao pode deixar
   * tarefa viva. O id sai do evento, entao confirmar duas vezes, ou de novo depois de uma queda
   * entre o item e o confirm, regrava o mesmo item.
   */
  suspend fun createFromConfirmedEvent(event: Event) {
    if (event.type != EventType.TASK) return
    val title = event.title?.takeIf { it.isNotBlank() } ?: event.rawText?.takeIf { it.isNotBlank() } ?: "Tarefa"
    items.save(
      Item(
        id = UUID.nameUUIDFromBytes("task-from-event:${event.id}".toByteArray()).toString(),
        kind = TASK_KIND,
        title = title,
        dueOn = dueOnOf(event),
      )
    )
  }

  /**
   * O evento vem antes do item e e idempotente pela `dedupe_key`: se o app cair entre os dois,
   * tocar de novo converge. Evento desfeito antes volta a confirmado em vez de ganhar outra linha.
   */
  suspend fun complete(item: Item): CompletionReceipt {
    val completion = completionOf(item, today())
    val sent = UUID.randomUUID().toString()
    val eventId = events.record(taskDoneEvent(item, completion.occurrence, clock.instant(), sent))
    if (eventId != sent && events.byId(eventId)?.status == EventStatus.DISMISSED) events.confirm(eventId)
    val next = completion.next
    if (next != null) items.save(next) else items.archive(item.id)
    return CompletionReceipt(eventId, item)
  }

  /** Nunca apaga o evento: o sink manda as remocoes depois dos upserts e a chave voltaria a colidir. */
  suspend fun undo(receipt: CompletionReceipt) {
    events.dismiss(receipt.eventId)
    items.save(receipt.original)
  }

  suspend fun postpone(item: Item) {
    val due = item.dueOn ?: return
    val ruled = applyTaskRules(item, item.copy(dueOn = postponedDue(due, today())))
    // Adiar nao muda o dia do mes: sem isso o mensal de dia 31 adiado em fevereiro passaria a ancorar no dia 1.
    val anchor = item.data[ANCHOR_DAY_KEY]
    val kept = if (anchor != null && ruled.repeat == ItemRepeat.MONTHLY) ruled.copy(data = ruled.data + (ANCHOR_DAY_KEY to anchor)) else ruled
    items.save(kept)
  }
}
