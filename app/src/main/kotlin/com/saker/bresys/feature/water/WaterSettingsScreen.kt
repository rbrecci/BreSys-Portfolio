package com.saker.bresys.feature.water

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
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
import com.saker.bresys.RootMenuContentPadding
import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.data.SilentWindow
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.hydration.WaterGoalReason
import com.saker.bresys.core.ui.SectionCard
import java.time.LocalTime
import java.time.format.DateTimeFormatter

internal val TimeLabel: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

@Composable
fun WaterSettingsScreen(
  container: AppContainer,
  onEnsureNotificationPermission: () -> Unit,
  onDone: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val viewModel: WaterSettingsViewModel = viewModel(factory = WaterSettingsViewModel.factory(container))
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  var addingSilentWindow by remember { mutableStateOf(false) }
  var pickingFrom by remember { mutableStateOf(false) }
  var pickingTo by remember { mutableStateOf(false) }

  LaunchedEffect(state.saved) {
    if (state.saved) {
      viewModel.acknowledgeSaved()
      onDone()
    }
  }

  LazyColumn(
    modifier = modifier.fillMaxWidth(),
    contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = RootMenuContentPadding),
    verticalArrangement = Arrangement.spacedBy(16.dp),
  ) {
    item {
      SectionCard(title = "Lembrete de água") {
        SwitchRow(
          label = "Lembrete ligado",
          checked = state.enabled,
          onCheckedChange = { value ->
            viewModel.setEnabled(value)
            if (value) onEnsureNotificationPermission()
          },
        )
        NumberField(
          label = "Intervalo em minutos",
          value = state.everyMinutes.toString(),
          onValueChange = { text -> text.toIntOrNull()?.let(viewModel::setEveryMinutes) },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          OutlinedButton(onClick = { pickingFrom = true }) { Text("De ${state.from.format(TimeLabel)}") }
          OutlinedButton(onClick = { pickingTo = true }) { Text("Até ${state.to.format(TimeLabel)}") }
        }
      }
    }

    item {
      SectionCard(title = "Janelas de silêncio") {
        Text(
          text = "Nada vibra dentro da janela. Janela que atravessa a meia-noite é aceita.",
          style = MaterialTheme.typography.bodySmall,
        )
        state.silentWindows.forEachIndexed { index, window ->
          Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
              text = "${window.from.format(TimeLabel)} até ${window.to.format(TimeLabel)}",
              style = MaterialTheme.typography.bodyMedium,
              modifier = Modifier.padding(end = 8.dp),
            )
            IconButton(onClick = { viewModel.removeSilentWindow(index) }) {
              Icon(Icons.Filled.Delete, contentDescription = "Remover janela")
            }
          }
        }
        TextButton(onClick = { addingSilentWindow = true }) {
          Icon(Icons.Filled.Add, contentDescription = null)
          Spacer(Modifier.width(8.dp))
          Text("Adicionar janela")
        }
      }
    }

    item {
      SectionCard(title = "Vibração") {
        Row(
          modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          VibrationPreset.entries.forEach { preset ->
            FilterChip(
              selected = state.vibration == preset,
              onClick = { viewModel.setVibration(preset) },
              label = { Text(preset.label) },
            )
          }
        }
        SwitchRow(
          label = "Escalar a vibração quando ignorado",
          checked = state.escalate,
          onCheckedChange = viewModel::setEscalate,
        )
      }
    }

    item {
      SectionCard(title = "Meta e copo") {
        NumberField(
          label = "Meta base em ml",
          value = formatInput(state.dailyTargetMl),
          onValueChange = { text -> parseInput(text)?.let(viewModel::setDailyTarget) },
        )
        NumberField(
          label = "Tamanho do copo em ml",
          value = formatInput(state.cupSizeMl),
          onValueChange = { text -> parseInput(text)?.let(viewModel::setCupSize) },
        )
      }
    }

    item {
      AdaptiveWaterGoalCard(state, viewModel)
    }

    item {
      SectionCard(title = "Pausa por ignorado") {
        NumberField(
          label = "Quantos ignorados pausam a cobrança",
          value = state.skipAfterIgnored.toString(),
          onValueChange = { text -> text.toIntOrNull()?.let(viewModel::setSkipAfterIgnored) },
        )
        Text(
          text =
            "Ao ignorar esse número de lembretes seguidos, a cobrança pausa até você registrar " +
              "algo, em vez de acumular copo atrasado.",
          style = MaterialTheme.typography.bodySmall,
        )
      }
    }

    item {
      // O lembrete nasce ligado, entao no primeiro uso o switch nunca e tocado e o pedido
      // de permissao so dele nunca aparecia.
      Button(
        onClick = {
          if (state.enabled) onEnsureNotificationPermission()
          viewModel.save()
        },
        modifier = Modifier.fillMaxWidth(),
      ) { Text("Salvar e reagendar") }
    }
  }

  if (pickingFrom) {
    TimePickerDialog(
      title = "Início da atividade",
      initial = state.from,
      onDismiss = { pickingFrom = false },
      onConfirm = { time ->
        viewModel.setFrom(time)
        pickingFrom = false
      },
    )
  }

  if (pickingTo) {
    TimePickerDialog(
      title = "Fim da atividade",
      initial = state.to,
      onDismiss = { pickingTo = false },
      onConfirm = { time ->
        viewModel.setTo(time)
        pickingTo = false
      },
    )
  }

  if (addingSilentWindow) {
    SilentWindowDialog(
      onDismiss = { addingSilentWindow = false },
      onConfirm = { window ->
        viewModel.addSilentWindow(window)
        addingSilentWindow = false
      },
    )
  }
}

