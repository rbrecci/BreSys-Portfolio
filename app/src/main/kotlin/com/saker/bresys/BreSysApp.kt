package com.saker.bresys

import android.app.Application
import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.data.AppPrefs
import com.saker.bresys.core.data.DataModule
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
import com.saker.bresys.core.data.enqueuePeriodicSync
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.export.LocalDataExporter
import com.saker.bresys.core.focus.FocusRecorder
import com.saker.bresys.core.habits.HabitActions
import com.saker.bresys.core.hydration.WaterGoalRepository
import com.saker.bresys.core.items.TaskActions
import com.saker.bresys.core.items.enqueuePeriodicAgenda
import com.saker.bresys.core.items.runAgendaSweep
import com.saker.bresys.core.notify.CupRecorder
import com.saker.bresys.core.notify.NotifyEntryPoint
import com.saker.bresys.core.notify.NotifyModule
import com.saker.bresys.core.notify.Notifier
import com.saker.bresys.core.notify.ReminderScheduler
import com.saker.bresys.core.notify.WidgetRefresher
import com.saker.bresys.core.remote.SupabaseSession
import com.saker.bresys.core.remote.SyncStatus
import com.saker.bresys.core.voice.Transcriber
import com.saker.bresys.core.voice.VoiceGrammar
import com.saker.bresys.core.voice.VoiceModule
import com.saker.bresys.core.weather.WeatherRepository
import java.time.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

class BreSysApp : Application() {

  private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  lateinit var container: AppContainer
    private set

  override fun onCreate() {
    super.onCreate()
    val data = DataModule.from(this)
    val notify = NotifyModule(this, data)
    val voice = VoiceModule(this)
    // Um receiver acorda o processo sem tela criada, e sem isso ele montaria um
    // segundo Room apontando para o mesmo arquivo.
    NotifyEntryPoint.install(data, notify)
    container = DefaultAppContainer(data, notify, voice, applicationScope) {
      WidgetRefresher.refresh(this@BreSysApp)
    }
    applicationScope.launch { data.enqueueRestore() }
    // A politica KEEP torna esta chamada idempotente, entao abrir o app de novo nao
    // reinicia o intervalo. Sem ela o SyncWorker era codigo morto: existia e nunca
    // tinha sido agendado por ninguem.
    enqueuePeriodicSync(this)
    enqueuePeriodicAgenda(this)
    // Varredura ao abrir: a periodica de 12 h pode ser adiada pela MIUI. Falha aqui nao pode
    // derrubar o app, e o Diagnostico mostra a varredura que nao gravou o carimbo.
    applicationScope.launch { runCatching { runAgendaSweep(this@BreSysApp) } }
  }
}

/** Composicao dos dois modulos de `core` no contrato que as telas consomem. */
class DefaultAppContainer(
  private val data: DataModule,
  notify: NotifyModule,
  voice: VoiceModule,
  scope: CoroutineScope,
  onWaterGoalChanged: () -> Unit,
) : AppContainer {
  override val clock: Clock = data.clock
  override val events: EventRepository = data.events
  override val reminders: ReminderRepository = data.reminders
  override val reminderLogs: ReminderLogRepository = data.reminderLogs
  override val items: ItemRepository = data.items
  override val projects: ProjectRepository = data.projects
  override val finance: FinanceRepository = data.finance
  override val financeCategories: FinanceCategoryRepository = data.financeCategories
  override val financeRules: FinanceRuleRepository = data.financeRules
  override val syncQueue: SyncQueue = data.syncQueue
  override val dataExporter: LocalDataExporter = data.dataExporter
  override val taskActions: TaskActions = TaskActions(data.events, data.items, data.clock, APP_ZONE)
  override val habitActions: HabitActions = HabitActions(data.events, data.clock, APP_ZONE)
  override val waterGoals: WaterGoalRepository = data.waterGoals
  override val weather: WeatherRepository = data.weather
  override val focusRecorder: FocusRecorder =
    FocusRecorder(
      data.events,
      data.clock,
      data.appPrefs::focusSession,
      data.appPrefs::saveFocusSession,
      data.appPrefs::clearFocusSession,
    )
  override val remoteSink: RemoteSink = data.remoteSink
  override val remoteSession: SupabaseSession = data.remote.session
  override val syncStatus: SyncStatus = data.remote.status
  override val appPrefs: AppPrefs = data.appPrefs
  override val restoreState = data.restoreState
  override val restoreIssues = data.restoreIssues
  override val restoreConfigured: Boolean = data.remote.source.isConfigured
  override suspend fun requestRestore() = data.enqueueRestore(manual = true)
  override val scheduler: ReminderScheduler = notify.scheduler
  override val notifier: Notifier = notify.notifier
  override val cupRecorder: CupRecorder = notify.cupRecorder
  override val transcriber: Transcriber = voice.transcriber
  override val grammar: VoiceGrammar = voice.grammar

  init {
    scope.launch { waterGoals.observe().collect { onWaterGoalChanged() } }
  }
}
