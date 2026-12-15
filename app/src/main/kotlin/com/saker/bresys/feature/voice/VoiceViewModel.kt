package com.saker.bresys.feature.voice

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.saker.bresys.core.body.MealInput
import com.saker.bresys.core.body.WeightInput
import com.saker.bresys.core.body.validateMeal
import com.saker.bresys.core.body.validateWeight
import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.data.EventRepository
import com.saker.bresys.core.data.ReminderKind
import com.saker.bresys.core.data.ReminderRepository
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.finance.parseMoneyToCents
import com.saker.bresys.core.items.DUE_ON_KEY
import com.saker.bresys.core.ui.formatQuantity
import com.saker.bresys.core.ui.label
import com.saker.bresys.core.voice.ParseContext
import com.saker.bresys.core.voice.ParsedEvent
import com.saker.bresys.core.voice.ParsedField
import com.saker.bresys.core.voice.Transcriber
import com.saker.bresys.core.voice.VoiceFailure
import com.saker.bresys.core.voice.VoiceGrammar
import com.saker.bresys.core.voice.toEvent
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

sealed interface VoiceUiState {
  /** Primeiro estado: o microfone esperando toque. */
  data object Idle : VoiceUiState

  /** O aparelho nao tem servico de reconhecimento. A feature se esconde. */
  data object Unavailable : VoiceUiState

  /**
   * `permanentlyDenied` muda o texto: enquanto o sistema ainda mostra o dialogo, a tela
   * explica e pede de novo; so quando ele deixou de aparecer ela manda para as configuracoes.
   */
  data class NeedsPermission(val permanentlyDenied: Boolean) : VoiceUiState

  data object Listening : VoiceUiState

  data object Parsing : VoiceUiState

  /** O card de confirmacao. `understood` falso significa card em branco com o texto cru. */
  data class Review(
    val draft: EventDraft,
    val transcript: String,
    val understood: Boolean,
    val amountError: String? = null,
    val quantityError: String? = null,
    val titleError: String? = null,
    val whenError: String? = null,
  ) : VoiceUiState

  /** Agua salva direto, com desfazer. */
  data class Saved(val eventId: String, val label: String, val undoable: Boolean) : VoiceUiState

  data class Failed(val message: String) : VoiceUiState
}

/** O evento sendo editado no card. Campo em `weak` abre com foco e selecao. */
data class EventDraft(
  val type: EventType,
  val title: String = "",
  val amountText: String = "",
  val quantityText: String = "",
  val unit: String? = null,
  val occurredAt: Instant,
  val confidence: Double? = null,
  val weak: Set<ParsedField> = emptySet(),
  /** So tarefa usa: o dia veio da fala ou da escolha no card, e nao do relogio. */
  val dueSpoken: Boolean = false,
)

/**
 * A maquina de estados da captura por voz. Nao conhece Android de proposito: quem
 * sabe se a permissao existe e a tela, que informa no toque, e assim a regra inteira
 * se prova sem emulador.
 *
 * O texto digitado no card mora no draft como `String`, nao como numero, porque
 * campo numerico precisa aceitar ficar vazio no meio da digitacao sem virar zero.
 */
