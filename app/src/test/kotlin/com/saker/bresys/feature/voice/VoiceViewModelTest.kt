package com.saker.bresys.feature.voice

import com.saker.bresys.core.data.EventRepository
import com.saker.bresys.core.data.Reminder
import com.saker.bresys.core.data.ReminderKind
import com.saker.bresys.core.data.ReminderLog
import com.saker.bresys.core.notify.CupRecorder
import com.saker.bresys.core.data.ReminderRepository
import com.saker.bresys.core.data.ReminderSchedule
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.hydration.WaterGoalRepository
import com.saker.bresys.core.voice.NormalizedText
import com.saker.bresys.core.voice.ParseContext
import com.saker.bresys.core.voice.ParsedEvent
import com.saker.bresys.core.voice.ParsedField
import com.saker.bresys.core.voice.Recognizer
import com.saker.bresys.core.voice.Transcription
import com.saker.bresys.core.voice.VoiceFailure
import com.saker.bresys.core.voice.VoiceGrammar
import com.saker.bresys.core.weather.WeatherCache
import com.saker.bresys.core.weather.WeatherCity
import com.saker.bresys.core.weather.WeatherPreferences
import com.saker.bresys.core.weather.WeatherState
import com.saker.bresys.feature.FakeEventRepository
import com.saker.bresys.feature.FakeReminderLogRepository
import com.saker.bresys.feature.FakeReminderRepository
import com.saker.bresys.feature.FakeTranscriber
import com.saker.bresys.feature.RecordingNotifier
import com.saker.bresys.feature.RecordingScheduler
import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Relogio fixo em quinta, 8 de outubro de 2026, 15h30 em Sao Paulo. Nenhum teste
 * aqui chama `Instant.now()`, senao "a hora vem do relogio injetado" passaria sem
 * provar nada.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class VoiceViewModelTest {

  private val zone = ZoneId.of("America/Sao_Paulo")
  private val now: Instant = LocalDateTime.of(2026, 10, 8, 15, 30).atZone(zone).toInstant()
  private val clock: Clock = Clock.fixed(now, zone)

  private val waterReminder =
    Reminder(
      id = "water",
      name = "Agua",
      kind = ReminderKind.WATER,
      schedule = ReminderSchedule(everyMinutes = 60),
      stepQuantity = 250.0,
      stepUnit = "ml",
      dailyTarget = 2_000.0,
    )

  @Before
  fun setUp() {
    Dispatchers.setMain(UnconfinedTestDispatcher())
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  private fun heard(phrase: String) = FakeTranscriber(Result.success(Transcription(phrase)))

  private val openWaterSlot =
    ReminderLog(
      id = "slot-a",
      reminderId = "water",
      scheduledAt = now.minusSeconds(600),
      firedAt = now.minusSeconds(590),
    )

  private fun viewModel(
    transcriber: FakeTranscriber,
    events: FakeEventRepository = FakeEventRepository(emptyList(), zone),
    reminders: FakeReminderRepository = FakeReminderRepository(listOf(waterReminder)),
    recordWater: (suspend (Event) -> Unit)? = null,
  ) =
    if (recordWater == null) VoiceViewModel(transcriber, VoiceGrammar(), events, reminders, clock, zone)
    else VoiceViewModel(transcriber, VoiceGrammar(), events, reminders, clock, zone, recordWater)

  private fun VoiceViewModel.review(): VoiceUiState.Review = uiState.value as VoiceUiState.Review

  private fun VoiceViewModel.saved(): VoiceUiState.Saved = uiState.value as VoiceUiState.Saved

  // Regra 1

  @Test
  fun `sem servico de reconhecimento a feature fica indisponivel e nao escuta`() = runTest {
    val transcriber = heard("bebi um copo").also { it.available = false }
    val model = viewModel(transcriber)

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()

    assertEquals(VoiceUiState.Unavailable, model.uiState.value)
    assertEquals(0, transcriber.calls)
  }

  // Regra 2

  @Test
  fun `sem permissao o estado pede permissao e nao escuta`() = runTest {
    val transcriber = heard("bebi um copo")
    val model = viewModel(transcriber)

    model.onMicTap(hasPermission = false)
    advanceUntilIdle()

    assertEquals(VoiceUiState.NeedsPermission(permanentlyDenied = false), model.uiState.value)
    assertEquals(0, transcriber.calls)
  }

  @Test
  fun `permissao concedida comeca a escutar`() = runTest {
    val transcriber = heard("gastei 32 reais no mercado")
    val model = viewModel(transcriber)

    model.onMicTap(hasPermission = false)
    model.onPermissionResult(granted = true, canAskAgain = true)
    advanceUntilIdle()

    assertEquals(1, transcriber.calls)
    assertTrue(model.uiState.value is VoiceUiState.Review)
  }

  @Test
  fun `primeira recusa ainda deixa pedir de novo`() = runTest {
    // No Android 13 a primeira recusa nao e definitiva: o dialogo volta no toque seguinte.
    // Tratar como definitiva mandava a pessoa para as configuracoes sem necessidade.
    val transcriber = heard("gastei 32 reais no mercado")
    val model = viewModel(transcriber)

    model.onMicTap(hasPermission = false)
    model.onPermissionResult(granted = false, canAskAgain = true)
    advanceUntilIdle()

    assertEquals(VoiceUiState.NeedsPermission(permanentlyDenied = false), model.uiState.value)
    assertEquals(0, transcriber.calls)
  }

  @Test
  fun `recusa sem chance de perguntar de novo vira bloqueio definitivo`() = runTest {
    val transcriber = heard("gastei 32 reais no mercado")
    val model = viewModel(transcriber)

    model.onMicTap(hasPermission = false)
    model.onPermissionResult(granted = false, canAskAgain = false)
    advanceUntilIdle()

    assertEquals(VoiceUiState.NeedsPermission(permanentlyDenied = true), model.uiState.value)
    assertEquals(0, transcriber.calls)
  }

  @Test
  fun `o bloqueio definitivo persiste no toque seguinte do microfone`() = runTest {
    val model = viewModel(heard("bebi um copo"))

    model.onPermissionResult(granted = false, canAskAgain = false)
    model.onMicTap(hasPermission = false)

    assertEquals(VoiceUiState.NeedsPermission(permanentlyDenied = true), model.uiState.value)
  }

  // Regra 3

  /**
   * Os dois portoes sao o unico jeito de provar a ordem: o StateFlow funde valor, e
   * com transcricao e lembrete instantaneos `Parsing` nunca chegaria a um coletor.
   */
  @Test
  fun `toque no microfone passa por ouvindo e interpretando antes do card`() = runTest {
    val mic = CompletableDeferred<Unit>()
    val cup = CompletableDeferred<Unit>()
    val transcriber = FakeTranscriber(Result.success(Transcription("gastei 32 reais no mercado")), gate = mic)
    val model =
      VoiceViewModel(
        transcriber,
        VoiceGrammar(),
        FakeEventRepository(emptyList(), zone),
        GatedReminderRepository(cup, listOf(waterReminder)),
        clock,
        zone,
      )

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()
    assertEquals(VoiceUiState.Listening, model.uiState.value)
    assertEquals(1, transcriber.calls)

    mic.complete(Unit)
    advanceUntilIdle()
    assertEquals(VoiceUiState.Parsing, model.uiState.value)

    cup.complete(Unit)
    advanceUntilIdle()
    assertTrue(model.uiState.value is VoiceUiState.Review)
  }

  // Regra 4

  @Test
  fun `transcricao vazia abre o card em branco e nao grava`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val model = viewModel(heard(""), events)

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()

    val review = model.review()
    assertFalse(review.understood)
    assertEquals(EventType.NOTE, review.draft.type)
    assertEquals("", review.transcript)
    assertTrue(events.events.value.isEmpty())
  }

  @Test
  fun `fala que a gramatica nao entende abre o card com o texto cru`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val model = viewModel(heard("o gato subiu no telhado"), events)

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()

    val review = model.review()
    assertFalse(review.understood)
    assertEquals(EventType.NOTE, review.draft.type)
    assertEquals("o gato subiu no telhado", review.transcript)
    assertEquals(now, review.draft.occurredAt)
    assertTrue(events.events.value.isEmpty())

    // Em branco e a intencao, nao o texto: redigitar a frase que esta na tela logo
    // acima e o trabalho que a feature existe para evitar.
    assertEquals("o gato subiu no telhado", review.draft.title)
    assertTrue(ParsedField.TITLE in review.draft.weak)
  }

  // Regra 5

  @Test
  fun `falha de reconhecimento vira aviso com o motivo`() = runTest {
    val transcriber = FakeTranscriber(Result.failure(VoiceFailure.Recognition(7, "rede caiu")))
    val model = viewModel(transcriber)

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()

    assertEquals(VoiceUiState.Failed("Falha ao ouvir: rede caiu"), model.uiState.value)
  }

  @Test
  fun `falha por servico ausente esconde a feature em vez de avisar`() = runTest {
    val transcriber = FakeTranscriber(Result.failure(VoiceFailure.Unavailable))
    val model = viewModel(transcriber)

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()

    assertEquals(VoiceUiState.Unavailable, model.uiState.value)
  }

  // Regra 6 e regra 11

  @Test
  fun `agua grava direto com o copo do lembrete e oferece desfazer`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val model = viewModel(heard("bebi um copo"), events)

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()

    val saved = model.saved()
    assertTrue(saved.undoable)
    val recorded = events.events.value.single()
    assertEquals(saved.eventId, recorded.id)
    assertEquals(EventType.WATER, recorded.type)
    assertEquals(EventSource.VOICE, recorded.source)
    assertEquals(EventStatus.CONFIRMED, recorded.status)
    assertEquals(250.0, recorded.quantity!!, 0.001)
    assertEquals("bebi um copo", recorded.rawText)
  }

  @Test
  fun `desfazer apaga o evento de agua e volta para o inicio`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val model = viewModel(heard("bebi um copo"), events)

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()
    model.undo()
    advanceUntilIdle()

    assertTrue(events.events.value.isEmpty())
    assertEquals(VoiceUiState.Idle, model.uiState.value)
  }

  @Test
  fun `fechar a barra de desfazer nao apaga o evento`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val model = viewModel(heard("bebi um copo"), events)

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()
    model.dismissUndo()
    advanceUntilIdle()

    assertEquals(1, events.events.value.size)
    assertEquals(VoiceUiState.Idle, model.uiState.value)
  }

  @Test
  fun `sem lembrete de agua o copo cai no padrao de meio litro`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val model = viewModel(heard("bebi um copo"), events, FakeReminderRepository())

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()

    assertEquals(500.0, events.events.value.single().quantity!!, 0.001)
  }

  @Test
  fun `agua por voz responde ao slot aberto e rearma o lembrete como o botao`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val reminders = FakeReminderRepository(listOf(waterReminder))
    val logs = FakeReminderLogRepository(listOf(openWaterSlot))
    val notifier = RecordingNotifier()
    val scheduler = RecordingScheduler()
    val recorder = CupRecorder(events, reminders, logs, notifier, scheduler, clock)
    val model = viewModel(heard("bebi um copo"), events, reminders, recorder::recordWater)

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()

    // Sem rearmar, o lembrete pausado por ignorados nunca mais dispara.
    assertEquals(listOf(waterReminder), scheduler.scheduled)
    assertEquals(listOf("water"), notifier.cancelled)
    assertEquals(model.saved().eventId, logs.logs.value.single().eventId)
    assertEquals(1, events.events.value.size)
  }

  @Test
  fun `agua com quantidade incerta abre o card em vez de gravar direto`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val model = viewModel(heard("bebi agua"), events)

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()

    val review = model.uiState.value as VoiceUiState.Review
    assertEquals(EventType.WATER, review.draft.type)
    assertTrue(ParsedField.QUANTITY in review.draft.weak)
    assertTrue(events.events.value.isEmpty())
  }

  @Test
  fun `agua salva pelo card tambem passa pelo registro de copo`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val reminders = FakeReminderRepository(listOf(waterReminder))
    val scheduler = RecordingScheduler()
    val recorder = CupRecorder(events, reminders, FakeReminderLogRepository(), RecordingNotifier(), scheduler, clock)
    val model = viewModel(heard("bebi agua"), events, reminders, recorder::recordWater)

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()
    model.save()
    advanceUntilIdle()

    assertEquals(listOf(waterReminder), scheduler.scheduled)
    assertEquals(1, events.events.value.size)
  }

  @Test
  fun `valor com milhar digitado no card vira os centavos certos`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val model = viewModel(heard("gastei 32 reais no mercado"), events)

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()
    model.editAmount("1.234,56")
    model.save()
    advanceUntilIdle()

    assertEquals(123_456L, events.events.value.single().amountCents)
  }

  @Test
  fun `valor ilegivel no card nao salva e avisa no campo`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val model = viewModel(heard("gastei 32 reais no mercado"), events)

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()
    model.editAmount("1.234")
    model.save()
    advanceUntilIdle()

    val review = model.uiState.value as VoiceUiState.Review
    assertTrue(review.amountError != null)
    assertTrue(events.events.value.isEmpty())

    model.editAmount("1234")
    assertNull((model.uiState.value as VoiceUiState.Review).amountError)
  }

  // Regra 7 e regra 13

  @Test
  fun `salvar grava o card com origem de voz, texto cru e a hora do relogio`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val model = viewModel(heard("gastei 32 reais no mercado"), events)

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()

    val review = model.review()
    assertTrue(review.understood)
    assertEquals(EventType.EXPENSE, review.draft.type)
    assertEquals("mercado", review.draft.title)

    model.save()
    advanceUntilIdle()

    val recorded = events.events.value.single()
    assertEquals(EventType.EXPENSE, recorded.type)
    assertEquals(EventSource.VOICE, recorded.source)
    assertEquals(EventStatus.PENDING, recorded.status)
    assertEquals(3_200L, recorded.amountCents)
    assertEquals("mercado", recorded.title)
    assertEquals("gastei 32 reais no mercado", recorded.rawText)
    assertEquals(now, recorded.occurredAt)
    assertFalse(model.saved().undoable)
  }

  @Test
  fun `campo fraco chega ao card para abrir em foco`() = runTest {
    val model = viewModel(heard("comprei pao ontem de manha"))

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()

    assertTrue(ParsedField.AMOUNT in model.review().draft.weak)
  }

  @Test
  fun `titulo editado no card vai para o evento`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val model = viewModel(heard("gastei 32 reais no mercado"), events)

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()
    model.editTitle("feira da esquina")
    model.editAmount("10,50")
    model.editWhen(now.minusSeconds(3_600))
    model.save()
    advanceUntilIdle()

    val recorded = events.events.value.single()
    assertEquals("feira da esquina", recorded.title)
    assertEquals(1_050L, recorded.amountCents)
    assertEquals(now.minusSeconds(3_600), recorded.occurredAt)
  }

  @Test
  fun `dois toques em salvar gravam um evento so`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val gate = CompletableDeferred<Unit>()
    val model =
      VoiceViewModel(
        heard("gastei 32 reais no mercado"),
        VoiceGrammar(),
        SlowRecordRepository(events, gate),
        FakeReminderRepository(listOf(waterReminder)),
        clock,
        zone,
      )

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()
    model.save()
    model.save()
    gate.complete(Unit)
    advanceUntilIdle()

    assertEquals(1, events.events.value.size)
  }

  // Regra 8

  @Test
  fun `descartar nao grava nada e volta para o inicio`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val model = viewModel(heard("gastei 32 reais no mercado"), events)

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()
    model.discard()
    advanceUntilIdle()

    assertTrue(events.events.value.isEmpty())
    assertEquals(VoiceUiState.Idle, model.uiState.value)
  }

  // Regra 9

  @Test
  fun `trocar gasto por humor limpa o valor em reais`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val model = viewModel(heard("gastei 32 reais no mercado"), events)

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()
    model.changeType(EventType.MOOD)
    advanceUntilIdle()

    assertEquals("", model.review().draft.amountText)

    model.save()
    advanceUntilIdle()

    val recorded = events.events.value.single()
    assertEquals(EventType.MOOD, recorded.type)
    assertNull(recorded.amountCents)
  }

  @Test
  fun `trocar humor por gasto limpa a quantidade da escala`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val model = viewModel(heard("to bem hoje"), events)

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()
    assertEquals(EventType.MOOD, model.review().draft.type)

    model.changeType(EventType.EXPENSE)
    model.save()
    advanceUntilIdle()

    val recorded = events.events.value.single()
    assertEquals(EventType.EXPENSE, recorded.type)
    assertNull(recorded.quantity)
  }

  @Test
  fun `trocar o tipo do card para energia define a unidade scale5 e grava a quantidade`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val model = viewModel(heard("gastei 32 reais no mercado"), events)

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()
    model.changeType(EventType.ENERGY)

    assertEquals("scale5", model.review().draft.unit)

    model.editQuantity("2")
    model.save()
    advanceUntilIdle()

    val recorded = events.events.value.single()
    assertEquals(EventType.ENERGY, recorded.type)
    assertEquals(2.0, recorded.quantity!!, 0.0)
    assertEquals("scale5", recorded.unit)
    assertNull(recorded.amountCents)
  }

  // Regra 10

  @Test
  fun `valor em branco nao vira zero no evento`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val model = viewModel(heard("gastei 32 reais no mercado"), events)

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()
    model.editAmount("doze reais")
    model.editAmount("")
    model.save()
    advanceUntilIdle()

    assertNull(events.events.value.single().amountCents)
  }

  @Test
  fun `quantidade em branco nao vira zero no evento`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val model = viewModel(heard("to bem hoje"), events)

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()
    model.editQuantity("")
    model.save()
    advanceUntilIdle()

    assertNull(events.events.value.single().quantity)
  }

  // Sono por voz

  @Test
  fun `salvar o card de sono grava as horas com a unidade hour e mostra h na barra`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val model = viewModel(heard("dormi sete horas e meia"), events)

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()

    val draft = model.review().draft
    assertEquals(EventType.SLEEP, draft.type)
    assertEquals("7,5", draft.quantityText)
    assertEquals("hour", draft.unit)

    model.save()
    advanceUntilIdle()

    val recorded = events.events.value.single()
    assertEquals(EventType.SLEEP, recorded.type)
    assertEquals(7.5, recorded.quantity!!, 0.0)
    assertEquals("hour", recorded.unit)
    assertEquals("7,5 h", model.saved().label)
  }

  @Test
  fun `salvar o card de sono preserva sete horas e quinze minutos`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val model = viewModel(heard("dormi sete horas e quinze minutos"), events)

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()

    val draft = model.review().draft
    assertEquals(EventType.SLEEP, draft.type)
    assertEquals("7,25", draft.quantityText)
    assertEquals("hour", draft.unit)
    assertTrue(events.events.value.isEmpty())

    model.save()
    advanceUntilIdle()

    val recorded = events.events.value.single()
    assertEquals(EventType.SLEEP, recorded.type)
    assertEquals(7.25, recorded.quantity!!, 0.0)
    assertEquals("hour", recorded.unit)
    assertEquals("7,25 h", model.saved().label)
  }

  @Test
  fun `trocar humor por sono mantem o numero digitado e troca a unidade para hour`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val model = viewModel(heard("to bem hoje"), events)

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()
    model.editQuantity("7")
    model.changeType(EventType.SLEEP)

    assertEquals("7", model.review().draft.quantityText)
    assertEquals("hour", model.review().draft.unit)

    model.save()
    advanceUntilIdle()

    val recorded = events.events.value.single()
    assertEquals(EventType.SLEEP, recorded.type)
    assertEquals(7.0, recorded.quantity!!, 0.0)
    assertEquals("hour", recorded.unit)
  }

  @Test
  fun `trocar sono por nota limpa a quantidade e a unidade`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val model = viewModel(heard("dormi 6 horas"), events)

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()
    assertEquals("6", model.review().draft.quantityText)

    model.changeType(EventType.NOTE)
    assertEquals("", model.review().draft.quantityText)
    assertNull(model.review().draft.unit)

    model.save()
    advanceUntilIdle()

    val recorded = events.events.value.single()
    assertEquals(EventType.NOTE, recorded.type)
    assertNull(recorded.quantity)
    assertNull(recorded.unit)
  }

  @Test
  fun `horas de sono em branco nao viram zero nem deixam unidade orfa`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val model = viewModel(heard("dormi 6 horas"), events)

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()
    model.editQuantity("")
    model.save()
    advanceUntilIdle()

    val recorded = events.events.value.single()
    assertNull(recorded.quantity)
    assertNull(recorded.unit)
  }

  // Tarefa por voz

  @Test
  fun `tarefa com dia falado grava o agora em occurredAt e o dia em due_on`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val model = viewModel(heard("preciso comprar pao amanha"), events)

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()
    assertEquals(EventType.TASK, model.review().draft.type)
    assertTrue(model.review().draft.dueSpoken)

    model.save()
    advanceUntilIdle()

    val recorded = events.events.value.single()
    assertEquals(EventType.TASK, recorded.type)
    assertEquals(EventStatus.PENDING, recorded.status)
    assertEquals(now, recorded.occurredAt)
    assertEquals(mapOf("due_on" to "2026-10-09"), recorded.metadata)
  }

  @Test
  fun `amanha as 9 guarda so o dia e descarta a hora`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val model = viewModel(heard("preciso comprar pao amanha as 9"), events)

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()
    model.save()
    advanceUntilIdle()

    val recorded = events.events.value.single()
    assertEquals(now, recorded.occurredAt)
    assertEquals("2026-10-09", recorded.metadata["due_on"])
  }

  @Test
  fun `so a hora dita vale hoje como prazo`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val model = viewModel(heard("preciso comprar pao as 9"), events)

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()
    model.save()
    advanceUntilIdle()

    assertEquals("2026-10-08", events.events.value.single().metadata["due_on"])
  }

  @Test
  fun `tarefa sem dia falado nao grava prazo`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val model = viewModel(heard("preciso comprar pilha"), events)

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()
    assertFalse(model.review().draft.dueSpoken)

    model.save()
    advanceUntilIdle()

    val recorded = events.events.value.single()
    assertEquals(EventType.TASK, recorded.type)
    assertEquals(now, recorded.occurredAt)
    assertTrue(recorded.metadata.isEmpty())
  }

  @Test
  fun `escolher a data no card de tarefa sem dia falado grava o prazo escolhido`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val model = viewModel(heard("preciso comprar pilha"), events)

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()
    model.editWhen(now.plusSeconds(3 * 86_400))
    assertTrue(model.review().draft.dueSpoken)
    model.save()
    advanceUntilIdle()

    val recorded = events.events.value.single()
    assertEquals(now, recorded.occurredAt)
    assertEquals("2026-10-11", recorded.metadata["due_on"])
  }

  @Test
  fun `trocar tarefa por nota solta o prazo e mantem a data escolhida`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val model = viewModel(heard("preciso comprar pao amanha"), events)

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()
    val spoken = model.review().draft.occurredAt
    model.changeType(EventType.NOTE)
    model.save()
    advanceUntilIdle()

    val recorded = events.events.value.single()
    assertEquals(EventType.NOTE, recorded.type)
    assertEquals(spoken, recorded.occurredAt)
    assertTrue(recorded.metadata.isEmpty())
  }

  @Test
  fun `card em branco convertido em tarefa nao grava prazo`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val model = viewModel(heard("o gato subiu no telhado"), events)

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()
    model.changeType(EventType.TASK)
    model.save()
    advanceUntilIdle()

    val recorded = events.events.value.single()
    assertEquals(EventType.TASK, recorded.type)
    assertEquals(now, recorded.occurredAt)
    assertTrue(recorded.metadata.isEmpty())
  }

  @Test
  fun `peso exige decimal positivo e editar quantidade limpa o erro`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val model = viewModel(heard("o gato subiu no telhado"), events)
    model.onMicTap(hasPermission = true)
    advanceUntilIdle()
    model.changeType(EventType.WEIGHT)
    assertTrue(EventType.WEIGHT.hasQuantity)
    assertEquals("kg", model.review().draft.unit)

    for (invalid in listOf("", " ", "0", "-1", "NaN", "Infinity", "1e2", "abc")) {
      model.editQuantity(invalid)
      assertNull(model.review().quantityError)
      model.save()
      advanceUntilIdle()
      assertTrue(model.review().quantityError != null)
      assertTrue(events.events.value.isEmpty())
    }
    model.editWhen(now.plusSeconds(86400))
    model.save()
    model.editTitle("Peso")
    assertTrue(model.review().quantityError != null)
    assertTrue(model.review().whenError != null)
    model.editQuantity("82,5")
    assertNull(model.review().quantityError)
    assertTrue(model.review().whenError != null)
    model.editWhen(now)
    assertNull(model.review().whenError)
    model.save()
    advanceUntilIdle()
    val recorded = events.events.value.single()
    assertEquals(82.5, recorded.quantity!!, 0.0)
    assertEquals("kg", recorded.unit)
    assertEquals(EventStatus.PENDING, recorded.status)
  }

  @Test
  fun `refeicao exige descricao e preserva acentos e quebra de linha`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val model = viewModel(heard("o gato subiu no telhado"), events)
    model.onMicTap(hasPermission = true)
    advanceUntilIdle()
    model.changeType(EventType.MEAL)
    model.editTitle(" \n ")
    model.save()
    advanceUntilIdle()
    assertEquals("Descreva a refeição.", model.review().titleError)
    assertTrue(events.events.value.isEmpty())

    model.editTitle("  Arroz, feijão\ne salada  ")
    assertNull(model.review().titleError)
    model.editQuantity("82")
    model.save()
    advanceUntilIdle()
    val recorded = events.events.value.single()
    assertEquals("Arroz, feijão\ne salada", recorded.title)
    assertEquals(EventStatus.PENDING, recorded.status)
    assertNull(recorded.quantity)
    assertNull(recorded.unit)
    assertNull(recorded.amountCents)
  }

  @Test
  fun `peso e refeicao recusam amanha mas aceitam hora posterior de hoje no fuso local`() = runTest {
    for (type in listOf(EventType.WEIGHT, EventType.MEAL)) {
      val events = FakeEventRepository(emptyList(), zone)
      val model = viewModel(heard("o gato subiu no telhado"), events)
      model.onMicTap(hasPermission = true)
      advanceUntilIdle()
      model.changeType(type)
      model.editQuantity("82,5")
      model.editWhen(now.atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant())
      model.save()
      advanceUntilIdle()
      assertEquals("Informe um dia válido até hoje.", model.review().whenError)
      assertTrue(events.events.value.isEmpty())

      val lateToday = now.atZone(zone).toLocalDate().atTime(23, 30).atZone(zone).toInstant()
      model.editWhen(lateToday)
      assertNull(model.review().whenError)
      model.save()
      advanceUntilIdle()
      assertEquals(lateToday, events.events.value.single().occurredAt)
    }
  }

  @Test
  fun `trocar peso por refeicao e voltar exige preencher peso de novo e limpa erros`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val model = viewModel(heard("o gato subiu no telhado"), events)
    model.onMicTap(hasPermission = true)
    advanceUntilIdle()
    model.changeType(EventType.WEIGHT)
    model.editQuantity("82,5")
    model.editWhen(now.plusSeconds(86400))
    model.save()
    assertTrue(model.review().whenError != null)
    model.changeType(EventType.MEAL)
    assertEquals("", model.review().draft.quantityText)
    assertNull(model.review().draft.unit)
    assertNull(model.review().whenError)
    assertFalse(EventType.MEAL.hasQuantity)
    model.editTitle("")
    model.save()
    assertTrue(model.review().titleError != null)
    model.changeType(EventType.WEIGHT)
    assertNull(model.review().titleError)
    assertEquals("kg", model.review().draft.unit)
    model.editWhen(now)
    model.save()
    advanceUntilIdle()
    assertTrue(model.review().quantityError != null)
    assertTrue(events.events.value.isEmpty())
  }

  @Test
  fun `tipos do corpo preservam fala tags confianca e mapeamento pendente sem atalho da agua`() = runTest {
    val raw = "Registre meu almoço"
    val parsed = ParsedEvent(EventType.NOTE, confidence = 0.75, title = "almoço", tags = listOf("corpo"))
    val recognizer = object : Recognizer {
      override val type = EventType.NOTE
      override fun recognize(text: NormalizedText, ctx: ParseContext): ParsedEvent = parsed
    }
    for (type in listOf(EventType.WEIGHT, EventType.MEAL)) {
      val events = FakeEventRepository(emptyList(), zone)
      val model = VoiceViewModel(heard(raw), VoiceGrammar(listOf(recognizer)), events,
        FakeReminderRepository(), clock, zone, recordWater = { error("Não é um copo de água") })
      model.onMicTap(hasPermission = true)
      advanceUntilIdle()
      model.changeType(type)
      model.editQuantity("82,5")
      model.save()
      model.save()
      advanceUntilIdle()
      val recorded = events.events.value.single()
      assertEquals(type, recorded.type)
      assertEquals(EventSource.VOICE, recorded.source)
      assertEquals(EventStatus.PENDING, recorded.status)
      assertEquals(raw, recorded.rawText)
      assertEquals(parsed.tags, recorded.tags)
      assertEquals(parsed.confidence, recorded.confidence!!, 0.0)
      assertNull(recorded.dedupeKey)
      assertFalse(model.saved().undoable)
    }
  }

  @Test
  fun `descartar peso ou refeicao nao cria evento`() = runTest {
    for (type in listOf(EventType.WEIGHT, EventType.MEAL)) {
      val events = FakeEventRepository(emptyList(), zone)
      val model = viewModel(heard("o gato subiu no telhado"), events)
      model.onMicTap(hasPermission = true)
      advanceUntilIdle()
      model.changeType(type)
      model.editQuantity("82,5")
      model.discard()
      model.save()
      advanceUntilIdle()
      assertEquals(VoiceUiState.Idle, model.uiState.value)
      assertTrue(events.events.value.isEmpty())
    }
  }

  @Test
  fun `salvar duas vezes durante a escrita grava um unico peso ou refeicao`() = runTest {
    for (type in listOf(EventType.WEIGHT, EventType.MEAL)) {
      val events = FakeEventRepository(emptyList(), zone)
      val gate = CompletableDeferred<Unit>()
      val model = VoiceViewModel(heard("o gato subiu no telhado"), VoiceGrammar(),
        SlowRecordRepository(events, gate), FakeReminderRepository(), clock, zone)
      model.onMicTap(hasPermission = true)
      advanceUntilIdle()
      model.changeType(type)
      model.editQuantity("82,5")
      model.save()
      model.save()
      assertTrue(events.events.value.isEmpty())
      gate.complete(Unit)
      advanceUntilIdle()
      assertEquals(1, events.events.value.size)
    }
  }

  @Test
  fun `peso de voz nao altera meta de agua ate confirmar explicitamente`() = runTest {
    val events = FakeEventRepository(emptyList(), zone)
    val reminders = FakeReminderRepository(listOf(waterReminder))
    val city = WeatherCity(10, "São Carlos", "São Paulo", "Brasil", -22.01, -47.89, zone.id)
    val cache = WeatherCache(city.id, now.atZone(zone).toLocalDate(), 25.0, now)
    val goal = WaterGoalRepository(events, reminders, flowOf(WeatherPreferences(city, cache)),
      flowOf(WeatherState(online = true)), { WeatherState(online = true) }, clock)
    val model = viewModel(heard("o gato subiu no telhado"), events, reminders)
    model.onMicTap(hasPermission = true)
    advanceUntilIdle()
    model.changeType(EventType.WEIGHT)
    model.editQuantity("80")
    model.save()
    advanceUntilIdle()
    assertEquals(2000.0, goal.readSnapshot().goal.effectiveMl!!, 0.0)
    assertNull(goal.readSnapshot().lastWeight)
    events.confirm(events.events.value.single().id)
    assertEquals(2800.0, goal.readSnapshot().goal.effectiveMl!!, 0.0)
  }

  // Regra 12

  @Test
  fun `cancelar durante a escuta volta para o inicio e solta o microfone`() = runTest {
    val gate = CompletableDeferred<Unit>()
    val transcriber = FakeTranscriber(Result.success(Transcription("gastei 32 reais no mercado")), gate = gate)
    val events = FakeEventRepository(emptyList(), zone)
    val model = viewModel(transcriber, events)

    model.onMicTap(hasPermission = true)
    advanceUntilIdle()
    assertEquals(VoiceUiState.Listening, model.uiState.value)

    model.cancel()
    advanceUntilIdle()
    assertEquals(VoiceUiState.Idle, model.uiState.value)

    // A escuta cancelada nao volta mesmo quando a transcricao termina depois.
    gate.complete(Unit)
    advanceUntilIdle()
    assertEquals(VoiceUiState.Idle, model.uiState.value)
    assertTrue(events.events.value.isEmpty())
  }
}

/** Escrita que so termina depois do portao, para o segundo toque chegar durante a primeira. */
private class SlowRecordRepository(
  private val delegate: FakeEventRepository,
  private val gate: CompletableDeferred<Unit>,
) : EventRepository by delegate {

  override suspend fun record(event: Event): String {
    gate.await()
    return delegate.record(event)
  }
}

/** Lembrete que so responde depois do portao, para a fase de interpretar ficar visivel. */
private class GatedReminderRepository(
  private val gate: CompletableDeferred<Unit>,
  private val all: List<Reminder>,
) : ReminderRepository {

  override fun observeAll(): Flow<List<Reminder>> = flow {
    gate.await()
    emit(all)
  }

  override fun observeEnabled(): Flow<List<Reminder>> = observeAll()

  override suspend fun byId(id: String): Reminder? = all.firstOrNull { it.id == id }

  override suspend fun upsert(reminder: Reminder): String = reminder.id

  override suspend fun setEnabled(id: String, enabled: Boolean) = Unit

  override suspend fun delete(id: String) = Unit
}
