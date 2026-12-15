package com.saker.bresys.feature.voice

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.ui.SectionCard
import com.saker.bresys.core.ui.formatHour
import com.saker.bresys.core.ui.label
import com.saker.bresys.core.voice.ParsedField
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

private val DateLabel: DateTimeFormatter =
  DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.forLanguageTag("pt-BR"))

/**
 * O card que a pessoa confere antes de salvar. O texto transcrito fica visível junto
 * dos campos de propósito: sem ele não há como saber se o erro foi da fala ou da
 * gramática.
 */
@Composable
fun ConfirmationCard(
  review: VoiceUiState.Review,
  onChangeType: (EventType) -> Unit,
  onEditTitle: (String) -> Unit,
  onEditAmount: (String) -> Unit,
  onEditQuantity: (String) -> Unit,
  onEditWhen: (Instant) -> Unit,
  onSave: () -> Unit,
  onDiscard: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val draft = review.draft
  var pickingDate by remember { mutableStateOf(false) }
  var pickingTime by remember { mutableStateOf(false) }

  SectionCard(title = if (review.understood) "Confira antes de salvar" else "Não entendi a fala", modifier = modifier) {
    Text(
      text = if (review.transcript.isBlank()) "Nada foi ouvido." else "Você disse: ${review.transcript}",
      style = MaterialTheme.typography.bodyMedium,
    )
    if (!review.understood) {
      Text(
        text = "O card abriu em branco. Escolha o tipo e preencha o que importa.",
        style = MaterialTheme.typography.bodySmall,
      )
    }

    Row(
      modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      EventType.entries.forEach { type ->
        FilterChip(
          selected = draft.type == type,
          onClick = { onChangeType(type) },
          label = { Text(type.label()) },
        )
      }
    }

    DraftField(
      label = "Título",
      value = draft.title,
      resetKey = draft.type,
      weak = ParsedField.TITLE in draft.weak,
      keyboardType = KeyboardType.Text,
      onValueChange = onEditTitle,
    )
    review.titleError?.let { Text(it, color = MaterialTheme.colorScheme.error) }

    if (draft.type.hasAmount) {
      DraftField(
        label = "Valor em reais",
        value = draft.amountText,
        resetKey = draft.type,
        weak = ParsedField.AMOUNT in draft.weak,
        keyboardType = KeyboardType.Decimal,
        onValueChange = onEditAmount,
      )
      review.amountError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }

    if (draft.type.hasQuantity) {
      DraftField(
        label =
          when (draft.type) {
            EventType.MOOD -> "Humor de 1 a 5"
            EventType.ENERGY -> "Energia de 1 a 5"
            EventType.SLEEP -> "Horas dormidas"
            EventType.WEIGHT -> "Peso em kg"
            else -> "Quantidade em ${draft.unit ?: "ml"}"
          },
        value = draft.quantityText,
        resetKey = draft.type,
        weak = ParsedField.QUANTITY in draft.weak,
        keyboardType = KeyboardType.Decimal,
        onValueChange = onEditQuantity,
      )
      review.quantityError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }

    if (draft.type == EventType.TASK) {
      Text(text = "Prazo da tarefa", style = MaterialTheme.typography.labelLarge)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      OutlinedButton(onClick = { pickingDate = true }) {
        Text(draft.occurredAt.atZone(APP_ZONE).toLocalDate().format(DateLabel))
      }
      OutlinedButton(onClick = { pickingTime = true }) { Text(draft.occurredAt.formatHour()) }
    }
    review.whenError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    if (ParsedField.WHEN in draft.weak) {
      Text(text = "A data veio por dedução. Confira.", style = MaterialTheme.typography.bodySmall)
    }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      Button(onClick = onSave) { Text("Salvar") }
      OutlinedButton(onClick = onDiscard) { Text("Descartar") }
    }
  }

  if (pickingDate) {
    DatePickerDialog(
      initial = draft.occurredAt,
      onDismiss = { pickingDate = false },
      onConfirm = { date ->
        onEditWhen(combine(date, draft.occurredAt.atZone(APP_ZONE).toLocalTime()))
        pickingDate = false
      },
    )
  }

  if (pickingTime) {
    TimePickerDialog(
      initial = draft.occurredAt.atZone(APP_ZONE).toLocalTime(),
      onDismiss = { pickingTime = false },
      onConfirm = { time ->
        onEditWhen(combine(draft.occurredAt.atZone(APP_ZONE).toLocalDate(), time))
        pickingTime = false
      },
    )
  }
}

/**
 * Campo fraco abre com o texto selecionado, porque trocar um palpite inteiro é mais
 * comum do que corrigir uma letra dele. O `resetKey` é o tipo: trocar de tipo limpa
 * o campo no ViewModel, e sem a chave o texto antigo continuaria na tela.
 */
@Composable
private fun DraftField(
  label: String,
  value: String,
  resetKey: Any,
  weak: Boolean,
  keyboardType: KeyboardType,
  onValueChange: (String) -> Unit,
) {
  val focusRequester = remember { FocusRequester() }
  var field by remember(resetKey) { mutableStateOf(TextFieldValue(value, TextRange(0, value.length))) }

  OutlinedTextField(
    value = field,
    onValueChange = {
      field = it
      onValueChange(it.text)
    },
    modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
    label = { Text(label) },
    keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
    singleLine = true,
  )

  if (weak) {
    LaunchedEffect(resetKey) { focusRequester.requestFocus() }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DatePickerDialog(initial: Instant, onDismiss: () -> Unit, onConfirm: (LocalDate) -> Unit) {
  val localDate = initial.atZone(APP_ZONE).toLocalDate()
  val pickerState =
    rememberDatePickerState(
      initialSelectedDateMillis = localDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    )
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Data do registro") },
    text = { DatePicker(state = pickerState) },
    confirmButton = {
      TextButton(
        onClick = {
          val millis = pickerState.selectedDateMillis
          // O seletor devolve meia noite em UTC, e ler no fuso do app jogaria a data
          // para o dia anterior.
          onConfirm(
            if (millis == null) localDate
            else Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
          )
        }
      ) {
        Text("Ok")
      }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
  )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimePickerDialog(initial: LocalTime, onDismiss: () -> Unit, onConfirm: (LocalTime) -> Unit) {
  val pickerState =
    rememberTimePickerState(initialHour = initial.hour, initialMinute = initial.minute, is24Hour = true)
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Hora do registro") },
    text = { TimePicker(state = pickerState) },
    confirmButton = {
      TextButton(onClick = { onConfirm(LocalTime.of(pickerState.hour, pickerState.minute)) }) { Text("Ok") }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
  )
}

private fun combine(date: LocalDate, time: LocalTime): Instant = date.atTime(time).atZone(APP_ZONE).toInstant()