class VoiceViewModel(
  private val transcriber: Transcriber,
  private val grammar: VoiceGrammar,
  private val events: EventRepository,
  private val reminders: ReminderRepository,
  private val clock: Clock,
  private val zone: ZoneId,
  private val recordWater: suspend (Event) -> Unit = { events.record(it) },
) : ViewModel() {

  private val _uiState = MutableStateFlow<VoiceUiState>(VoiceUiState.Idle)
  val uiState: StateFlow<VoiceUiState> = _uiState.asStateFlow()

  private var listenJob: Job? = null
  private var permanentlyDenied = false
  private var cupMl = DEFAULT_CUP_ML
  /** Toque duplo em Salvar chega antes de a escrita terminar, e gravaria o gasto duas vezes. */
  private var writing = false
  /** Tag da fala original, que o card nao edita e nao pode perder no caminho. */
  private var spokenTags: List<String> = emptyList()

  /** A tela informa se a permissao esta concedida; o ViewModel nao conhece Android. */
  fun onMicTap(hasPermission: Boolean) {
    if (!transcriber.isAvailable) {
      _uiState.value = VoiceUiState.Unavailable
      return
    }
    if (!hasPermission) {
      _uiState.value = VoiceUiState.NeedsPermission(permanentlyDenied)
      return
    }
    listen()
  }

  /**
   * `canAskAgain` e o `shouldShowRequestPermissionRationale` lido pela tela depois da
   * recusa: verdadeiro quando o dialogo ainda vai aparecer, falso quando o sistema parou
   * de mostrar.
   */
  fun onPermissionResult(granted: Boolean, canAskAgain: Boolean) {
    if (!granted) {
      permanentlyDenied = !canAskAgain
      _uiState.value = VoiceUiState.NeedsPermission(permanentlyDenied)
      return
    }
    listen()
  }

  /**
   * Sai da escuta e volta para Idle. Fora de escuta nao faz nada, senao sair da tela
   * para girar o aparelho apagaria o card ja preenchido.
   */
  fun cancel() {
    val state = _uiState.value
    if (state != VoiceUiState.Listening && state != VoiceUiState.Parsing) return
    listenJob?.cancel()
    listenJob = null
    _uiState.value = VoiceUiState.Idle
  }

  fun changeType(type: EventType) {
    val review = _uiState.value as? VoiceUiState.Review ?: return
    val draft = review.draft
    _uiState.value = review.copy(
      draft = draft.copy(
        type = type,
        amountText = if (type.hasAmount) draft.amountText else "",
        quantityText = if (type.hasQuantity) draft.quantityText else "",
        unit = type.defaultUnit,
      ),
      quantityError = null,
      titleError = null,
      whenError = null,
    )
  }

  fun editTitle(value: String) {
    val review = _uiState.value as? VoiceUiState.Review ?: return
    _uiState.value = review.copy(draft = review.draft.copy(title = value), titleError = null)
  }

  fun editAmount(value: String) {
    val review = _uiState.value as? VoiceUiState.Review ?: return
    _uiState.value = review.copy(draft = review.draft.copy(amountText = value), amountError = null)
  }

  fun editQuantity(value: String) {
    val review = _uiState.value as? VoiceUiState.Review ?: return
    _uiState.value = review.copy(draft = review.draft.copy(quantityText = value), quantityError = null)
  }

  fun editWhen(value: Instant) {
    val review = _uiState.value as? VoiceUiState.Review ?: return
    _uiState.value = review.copy(draft = review.draft.copy(occurredAt = value, dueSpoken = true), whenError = null)
  }

  fun save() {
    val review = _uiState.value as? VoiceUiState.Review ?: return
    if (writing) return
    val draft = review.draft
    val amountCents = if (draft.type.hasAmount) parseMoneyToCents(draft.amountText) else null
    // Valor preenchido e ilegivel salvava o evento sem valor, com o numero na tela.
    if (draft.type.hasAmount && draft.amountText.isNotBlank() && amountCents == null) {
      _uiState.value = review.copy(amountError = "Informe um valor entre R$ 0,01 e R$ 999.999,99.")
      return
    }
    val ctx = context()
    val weight = if (draft.type == EventType.WEIGHT) validateWeight(WeightInput(weightKg = draft.quantityText)) else null
    val day = draft.occurredAt.atZone(APP_ZONE).toLocalDate()
    val meal = if (draft.type == EventType.MEAL) validateMeal(MealInput(draft.title, day.toString()), ctx.now) else null
    val quantityError = weight?.let {
      it.fieldErrors["weight_kg"] ?: if (it.weightKg == null) "Informe um peso maior que zero." else null
    }
    val titleError = meal?.fieldErrors?.get("description")
    val whenError = if ((weight != null || meal != null) && day.isAfter(ctx.now.atZone(APP_ZONE).toLocalDate())) {
      "Informe um dia válido até hoje."
    } else null
    if (quantityError != null || titleError != null || whenError != null) {
      _uiState.value = review.copy(quantityError = quantityError, titleError = titleError, whenError = whenError)
      return
    }
    val quantity = if (weight != null) weight.weightKg else if (draft.type.hasQuantity) parseNumber(draft.quantityText) else null
    val isTask = draft.type == EventType.TASK
    val parsed =
      ParsedEvent(
        type = draft.type,
        confidence = draft.confidence ?: 0.0,
        // Tarefa registra o instante do registro, e o prazo combinado vai em metadata.due_on.
        occurredAt = if (isTask) ctx.now else draft.occurredAt,
        title = meal?.description ?: draft.title.takeIf { it.isNotBlank() },
        amountCents = amountCents,
        quantity = quantity,
        // Unidade sem quantidade e lixo no historico, entao as duas andam juntas.
        unit = draft.unit.takeIf { quantity != null },
        tags = spokenTags,
      )
    // A nota da gramatica nao sobrevive a edicao na mao: campo corrigido pela pessoa
    // nao tem confianca de maquina, e gravar 0.0 ali mentiria dizendo "entendi muito mal".
    val dueOn = if (isTask && draft.dueSpoken) draft.occurredAt.atZone(zone).toLocalDate() else null
    val event =
      parsed
        .toEvent(rawText = review.transcript, ctx = ctx)
        .copy(confidence = draft.confidence, metadata = dueOn?.let { mapOf(DUE_ON_KEY to it.toString()) } ?: emptyMap())
    writing = true
    viewModelScope.launch {
      try {
        if (event.type == EventType.WATER) recordWater(event) else events.record(event)
        _uiState.value = VoiceUiState.Saved(event.id, describe(event), undoable = false)
      } finally {
        writing = false
      }
    }
  }

  /** Descartar nao grava nem evento descartado: fala que nao virou registro nao e historico. */
  fun discard() {
    _uiState.value = VoiceUiState.Idle
  }

  fun undo() {
    val saved = _uiState.value as? VoiceUiState.Saved ?: return
    if (writing) return
    writing = true
    viewModelScope.launch {
      try {
        events.delete(saved.eventId)
        _uiState.value = VoiceUiState.Idle
      } finally {
        writing = false
      }
    }
  }

  /** Fecha a barra de desfazer sem apagar. A tela chama depois de cinco segundos. */
  fun dismissUndo() {
    if (_uiState.value is VoiceUiState.Saved) _uiState.value = VoiceUiState.Idle
  }

  private fun listen() {
    listenJob?.cancel()
    _uiState.value = VoiceUiState.Listening
    listenJob =
      viewModelScope.launch {
        val result = transcriber.transcribe()
        val failure = result.exceptionOrNull()
        if (failure != null) {
          reportFailure(failure)
          return@launch
        }
        _uiState.value = VoiceUiState.Parsing

        val spoken = result.getOrNull()?.text.orEmpty()
        cupMl = waterStep()
        val ctx = context()
        val parsed = if (spoken.isBlank()) null else grammar.parse(spoken, ctx)
        spokenTags = parsed?.tags ?: emptyList()

        when {
          parsed == null ->
            _uiState.value =
              VoiceUiState.Review(
                // O card abre em branco quanto a intencao, mas nao quanto ao texto:
                // obrigar a redigitar a frase que acabou de ser falada, com ela
                // visivel logo acima, e trabalho que o app estava evitando.
                draft =
                  EventDraft(
                    type = EventType.NOTE,
                    title = spoken,
                    occurredAt = ctx.now,
                    weak = setOf(ParsedField.TITLE),
                  ),
                transcript = spoken,
                understood = false,
              )
          // Copo de agua e contagem reversivel: parar para confirmar cada copo mataria
          // o uso, e o desfazer apaga o evento em vez de somar um negativo. Quantidade
          // ou hora incerta e a excecao: ai o atalho gravava chute sem ninguem ver.
          parsed.type == EventType.WATER && parsed.weakFields.isEmpty() -> {
            val event = parsed.toEvent(rawText = spoken, ctx = ctx)
            recordWater(event)
            _uiState.value = VoiceUiState.Saved(event.id, describe(event), undoable = true)
          }
          else ->
            _uiState.value =
              VoiceUiState.Review(draft = draftOf(parsed, ctx.now), transcript = spoken, understood = true)
        }
      }
  }

  private fun reportFailure(failure: Throwable) {
    _uiState.value =
      if (failure is VoiceFailure.Unavailable) VoiceUiState.Unavailable
      else VoiceUiState.Failed(failure.message ?: "Não foi possível ouvir agora")
  }

  /** O tamanho do copo vem do lembrete de agua, porque "um copo" nao tem tamanho fixo. */
  private suspend fun waterStep(): Double =
    reminders.observeAll().first().firstOrNull { it.kind == ReminderKind.WATER }?.stepQuantity ?: DEFAULT_CUP_ML

  private fun context(): ParseContext = ParseContext(now = clock.instant(), zone = zone, cupMl = cupMl)

  private fun draftOf(parsed: ParsedEvent, now: Instant): EventDraft =
    EventDraft(
      type = parsed.type,
      title = parsed.title.orEmpty(),
      amountText = formatCents(parsed.amountCents),
      quantityText = parsed.quantity?.let(::formatQuantity).orEmpty(),
      unit = parsed.unit,
      occurredAt = parsed.occurredAt ?: now,
      confidence = parsed.confidence,
      weak = parsed.weakFields,
      dueSpoken = parsed.occurredAt != null,
    )

  private fun describe(event: Event): String {
    val quantity = event.quantity
    if (quantity != null) {
      val unit = if (event.unit == "hour") "h" else event.unit.orEmpty()
      return "${formatQuantity(quantity)} $unit".trim()
    }
    return event.title?.takeIf { it.isNotBlank() } ?: event.type.label()
  }

  companion object {
    private const val DEFAULT_CUP_ML = 500.0

    fun factory(container: AppContainer, zone: ZoneId): ViewModelProvider.Factory = viewModelFactory {
      initializer {
        VoiceViewModel(
          transcriber = container.transcriber,
          grammar = container.grammar,
          events = container.events,
          reminders = container.reminders,
          clock = container.clock,
          zone = zone,
          recordWater = container.cupRecorder::recordWater,
        )
      }
    }
  }
}

/** Valor em reais vale para gasto e entrada; nos outros tipos o campo nem aparece. */
val EventType.hasAmount: Boolean
  get() = this == EventType.EXPENSE || this == EventType.INCOME

val EventType.hasQuantity: Boolean
  get() = this == EventType.WATER || this == EventType.MOOD || this == EventType.ENERGY || this == EventType.SLEEP || this == EventType.WEIGHT

/** Unidade fixa por tipo, para troca de tipo nao deixar unidade orfa no evento. */
val EventType.defaultUnit: String?
  get() =
    when (this) {
      EventType.WATER -> "ml"
      EventType.MOOD, EventType.ENERGY -> "scale5"
      EventType.SLEEP -> "hour"
      EventType.WEIGHT -> "kg"
      else -> null
    }

private val BrLocale = Locale.forLanguageTag("pt-BR")

private fun formatCents(cents: Long?): String =
  cents?.let { String.format(BrLocale, "%.2f", it / 100.0) } ?: ""

/** Texto vazio ou nao numerico vira nulo, nunca zero: zero e um valor que a pessoa nao disse. */
private fun parseNumber(text: String): Double? = text.trim().replace(',', '.').toDoubleOrNull()