@Composable
private fun AdaptiveWaterGoalCard(state: WaterSettingsUiState, viewModel: WaterSettingsViewModel) {
  val hydration = state.hydration
  val weather = hydration?.weather
  val search = state.citySearch
  val dateLabel = DateTimeFormatter.ofPattern("dd/MM/yyyy")
  SectionCard(title = "Meta pelo peso e clima") {
    SwitchRow(
      label = "Ajustar pelo peso e clima",
      checked = hydration?.adaptiveEnabled ?: true,
      onCheckedChange = viewModel::setAdaptiveEnabled,
    )
    weather?.city?.let { city ->
      Text(listOfNotNull(city.name, city.admin1, city.country).joinToString(", "))
      TextButton(onClick = viewModel::removeCity) { Text("Remover") }
    } ?: Text("Nenhuma cidade selecionada.")
    OutlinedTextField(
      value = search.query,
      onValueChange = viewModel::setCityQuery,
      label = { Text("Buscar cidade") },
      singleLine = true,
      modifier = Modifier.fillMaxWidth(),
    )
    OutlinedButton(
      onClick = viewModel::searchCities,
      enabled = search.query.trim().length >= 2 && !search.loading,
    ) { Text(if (search.loading) "Buscando..." else "Buscar") }
    search.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    if (state.citySearchRequested && !search.loading && search.error == null &&
      search.results.isEmpty()
    ) {
      Text("Nenhuma cidade encontrada. Tente outro nome.")
    }
    search.results.take(5).forEach { city ->
      TextButton(onClick = { viewModel.selectCity(city) }) {
        Text(listOfNotNull(city.name, city.admin1, city.country).joinToString(", "))
      }
    }
    OutlinedButton(
      onClick = viewModel::refreshWeather,
      enabled = weather?.city != null && weather.online && !weather.loading,
    ) { Text(if (weather?.loading == true) "Atualizando..." else "Atualizar clima") }
    weather?.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    if (hydration != null) {
      val goal = hydration.goal
      val currentWeather = hydration.weather
      Text("Base salva: ${goal.baseMl?.takeIf { it.isFinite() }?.let { "${formatInput(it)} ml" } ?: "sem meta"}")
      Text("O cálculo usa a base salva no lembrete.", style = MaterialTheme.typography.bodySmall)
      hydration.lastWeight?.let { weight ->
        val day = weight.occurredAt.atZone(APP_ZONE).toLocalDate().format(dateLabel)
        Text("Peso: ${weight.quantity?.let(::formatInput)} kg em $day")
      } ?: Text("Sem peso registrado.")
      currentWeather.cache?.let { cache ->
        if (currentWeather.validForCalculation) {
          Text("Máxima: ${formatInput(cache.maxCelsius)} °C em ${cache.day.format(dateLabel)}")
        } else {
          Text("Última leitura de ${cache.day.format(dateLabel)}: ${formatInput(cache.maxCelsius)} °C")
          Text("Esta leitura não entra no cálculo.", style = MaterialTheme.typography.bodySmall)
        }
      } ?: Text("Sem leitura de clima.")
      Text("Parcela de peso: ${formatInput(goal.weightAdjustmentMl)} ml")
      Text("Parcela de calor: ${formatInput(goal.heatAdjustmentMl)} ml")
      Text("Meta efetiva: ${goal.effectiveMl?.let { "${formatInput(it)} ml" } ?: "sem meta"}")
      Text(when (goal.reason) {
        WaterGoalReason.DISABLED -> "Ajuste desligado. Vale a meta base."
        WaterGoalReason.NO_CITY -> "Selecione uma cidade. Por enquanto, vale a meta base."
        WaterGoalReason.OFFLINE -> "Sem conexão. Vale a meta base."
        WaterGoalReason.NO_CURRENT_WEATHER -> "Sem clima válido de hoje. Vale a meta base."
        WaterGoalReason.INVALID_BASE -> "Salve uma meta base maior que zero para ter uma meta."
        WaterGoalReason.ADAPTIVE -> "Meta ajustada pelo peso e clima."
      })
    }
    Text("Dados de clima: Open-Meteo", style = MaterialTheme.typography.bodySmall)
  }
}

