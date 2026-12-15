package com.saker.bresys.feature.today

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.ui.SectionCard
import com.saker.bresys.core.ui.formatHour

@Composable
fun MoodEnergyCard(container: AppContainer) {
  val viewModel: MoodEnergyViewModel = viewModel(factory = MoodEnergyViewModel.factory(container, APP_ZONE))
  val state by viewModel.uiState.collectAsStateWithLifecycle()

  SectionCard(title = "Como você está?") {
    ScaleRow(label = "Humor", last = state.mood, onPick = { viewModel.record(EventType.MOOD, it) })
    ScaleRow(label = "Energia", last = state.energy, onPick = { viewModel.record(EventType.ENERGY, it) })
  }
}

@Composable
private fun ScaleRow(label: String, last: LastScale?, onPick: (Int) -> Unit) {
  Text(text = label, style = MaterialTheme.typography.labelLarge)
  last?.let {
    Text(text = "Último: $label ${it.value} às ${it.at.formatHour()}", style = MaterialTheme.typography.bodySmall)
  }
  Row(modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    (1..5).forEach { value ->
      OutlinedButton(
        onClick = { onPick(value) },
        modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics { contentDescription = "$label $value de 5" },
      ) {
        Text(value.toString())
      }
    }
  }
}
