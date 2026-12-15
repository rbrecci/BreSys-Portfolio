package com.saker.bresys.feature.body

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.saker.bresys.RootMenuContentPadding
import com.saker.bresys.core.body.DailyWeight
import com.saker.bresys.core.body.WeightSummary
import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.ui.SectionCard
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private val BrLocale = Locale.forLanguageTag("pt-BR")
private val EntryDateFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy 'às' HH:mm", BrLocale)
private val ChartDateFormatter = DateTimeFormatter.ofPattern("dd/MM", BrLocale)

@Composable
fun BodyScreen(
  container: AppContainer,
  onOpenWater: () -> Unit,
  onOpenReminders: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val mealsViewModel: MealsViewModel = viewModel(factory = MealsViewModel.factory(container))
  val viewModel: BodyViewModel = viewModel(factory = BodyViewModel.factory(container, APP_ZONE))
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val summary by viewModel.summary.collectAsStateWithLifecycle()
  val history by viewModel.history.collectAsStateWithLifecycle()
  val mealsState by mealsViewModel.uiState.collectAsStateWithLifecycle()
  val mealsHistory by mealsViewModel.history.collectAsStateWithLifecycle()
  LaunchedEffect(mealsViewModel) { mealsViewModel.onEnter() }

  LazyColumn(
    modifier = modifier.fillMaxWidth(),
    contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = RootMenuContentPadding),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    item {
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = onOpenWater) { Text("Água") }
        OutlinedButton(onClick = onOpenReminders) { Text("Lembretes") }
      }
    }
    item {
      SectionCard(title = "Últimos valores") {
        LatestValues(summary)
      }
    }
    item {
      SectionCard(title = "Tendência do peso") {
        WeightTrend(summary, viewModel.today)
      }
    }
    item {
      SectionCard(title = if (state.editingId == null) "Registrar peso e medidas" else "Corrigir registro") {
        MeasurementField("Peso (kg)", state.weightKg, viewModel::setWeightKg, state.fieldErrors["weight_kg"], !state.isSubmitting)
        MeasurementField("Cintura (cm)", state.waistCm, viewModel::setWaistCm, state.fieldErrors["waist_cm"], !state.isSubmitting)
        MeasurementField("Quadril (cm)", state.hipCm, viewModel::setHipCm, state.fieldErrors["hip_cm"], !state.isSubmitting)
        MeasurementField("Peito (cm)", state.chestCm, viewModel::setChestCm, state.fieldErrors["chest_cm"], !state.isSubmitting)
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
    mealsSection(mealsViewModel, mealsState, mealsHistory)
    item {
      Text("Histórico de peso e medidas neste aparelho", style = MaterialTheme.typography.titleMedium)
      if (history.isEmpty()) Text("Nenhum registro ainda. Informe um peso ou uma medida para começar.")
    }
    items(history, key = { it.id }) { event ->
      SectionCard(title = event.occurredAt.displayDate()) {
        EventValues(event)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          OutlinedButton(onClick = { viewModel.edit(event.id) }, enabled = !state.isSubmitting) { Text("Editar") }
          OutlinedButton(onClick = { viewModel.dismiss(event.id) }, enabled = !state.isSubmitting) { Text("Descartar") }
        }
      }
    }
  }
}

@Composable
private fun MeasurementField(label: String, value: String, onChange: (String) -> Unit, error: String?, enabled: Boolean) {
  OutlinedTextField(
    value = value,
    onValueChange = onChange,
    label = { Text(label) },
    supportingText = { if (error != null) Text(error) },
    isError = error != null,
    enabled = enabled,
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
    singleLine = true,
    modifier = Modifier.fillMaxWidth(),
  )
}

@Composable
private fun LatestValues(summary: WeightSummary) {
  val weight = summary.latestWeight
  if (weight == null && summary.latestMeasurements.isEmpty()) {
    Text("Registre seu peso ou suas medidas no formulário abaixo.")
    return
  }
  if (weight == null) Text("Sem peso registrado.")
  else Text("Peso: ${weight.quantity?.decimal()} kg, ${weight.occurredAt.displayDate()}")
  listOf("waist_cm" to "Cintura", "hip_cm" to "Quadril", "chest_cm" to "Peito").forEach { (key, label) ->
    summary.latestMeasurements[key]?.let { reading ->
      Text("$label: ${reading.valueCm.decimal()} cm, ${reading.event.occurredAt.displayDate()}")
    }
  }
}