@Composable
internal fun SwitchRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(text = label, style = MaterialTheme.typography.bodyMedium)
    Switch(checked = checked, onCheckedChange = onCheckedChange)
  }
}

/**
 * O texto digitado mora aqui porque o estado da tela guarda numero: sem isso o campo
 * nao aceita ficar vazio no meio da digitacao.
 */
@Composable
internal fun NumberField(label: String, value: String, onValueChange: (String) -> Unit) {
  var text by remember(value) { mutableStateOf(value) }
  OutlinedTextField(
    value = text,
    onValueChange = {
      text = it
      onValueChange(it)
    },
    modifier = Modifier.fillMaxWidth(),
    label = { Text(label) },
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    singleLine = true,
  )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TimePickerDialog(
  title: String,
  initial: LocalTime,
  onDismiss: () -> Unit,
  onConfirm: (LocalTime) -> Unit,
) {
  val pickerState = rememberTimePickerState(initialHour = initial.hour, initialMinute = initial.minute, is24Hour = true)
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = { TimePicker(state = pickerState) },
    confirmButton = {
      TextButton(onClick = { onConfirm(LocalTime.of(pickerState.hour, pickerState.minute)) }) { Text("Ok") }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
  )
}

@Composable
internal fun SilentWindowDialog(onDismiss: () -> Unit, onConfirm: (SilentWindow) -> Unit) {
  var from by remember { mutableStateOf(LocalTime.of(23, 0)) }
  var to by remember { mutableStateOf(LocalTime.of(7, 0)) }
  var picking by remember { mutableStateOf<String?>(null) }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Nova janela de silêncio") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { picking = "from" }) { Text("De ${from.format(TimeLabel)}") }
        OutlinedButton(onClick = { picking = "to" }) { Text("Até ${to.format(TimeLabel)}") }
      }
    },
    confirmButton = { TextButton(onClick = { onConfirm(SilentWindow(from, to)) }) { Text("Adicionar") } },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
  )

  when (picking) {
    "from" ->
      TimePickerDialog(
        title = "Início do silêncio",
        initial = from,
        onDismiss = { picking = null },
        onConfirm = {
          from = it
          picking = null
        },
      )
    "to" ->
      TimePickerDialog(
        title = "Fim do silêncio",
        initial = to,
        onDismiss = { picking = null },
        onConfirm = {
          to = it
          picking = null
        },
      )
  }
}

private fun formatInput(value: Double): String =
  if (value % 1.0 == 0.0) value.toLong().toString() else value.toString()

private fun parseInput(text: String): Double? = text.replace(',', '.').toDoubleOrNull()
