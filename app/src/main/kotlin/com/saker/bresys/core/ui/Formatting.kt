package com.saker.bresys.core.ui

import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

private val AppZone: ZoneId = APP_ZONE

private val BrLocale = Locale.forLanguageTag("pt-BR")
private val HourFormatter = DateTimeFormatter.ofPattern("HH:mm", BrLocale)
private val DayFormatter = DateTimeFormatter.ofPattern("dd/MM", BrLocale)
private val DayHourFormatter = DateTimeFormatter.ofPattern("dd/MM 'às' HH:mm", BrLocale)

fun Instant.formatHour(): String = atZone(AppZone).format(HourFormatter)

/** Dia e hora juntos, para carimbo de diagnostico, onde "14:03" sozinho nao diz se foi hoje. */
fun Instant.formatDayHour(): String = atZone(AppZone).format(DayHourFormatter)

/** Rotulo do cabecalho de grupo da timeline. */
fun LocalDate.formatDayHeader(today: LocalDate): String =
  when (this) {
    today -> "Hoje"
    today.minusDays(1) -> "Ontem"
    else -> {
      val weekday = dayOfWeek.getDisplayName(TextStyle.SHORT, BrLocale).trimEnd('.')
      "${format(DayFormatter)}, $weekday"
    }
  }

/** Numero sem casa decimal quando ela nao agrega, porque "250 ml" le melhor que "250,0 ml". */
fun formatQuantity(value: Double): String =
  if (value % 1.0 == 0.0) value.toLong().toString()
  else String.format(BrLocale, "%.2f", value).trimEnd('0').trimEnd(',')

fun EventType.label(): String =
  when (this) {
    EventType.WATER -> "Água"
    EventType.EXPENSE -> "Gasto"
    EventType.INCOME -> "Entrada"
    EventType.MOOD -> "Humor"
    EventType.ENERGY -> "Energia"
    EventType.SLEEP -> "Sono"
    EventType.WEIGHT -> "Peso e medidas"
    EventType.MEAL -> "Refeição"
    EventType.HABIT_CHECK -> "Hábito"
    EventType.TASK -> "Tarefa"
    EventType.TASK_DONE -> "Tarefa feita"
    EventType.COMMIT -> "Commit"
    EventType.FOCUS -> "Foco"
    EventType.CODING_TIME -> "Código"
    EventType.NOTE -> "Nota"
  }

fun EventSource.label(): String =
  when (this) {
    EventSource.MANUAL -> "Manual"
    EventSource.VOICE -> "Voz"
    EventSource.TILE -> "Atalho"
    EventSource.REMINDER -> "Lembrete"
    EventSource.PLUGGY -> "Banco"
    EventSource.GITHUB -> "GitHub"
    EventSource.ACTIVITYWATCH -> "ActivityWatch"
    EventSource.RULE -> "Regra"
  }

fun EventStatus.label(): String =
  when (this) {
    EventStatus.PENDING -> "Pendente"
    EventStatus.CONFIRMED -> "Confirmado"
    EventStatus.DISMISSED -> "Descartado"
  }
