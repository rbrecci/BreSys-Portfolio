package com.saker.bresys.feature.items

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.items.FieldSpec
import com.saker.bresys.core.items.FieldType
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

private val DateLabel: DateTimeFormatter =
  DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.forLanguageTag("pt-BR"))

@Composable
fun ItemEditScreen(
  container: AppContainer,
  kind: String,
  itemId: String?,
  onBack: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val viewModel: ItemEditViewModel =
    viewModel(factory = ItemEditViewModel.factory(container, kind, itemId))
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val projectOptions by viewModel.projectOptions.collectAsStateWithLifecycle()

  LaunchedEffect(state.saved) {
    if (state.saved) onBack()
  }

  Column(
    modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      IconButton(onClick = onBack) {
        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Voltar para registros")
      }
      Text(
        text = (if (itemId == null) "Novo registro" else "Editar registro") + ": " + state.spec.label,
        style = MaterialTheme.typography.titleMedium,
      )
    }

    when {
      state.loading -> Text("Carregando registro", style = MaterialTheme.typography.bodyMedium)
      state.notFound -> Text("Registro não encontrado.", style = MaterialTheme.typography.bodyMedium)
      else -> {
        state.spec.fields.forEach { field ->
          val text = state.values[field.key].orEmpty()
          // Erro de campo obrigatório vazio fica calado: o asterisco e o Salvar desabilitado já dizem.
          val error = state.errors[field.key]?.takeIf { text.isNotBlank() }
          FormField(field = field, initial = text, error = error, projectOptions = projectOptions) {
            viewModel.setValue(field.key, it)
          }
        }

        state.saveError?.let { Text(it, color = MaterialTheme.colorScheme.error) }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          Button(onClick = viewModel::save, enabled = state.canSave) { Text("Salvar") }
          OutlinedButton(onClick = onBack) { Text("Cancelar") }
        }
      }
    }
    Spacer(Modifier.height(8.dp))
  }
}

/**
 * O texto digitado mora no campo e o ViewModel recebe uma copia: devolver o texto do
 * StateFlow para o campo faz o cursor pular. `initial` so vale na primeira composicao,
 * que acontece depois de o item carregar.
 */
@Composable
private fun FormField(
  field: FieldSpec,
  initial: String,
  error: String?,
  projectOptions: List<ProjectOption>,
  onChange: (String) -> Unit,
) {
  val label = if (field.required) "${field.label} *" else field.label
  when (val type = field.type) {
    FieldType.Bool -> {
      var checked by remember { mutableStateOf(initial == "true") }
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Switch(
          checked = checked,
          onCheckedChange = {
            checked = it
            onChange(it.toString())
          },
        )
      }
    }

    FieldType.Date -> DateField(label = label, initial = initial, required = field.required, error = error, onChange = onChange)

    is FieldType.Choice -> {
      var selected by remember { mutableStateOf(initial) }
      Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall)
        Row(
          modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          type.options.forEach { option ->
            FilterChip(
              selected = selected == option,
              onClick = {
                // Tocar na opcao marcada desmarca, a menos que o campo seja obrigatorio.
                selected = if (selected == option && !field.required) "" else option
                onChange(selected)
              },
              label = { Text(type.labelOf(option)) },
            )
          }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
      }
    }

    FieldType.Project -> {
      var selected by remember { mutableStateOf(initial) }
      // O slug atual segue como chip mesmo fora da lista, porque o cache pode estar vazio ou ter perdido o projeto.
      val options =
        if (selected.isNotEmpty() && projectOptions.none { it.slug == selected }) {
          listOf(ProjectOption(selected, selected)) + projectOptions
        } else {
          projectOptions
        }
      Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall)
        if (projectOptions.isEmpty()) {
          Text("Lista de projetos indisponível agora.", style = MaterialTheme.typography.bodySmall)
        }
        Row(
          modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          options.forEach { option ->
            FilterChip(
              selected = selected == option.slug,
              onClick = {
                selected = if (selected == option.slug && !field.required) "" else option.slug
                onChange(selected)
              },
              label = { Text(option.name) },
            )
          }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
      }
    }

    else -> {
      var text by remember { mutableStateOf(initial) }
      val multiline = type == FieldType.LongText || type is FieldType.Lines
      OutlinedTextField(
        value = text,
        onValueChange = {
          text = it
          onChange(it)
        },
        modifier = Modifier.fillMaxWidth(),
        label = { Text(label) },
        isError = error != null,
        supportingText = error?.let { { Text(it) } },
        keyboardOptions =
          KeyboardOptions(
            keyboardType =
              when (type) {
                FieldType.Number,
                FieldType.Money -> KeyboardType.Decimal
                else -> KeyboardType.Text
              }
          ),
        singleLine = !multiline,
        minLines = if (multiline) 3 else 1,
      )
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateField(label: String, initial: String, required: Boolean, error: String?, onChange: (String) -> Unit) {
  var value by remember { mutableStateOf(initial) }
  var picking by remember { mutableStateOf(false) }
  val date = value.toLocalDateOrNull()

  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Text(label, style = MaterialTheme.typography.bodySmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
      OutlinedButton(onClick = { picking = true }) { Text(date?.format(DateLabel) ?: "Escolher data") }
      if (!required && value.isNotEmpty()) {
        TextButton(
          onClick = {
            value = ""
            onChange("")
          }
        ) {
          Text("Limpar")
        }
      }
    }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
  }

  if (picking) {
    val pickerState =
      rememberDatePickerState(
        initialSelectedDateMillis = date?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli()
      )
    AlertDialog(
      onDismissRequest = { picking = false },
      text = { DatePicker(state = pickerState) },
      confirmButton = {
        TextButton(
          onClick = {
            // O seletor devolve meia noite em UTC, e ler em outro fuso jogaria a data para o dia anterior.
            pickerState.selectedDateMillis?.let { millis ->
              val picked = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate().toString()
              value = picked
              onChange(picked)
            }
            picking = false
          }
        ) {
          Text("Ok")
        }
      },
      dismissButton = { TextButton(onClick = { picking = false }) { Text("Cancelar") } },
    )
  }
}

private fun String.toLocalDateOrNull(): LocalDate? =
  try {
    LocalDate.parse(this)
  } catch (_: DateTimeParseException) {
    null
  }
