package com.saker.bresys.feature.voice

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.data.ReminderKind
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.ui.SectionCard
import com.saker.bresys.core.ui.formatQuantity
import com.saker.bresys.core.ui.label
import com.saker.bresys.core.voice.NormalizedText
import com.saker.bresys.core.voice.NumberMatch
import com.saker.bresys.core.voice.NumberParser
import com.saker.bresys.core.voice.ParseContext
import com.saker.bresys.core.voice.ParsedEvent
import com.saker.bresys.core.voice.VoiceGrammar
import com.saker.bresys.core.voice.WhenMatch
import com.saker.bresys.core.voice.WhenParser
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Laboratorio de frase: digita, interpreta, e ve onde a gramatica se perdeu.
 *
 * Existe porque reconhecimento de fala erra na vida real de um jeito que teste
 * unitario nao pega, e o material util para ajustar padrao e a frase crua que
 * errou. Nada daqui vira registro: a tela nao conhece `EventRepository`.
 *
 * Os trechos consumidos vem de chamar `NumberParser` e `WhenParser` por fora. O
 * `ParsedEvent` nao guarda posicao de proposito, entao o laboratorio refaz a
 * extracao em vez de inventar um campo no tipo que o app todo carrega.
 */
@Composable
fun GrammarLabScreen(container: AppContainer, modifier: Modifier = Modifier) {
  val reminders by
    container.reminders.observeAll().collectAsStateWithLifecycle(initialValue = emptyList())
  val cupMl = reminders.firstOrNull { it.kind == ReminderKind.WATER }?.stepQuantity ?: DEFAULT_CUP_ML

  var input by rememberSaveable { mutableStateOf("") }
  var result by remember { mutableStateOf<LabResult?>(null) }

  Column(
    modifier = modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    SectionCard(title = "Laboratório de frase") {
      Text(
        text =
          "Escreva a frase que o microfone entendeu errado e veja o que a gramática fez com " +
            "ela. Nada aqui é gravado.",
        style = MaterialTheme.typography.bodyMedium,
      )
      OutlinedTextField(
        value = input,
        onValueChange = { input = it },
        label = { Text("Frase") },
        modifier = Modifier.fillMaxWidth(),
      )
      Text(
        text = "Copo considerado: ${formatQuantity(cupMl)} ml.",
        style = MaterialTheme.typography.bodySmall,
      )
      Button(
        onClick = { result = interpret(input, container.grammar, container.clock.instant(), cupMl) },
        enabled = input.isNotBlank(),
      ) {
        Text("Interpretar")
      }
    }

    result?.let { current ->
      TextCard(current)
      ChosenCard(current)
      SpanCard(current)
      AttemptsCard(current)
    }
  }
}

private const val DEFAULT_CUP_ML = 500.0

private val BrLocale = Locale.forLanguageTag("pt-BR")
private val MomentFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm", BrLocale)

/** O que uma interpretacao devolveu, congelado no toque de Interpretar. */
private data class LabResult(
  val text: NormalizedText,
  val chosen: ParsedEvent?,
  val attempts: List<ParsedEvent>,
  val numbers: List<NumberMatch>,
  val whenMatch: WhenMatch?,
)

/**
 * O relogio chega pronto em vez de ser lido aqui para a interpretacao inteira usar
 * o mesmo instante, o mesmo que o `VoiceViewModel` faz com o `ParseContext`.
 */
private fun interpret(
  raw: String,
  grammar: VoiceGrammar,
  now: Instant,
  cupMl: Double,
): LabResult {
  val text = NormalizedText.of(raw)
  val ctx = ParseContext(now = now, zone = APP_ZONE, cupMl = cupMl)
  return LabResult(
    text = text,
    chosen = grammar.parse(text, ctx),
    attempts = grammar.explain(text, ctx),
    numbers = NumberParser.parse(text),
    whenMatch = WhenParser.parse(text, ctx),
  )
}

/**
 * Original e normalizado lado a lado. O padrao casa no normalizado, e ver a
 * diferenca explica metade dos erros.
 */
@Composable
private fun TextCard(result: LabResult) {
  SectionCard(title = "Texto") {
    LabRow(label = "Original", value = result.text.raw)
    LabRow(label = "Normalizado", value = result.text.value)
  }
}