@Composable
private fun WeightTrend(summary: WeightSummary, today: LocalDate) {
  val average = summary.currentAverage
  val averageKg = average.weightKg
  if (averageKg == null) Text("Sem peso nos últimos sete dias.")
  else Text("Média de sete dias: ${averageKg.decimal()} kg (${average.samples} dias com amostra).")
  val change = summary.weeklyChangeKg
  Text(
    if (change == null) "Variação semanal indisponível: faltam amostras em uma das semanas."
    else "Variação semanal: ${if (change > 0) "+" else ""}${change.decimal()} kg.",
  )
  if (summary.series.isEmpty()) {
    Text("Sem pesagens nos últimos 30 dias para desenhar o gráfico. Registros só de medidas não geram peso.")
    return
  }
  Text("Últimos 30 dias", style = MaterialTheme.typography.titleSmall)
  WeightChart(summary.series, today)
}

@Composable
private fun WeightChart(series: List<DailyWeight>, today: LocalDate) {
  val weightColor = MaterialTheme.colorScheme.primary
  val averageColor = MaterialTheme.colorScheme.tertiary
  val axisColor = MaterialTheme.colorScheme.outline
  val firstDay = today.minusDays(29)
  val values = series.flatMap { listOfNotNull(it.weightKg, it.average.weightKg) }
  val minimum = values.minOrNull() ?: return
  val maximum = values.maxOrNull() ?: return
  val span = (maximum - minimum).coerceAtLeast(1.0)
  val description = series.joinToString("; ") {
    "${it.date}: peso ${it.weightKg.decimal()} kg, média ${it.average.weightKg?.decimal()} kg com ${it.average.samples} dias de amostra"
  }
  Text("Peso diário", color = weightColor, style = MaterialTheme.typography.bodySmall)
  Text("Média de sete dias", color = averageColor, style = MaterialTheme.typography.bodySmall)
  Text("De ${minimum.decimal()} a ${maximum.decimal()} kg", style = MaterialTheme.typography.bodySmall)
  Canvas(
    modifier = Modifier.fillMaxWidth().height(180.dp).semantics { contentDescription = description },
  ) {
    val inset = 6.dp.toPx()
    val width = (size.width - inset * 2).coerceAtLeast(1f)
    val height = (size.height - inset * 2).coerceAtLeast(1f)
    fun point(day: DailyWeight, kg: Double): Offset = Offset(
      x = inset + ((day.date.toEpochDay() - firstDay.toEpochDay()) / 29.0 * width).toFloat(),
      y = inset + height - (((kg - minimum) / span) * height).toFloat(),
    )
    drawLine(axisColor, Offset(inset, inset + height), Offset(inset + width, inset + height))
    series.zipWithNext().forEach { (previous, current) ->
      drawLine(weightColor, point(previous, previous.weightKg), point(current, current.weightKg), strokeWidth = 2.dp.toPx())
      val previousAverage = previous.average.weightKg
      val currentAverage = current.average.weightKg
      if (previousAverage != null && currentAverage != null) {
        drawLine(averageColor, point(previous, previousAverage), point(current, currentAverage), strokeWidth = 2.dp.toPx())
      }
    }
    series.forEach { day ->
      drawCircle(weightColor, radius = 4.dp.toPx(), center = point(day, day.weightKg))
      day.average.weightKg?.let { drawCircle(averageColor, radius = 2.dp.toPx(), center = point(day, it)) }
    }
  }
  Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
    Text(firstDay.format(ChartDateFormatter), style = MaterialTheme.typography.bodySmall)
    Text(today.format(ChartDateFormatter), style = MaterialTheme.typography.bodySmall)
  }
}

@Composable
private fun EventValues(event: Event) {
  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    event.quantity?.let { Text("Peso: ${it.decimal()} ${event.unit.orEmpty()}") }
    listOf("waist_cm" to "Cintura", "hip_cm" to "Quadril", "chest_cm" to "Peito").forEach { (key, label) ->
      event.metadata[key]?.let { Text("$label: $it cm") }
    }
  }
}

private fun Double.decimal(): String = String.format(BrLocale, "%.2f", this)

private fun Instant.displayDate(): String = atZone(APP_ZONE).format(EntryDateFormatter)
