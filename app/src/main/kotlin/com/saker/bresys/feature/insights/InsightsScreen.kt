package com.saker.bresys.feature.insights

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.saker.bresys.RootMenuContentPadding
import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.ui.SectionCard
import java.time.DayOfWeek
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

private val BrLocale = Locale.forLanguageTag("pt-BR")
private val CacheDateFormatter = DateTimeFormatter.ofPattern("dd/MM 'às' HH:mm", BrLocale)

@Composable
fun InsightsScreen(container: AppContainer) {
  val insightsViewModel: InsightsViewModel = viewModel(factory = InsightsViewModel.factory(container, APP_ZONE))
  val sleepEntryViewModel: SleepEntryViewModel = viewModel(factory = SleepEntryViewModel.factory(container, APP_ZONE))
  val uiState by insightsViewModel.uiState.collectAsStateWithLifecycle()
  val sleepState by sleepEntryViewModel.state.collectAsStateWithLifecycle()

  LaunchedEffect(Unit) { insightsViewModel.refresh() }

  when (val current = uiState) {
    InsightsUiState.Loading -> Column(
      modifier = Modifier.fillMaxSize().padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      CircularProgressIndicator()
    }
    is InsightsUiState.Content -> Column(
      modifier = Modifier
        .fillMaxSize()
        .verticalScroll(rememberScrollState())
        .padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = RootMenuContentPadding),
      verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      SectionCard(title = "Seu dia mais produtivo") {
        WeekdayContent(current.weekday)
        Text(
          "Conta contribuições do GitHub (commits, PRs, issues e revisões), inclusive privadas agregadas. Não mede trabalho fora do código.",
          style = MaterialTheme.typography.bodySmall,
        )
      }

      SectionCard(title = "Sono e contribuições") {
        SleepInsightsContent(current.sleep)
      }

      SectionCard(title = "Registrar sono") {
        OutlinedTextField(
          value = sleepState.hoursText,
          onValueChange = sleepEntryViewModel::editHours,
          label = { Text("Horas") },
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
          value = sleepState.minutesText,
          onValueChange = sleepEntryViewModel::editMinutes,
          label = { Text("Minutos") },
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          FilterChip(
            selected = sleepState.day == SleepDay.TODAY,
            onClick = { sleepEntryViewModel.chooseDay(SleepDay.TODAY) },
            label = { Text("Hoje") },
          )
          FilterChip(
            selected = sleepState.day == SleepDay.YESTERDAY,
            onClick = { sleepEntryViewModel.chooseDay(SleepDay.YESTERDAY) },
            label = { Text("Ontem") },
          )
        }
        Button(
          onClick = sleepEntryViewModel::save,
          enabled = !sleepState.saving,
          modifier = Modifier.fillMaxWidth(),
        ) {
          Text("Salvar")
        }
        sleepState.error?.let { error ->
          Text(error, color = MaterialTheme.colorScheme.error)
        }
        sleepState.savedMessage?.let { message ->
          Text(message)
          Button(onClick = sleepEntryViewModel::dismissMessage) {
            Text("Fechar")
          }
        }
      }

      current.githubCachedAt?.let { cachedAt ->
        Text(
          "Dados do GitHub lidos em ${cachedAt.atZone(APP_ZONE).format(CacheDateFormatter)}",
          style = MaterialTheme.typography.bodySmall,
        )
      }
    }
  }
}

@Composable
private fun WeekdayContent(weekday: WeekdayProductivity?) {
  when (weekday) {
    null -> Text("O GitHub ainda não foi lido neste aparelho.")
    is WeekdayProductivity.Insufficient -> Text("Ainda faltam dados: há ${weekday.daysAvailable} dias lidos e preciso de ${weekday.daysNeeded}.")
    is WeekdayProductivity.Ready -> {
      if (weekday.best.isEmpty()) {
        Text("Sem contribuição no período.")
      } else {
        val bestStats = weekday.best.mapNotNull { day -> weekday.stats.find { it.dayOfWeek == day } }
        val bestDays = bestStats.joinToString(", ") { it.dayOfWeek.displayName() }
        val headline = if (bestStats.size > 1) "Empate entre $bestDays" else bestDays
        val average = bestStats.firstOrNull()?.average?.formatDecimal() ?: "0,0"
        val samples = bestStats.firstOrNull()?.samples ?: 0
        val weekLabel = if (samples == 1) "semana" else "semanas"
        Text("$headline: $average contribuições por dia em $samples $weekLabel.")
      }
      DayOfWeek.values().forEach { day ->
        val stat = weekday.stats.find { it.dayOfWeek == day }
        if (stat != null) {
          val weekLabel = if (stat.samples == 1) "semana" else "semanas"
          Text("${day.displayName()}: ${stat.average.formatDecimal()} contribuições por dia, ${formatPercent(stat.activeShare)} dos dias tiveram contribuições em ${stat.samples} $weekLabel.")
        }
      }
    }
  }
}

@Composable
private fun SleepInsightsContent(sleep: SleepVsContributions?) {
  when (sleep) {
    null -> Text("O GitHub ainda não foi lido neste aparelho.")
    is SleepVsContributions.Insufficient -> {
      val missing = (sleep.needed - sleep.pairedNights).coerceAtLeast(0)
      Text("Faltam $missing noites registradas, são ${sleep.needed} no mínimo.")
    }
    is SleepVsContributions.NoContrast -> Text("Suas noites variam pouco para comparar.")
    is SleepVsContributions.Ready -> {
      val median = sleep.medianHours.formatDecimal()
      Text("Mediana: $median h de sono.")
      Text("Noites de até $median h de sono: média de ${sleep.lessSleep.averageContributions.formatDecimal()} contribuições (${sleep.lessSleep.nights} noites).")
      Text("Noites de mais de $median h: média de ${sleep.moreSleep.averageContributions.formatDecimal()} contribuições (${sleep.moreSleep.nights} noites).")
      Text("Associação observada, não prova que o sono causa a diferença.", style = MaterialTheme.typography.bodySmall)
    }
  }
}

private fun DayOfWeek.displayName(): String {
  val name = getDisplayName(TextStyle.FULL, BrLocale)
  return name.replaceFirstChar { it.titlecase(BrLocale) }
}

private fun Double.formatDecimal(): String = String.format(BrLocale, "%.1f", this)

private fun formatPercent(value: Double): String = "${String.format(BrLocale, "%.0f", value * 100)}%"
