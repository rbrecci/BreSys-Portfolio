package com.saker.bresys.feature.body

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.ui.SectionCard
import java.time.format.DateTimeFormatter
import java.util.Locale

private val MealDateFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy 'às' HH:mm", Locale.forLanguageTag("pt-BR"))

fun LazyListScope.mealsSection(viewModel: MealsViewModel, state: MealsUiState, history: List<Event>) {
  item(key = "meals-form") {
    SectionCard(title = "Refeições") {
      if (state.editingId != null) Text("Corrigir refeição", style = MaterialTheme.typography.titleSmall)
      OutlinedTextField(
        value = state.description,
        onValueChange = viewModel::setDescription,
        label = { Text("Descrição da refeição") },
        supportingText = { state.fieldErrors["description"]?.let { Text(it) } },
        isError = state.fieldErrors.containsKey("description"),
        enabled = !state.isSubmitting,
        modifier = Modifier.fillMaxWidth(),
      )
      OutlinedTextField(
        value = state.day,
        onValueChange = viewModel::setDay,
        label = { Text("Dia (AAAA-MM-DD)") },
        supportingText = { Text(state.fieldErrors["day"] ?: "Até hoje: ${viewModel.today}") },
        isError = state.fieldErrors.containsKey("day"),
        singleLine = true,
        enabled = !state.isSubmitting,
        modifier = Modifier.fillMaxWidth(),
      )
      state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = viewModel::submit, enabled = !state.isSubmitting) {
          Text(if (state.isSubmitting) "Aguarde..." else "Salvar")
        }
        OutlinedButton(onClick = viewModel::cancel, enabled = !state.isSubmitting) { Text("Cancelar") }
      }
    }
  }
  item(key = "meals-history") {
    Text("Refeições dos últimos sete dias neste aparelho", style = MaterialTheme.typography.titleMedium)
    Text("O histórico anterior continua na Timeline.", style = MaterialTheme.typography.bodySmall)
    if (history.isEmpty()) Text("Nenhuma refeição registrada nos últimos sete dias.")
  }
  items(history, key = { "meal-${it.id}" }) { event ->
    SectionCard(title = event.occurredAt.atZone(APP_ZONE).format(MealDateFormatter)) {
      Text(event.title.orEmpty())
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { viewModel.edit(event.id) }, enabled = !state.isSubmitting) { Text("Editar") }
        OutlinedButton(onClick = { viewModel.dismiss(event.id) }, enabled = !state.isSubmitting) { Text("Descartar") }
      }
    }
  }
}
