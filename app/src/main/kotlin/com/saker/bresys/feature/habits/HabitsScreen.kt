package com.saker.bresys.feature.habits

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.saker.bresys.RootMenuContentPadding
import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.habits.HABIT_KIND
import com.saker.bresys.core.habits.ROUTINE_KIND
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

private val BrLocale = Locale.forLanguageTag("pt-BR")

@Composable
fun HabitsScreen(
  container: AppContainer,
  onNew: (kind: String) -> Unit,
  onEdit: (kind: String, itemId: String) -> Unit,
  modifier: Modifier = Modifier,
) {
  val viewModel: HabitsViewModel = viewModel(factory = HabitsViewModel.factory(container, APP_ZONE))
  val state by viewModel.uiState.collectAsStateWithLifecycle()

  LazyColumn(
    modifier = modifier.fillMaxWidth(),
    contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = RootMenuContentPadding),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    item {
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { onNew(HABIT_KIND) }) { Text("Novo hábito") }
        Button(onClick = { onNew(ROUTINE_KIND) }) { Text("Nova rotina") }
      }
    }

    if (state.habits.isEmpty() && state.routines.isEmpty()) {
      item { Text(text = "Nenhum hábito ainda.", style = MaterialTheme.typography.bodyMedium) }
    }

    items(state.habits, key = { it.item.id }) { card ->
      HabitCard(
        card = card,
        enabled = card.item.id !in state.busy,
        onToggleDay = { day -> viewModel.toggleDay(card.item, day) },
        onToggleStep = {},
        onEdit = { onEdit(card.item.kind, card.item.id) },
        onArchive = { viewModel.archive(card.item) },
      )
    }

    items(state.routines, key = { it.item.id }) { card ->
      HabitCard(
        card = card,
        enabled = card.item.id !in state.busy,
        onToggleDay = null,
        onToggleStep = { index -> viewModel.toggleStep(card.item, index) },
        onEdit = { onEdit(card.item.kind, card.item.id) },
        onArchive = { viewModel.archive(card.item) },
      )
    }

    if (state.habits.isNotEmpty() || state.routines.isNotEmpty()) {
      item { PairsCard(state.pairs) }
    }
  }
}

@Composable
private fun PairsCard(pairs: List<HabitPairState>) {
  Card(modifier = Modifier.fillMaxWidth()) {
    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Text("Hábitos que andam juntos", style = MaterialTheme.typography.titleMedium)
      if (pairs.isEmpty()) {
        Text(
          "Ainda não há dados: são precisos 14 dias de registro e, em cada hábito, pelo menos 3 dias feitos e 3 sem fazer.",
          style = MaterialTheme.typography.bodyMedium,
        )
      } else {
        pairs.forEach { Text(it.text, style = MaterialTheme.typography.bodyMedium) }
      }
      Text("Correlação não é causa.", style = MaterialTheme.typography.bodySmall)
    }
  }
}

@Composable
private fun HabitCard(
  card: HabitCardState,
  enabled: Boolean,
  onToggleDay: ((LocalDate) -> Unit)?,
  onToggleStep: (Int) -> Unit,
  onEdit: () -> Unit,
  onArchive: () -> Unit,
) {
  var showGrid by rememberSaveable(card.item.id) { mutableStateOf(false) }
  Card(modifier = Modifier.fillMaxWidth()) {
    Column(modifier = Modifier.padding(start = 16.dp, top = 12.dp, end = 4.dp, bottom = 12.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text(card.item.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        IconButton(onClick = onEdit) { Icon(Icons.Filled.Edit, contentDescription = "Editar") }
        IconButton(onClick = onArchive, enabled = enabled) { Icon(Icons.Filled.Archive, contentDescription = "Arquivar") }
      }
      Column(
        modifier = Modifier.padding(end = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        val strength = card.strength
        if (strength == null) {
          Text("Sem registros ainda.", style = MaterialTheme.typography.bodyMedium)
        } else {
          Text("Força ${strength.percent}%", style = MaterialTheme.typography.bodyMedium)
          LinearProgressIndicator(progress = { strength.value.toFloat() }, modifier = Modifier.fillMaxWidth())
        }
        Text(goalLine(card.perWeek, card.weekCount), style = MaterialTheme.typography.bodyMedium)
        DayStrip(marks = card.week, enabled = enabled, onToggle = onToggleDay)
        if (card.steps.isNotEmpty()) {
          Text(
            "${card.steps.count { it.done }} de ${card.steps.size} passos hoje",
            style = MaterialTheme.typography.bodyMedium,
          )
          card.steps.forEach { step ->
            Row(verticalAlignment = Alignment.CenterVertically) {
              Checkbox(checked = step.done, onCheckedChange = { onToggleStep(step.index) }, enabled = enabled)
              Text(step.label, style = MaterialTheme.typography.bodyMedium)
            }
          }
        }
        OutlinedButton(onClick = { showGrid = !showGrid }) {
          Text(if (showGrid) "Ocultar consistência" else "Consistência")
        }
        if (showGrid) ConsistencyGrid(card.consistency)
      }
    }
  }
}

@Composable
private fun DayStrip(marks: List<DayMark>, enabled: Boolean, onToggle: ((LocalDate) -> Unit)?) {
  Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
    marks.forEach { mark ->
      val description = "${mark.day.dayOfWeek.getDisplayName(TextStyle.FULL, BrLocale)}, ${if (mark.done) "feito" else "não feito"}"
      Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(mark.day.dayOfWeek.getDisplayName(TextStyle.NARROW, BrLocale), style = MaterialTheme.typography.bodySmall)
        Box(
          contentAlignment = Alignment.Center,
          modifier =
            Modifier.size(40.dp)
              .clip(CircleShape)
              .background(if (mark.done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface)
              .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
              .then(
                if (onToggle != null && enabled) Modifier.clickable { onToggle(mark.day) } else Modifier,
              )
              .semantics { contentDescription = description },
        ) {
          if (mark.done) {
            Icon(Icons.Filled.Check, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary)
          }
        }
      }
    }
  }
}

private fun goalLine(perWeek: Int, weekCount: Int): String {
  val goal =
    when (perWeek) {
      7 -> "todo dia"
      1 -> "1 vez por semana"
      else -> "$perWeek vezes por semana"
    }
  return "Meta: $goal, $weekCount nesta semana"
}
