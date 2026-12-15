package com.saker.bresys.core.di

import com.saker.bresys.core.data.AppPrefs
import com.saker.bresys.core.data.EventRepository
import com.saker.bresys.core.data.FinanceRepository
import com.saker.bresys.core.data.FinanceCategoryRepository
import com.saker.bresys.core.data.FinanceRuleRepository
import com.saker.bresys.core.data.ItemRepository
import com.saker.bresys.core.data.ReminderLogRepository
import com.saker.bresys.core.data.ReminderRepository
import com.saker.bresys.core.data.ProjectRepository
import com.saker.bresys.core.data.RemoteSink
import com.saker.bresys.core.data.SyncQueue
import com.saker.bresys.core.data.RestoreIssueEntity
import com.saker.bresys.core.data.RestoreStateEntity
import com.saker.bresys.core.export.LocalDataExporter
import com.saker.bresys.core.focus.FocusRecorder
import com.saker.bresys.core.habits.HabitActions
import com.saker.bresys.core.hydration.WaterGoalRepository
import com.saker.bresys.core.items.TaskActions
import com.saker.bresys.core.notify.CupRecorder
import com.saker.bresys.core.notify.Notifier
import com.saker.bresys.core.notify.ReminderScheduler
import com.saker.bresys.core.remote.SupabaseSession
import com.saker.bresys.core.remote.SyncStatus
import com.saker.bresys.core.voice.Transcriber
import com.saker.bresys.core.voice.VoiceGrammar
import com.saker.bresys.core.weather.WeatherRepository
import java.time.Clock
import kotlinx.coroutines.flow.Flow

/**
 * Injecao manual. Um usuario, um aparelho, e nenhuma razao para pagar o custo de
 * build de um framework de injecao neste tamanho de projeto.
 *
 * `clock` existe para teste de regra de horario nao depender do relogio da maquina.
 */
interface AppContainer {
  val clock: Clock
  val events: EventRepository
  val reminders: ReminderRepository
  val reminderLogs: ReminderLogRepository
  val items: ItemRepository
  val projects: ProjectRepository
  val finance: FinanceRepository
  val financeCategories: FinanceCategoryRepository
  val financeRules: FinanceRuleRepository
  val syncQueue: SyncQueue
  val dataExporter: LocalDataExporter
  val taskActions: TaskActions
  val habitActions: HabitActions
  val focusRecorder: FocusRecorder
  val waterGoals: WaterGoalRepository
  val weather: WeatherRepository

  /** Exposto para a tela de diagnostico poder dizer se a sincronizacao esta ligada. */
  val remoteSink: RemoteSink
  val remoteSession: SupabaseSession
  val syncStatus: SyncStatus
  val appPrefs: AppPrefs
  val restoreState: Flow<RestoreStateEntity?>
  val restoreIssues: Flow<List<RestoreIssueEntity>>
  val restoreConfigured: Boolean
  suspend fun requestRestore()

  val scheduler: ReminderScheduler
  val notifier: Notifier
  val cupRecorder: CupRecorder
  val transcriber: Transcriber
  val grammar: VoiceGrammar
}