@Composable
private fun ChosenCard(result: LabResult) {
  val chosen = result.chosen
  SectionCard(title = "Intenção") {
    if (chosen == null) {
      Text(text = "Não entendi.", style = MaterialTheme.typography.bodyLarge)
      Text(
        text =
          "O roteador recusou a frase: nenhuma tentativa chegou a " +
            "${formatConfidence(VoiceGrammar.MIN_CONFIDENCE)} de confiança. As notas de cada " +
            "reconhecedor estão abaixo.",
        style = MaterialTheme.typography.bodySmall,
      )
      return@SectionCard
    }

    LabRow(label = "Escolhida", value = chosen.type.label())
    LabRow(label = "Confiança", value = formatConfidence(chosen.confidence))
    LabRow(label = "Valor", value = chosen.amountCents?.let(::formatCents) ?: VAZIO)
    LabRow(label = "Quantidade", value = chosen.quantity?.let(::formatQuantity) ?: VAZIO)
    LabRow(label = "Unidade", value = chosen.unit ?: VAZIO)
    LabRow(label = "Título", value = chosen.title?.takeIf { it.isNotBlank() } ?: VAZIO)
    LabRow(label = "Data", value = chosen.occurredAt?.let(::formatMoment) ?: "agora (nulo)")
    LabRow(
      label = "Tags",
      value = chosen.tags.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: VAZIO,
    )
    LabRow(
      label = "Campos fracos",
      value =
        chosen.weakFields.takeIf { it.isNotEmpty() }?.joinToString(", ") { it.name } ?: "nenhum",
    )
  }
}

/** Os trechos que cada extrator consumiu, com as posicoes no texto normalizado. */
@Composable
private fun SpanCard(result: LabResult) {
  SectionCard(title = "Trechos consumidos") {
    Text(
      text = "Posições no texto normalizado. É o que os extratores acham chamados por fora, e " +
        "um reconhecedor pode ter descartado parte disso.",
      style = MaterialTheme.typography.bodySmall,
    )
    if (result.numbers.isEmpty()) {
      Text(text = "NumberParser: nenhum número.", style = MaterialTheme.typography.bodyMedium)
    } else {
      result.numbers.forEachIndexed { index, match ->
        LabRow(
          label = "Número ${index + 1}",
          value =
            "${formatQuantity(match.value)} em [${match.start}, ${match.end}) " +
              "\"${result.text.slice(match.start, match.end)}\"" +
              if (match.isCurrency) ", moeda" else "",
        )
      }
    }

    val whenMatch = result.whenMatch
    if (whenMatch == null) {
      Text(text = "WhenParser: nenhuma data.", style = MaterialTheme.typography.bodyMedium)
    } else {
      LabRow(
        label = "Data",
        value =
          "${formatMoment(whenMatch.instant)} em [${whenMatch.start}, ${whenMatch.end}) " +
            "\"${result.text.slice(whenMatch.start, whenMatch.end)}\"",
      )
      LabRow(label = "Futuro", value = if (whenMatch.isFuture) "sim" else "não")
      LabRow(label = "Fraca", value = if (whenMatch.weak) "sim" else "não")
    }
  }
}

/**
 * A nota de todo reconhecedor que casou, inclusive a recusada, que e justamente o
 * numero que serve para ajustar padrao.
 */
@Composable
private fun AttemptsCard(result: LabResult) {
  SectionCard(title = "Confiança por reconhecedor") {
    if (result.attempts.isEmpty()) {
      Text(
        text = "Nenhum gatilho casou: nenhum reconhecedor chegou a propor interpretação.",
        style = MaterialTheme.typography.bodyMedium,
      )
      return@SectionCard
    }
    result.attempts.forEach { attempt ->
      LabRow(
        label = attempt.type.label(),
        value =
          formatConfidence(attempt.confidence) +
            if (attempt.confidence < VoiceGrammar.MIN_CONFIDENCE) " (recusada)" else "",
      )
    }
  }
}

@Composable
private fun LabRow(label: String, value: String) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalAlignment = Alignment.Top,
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelLarge,
      modifier = Modifier.weight(0.35f),
    )
    Text(text = value, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(0.65f))
  }
}

private const val VAZIO = "nulo"

private fun formatConfidence(value: Double): String = String.format(BrLocale, "%.2f", value)

private fun formatCents(cents: Long): String = String.format(BrLocale, "R$ %.2f", cents / 100.0)

private fun formatMoment(instant: Instant): String =
  instant.atZone(APP_ZONE).format(MomentFormatter)
