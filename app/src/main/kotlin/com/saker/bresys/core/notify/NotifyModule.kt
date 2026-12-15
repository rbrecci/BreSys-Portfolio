package com.saker.bresys.core.notify

import android.content.Context
import com.saker.bresys.core.data.DataModule

/**
 * Montagem manual do motor de notificacao. Sem framework de injecao, porque um
 * usuario e um aparelho nao pagam o custo de build de um.
 */
class NotifyModule(context: Context, data: DataModule) {

  private val appContext: Context = context.applicationContext

  val notifier: Notifier by lazy { DefaultNotifier(appContext) }

  private val calculator: NextFireCalculator by lazy { DefaultNextFireCalculator() }

  val scheduler: ReminderScheduler by lazy {
    AlarmReminderScheduler(
      context = appContext,
      reminders = data.reminders,
      logs = data.reminderLogs,
      events = data.events,
      calculator = calculator,
      clock = data.clock,
    )
  }

  val cupRecorder: CupRecorder by lazy {
    CupRecorder(
      events = data.events,
      reminders = data.reminders,
      reminderLogs = data.reminderLogs,
      notifier = notifier,
      scheduler = scheduler,
      clock = data.clock,
      onRecorded = { WidgetRefresher.refresh(appContext) },
      readWaterTarget = { data.waterGoals.readSnapshot().goal.effectiveMl },
    )
  }
}

/**
 * Ponto de entrada dos receivers.
 *
 * Receiver nao tem construtor e um alarme pode acordar o processo sem nenhuma tela
 * criada, entao nao existe `AppContainer` montado para ele. O estado pesado mora no
 * `DataModule`, que ja e unico por processo, e o que se monta aqui e so a casca de
 * notificacao em volta dele.
 */
object NotifyEntryPoint {

  @Volatile
  private var cachedData: DataModule? = null

  @Volatile
  private var cachedNotify: NotifyModule? = null

  /** A `Application` entrega o que ja montou, para o receiver reusar em vez de refazer. */
  fun install(data: DataModule, notify: NotifyModule) {
    synchronized(this) {
      cachedData = data
      cachedNotify = notify
    }
  }

  fun data(context: Context): DataModule =
    cachedData ?: DataModule.from(context.applicationContext).also { cachedData = it }

  fun notify(context: Context): NotifyModule = cachedNotify ?: synchronized(this) {
    cachedNotify ?: NotifyModule(context.applicationContext, data(context)).also {
      cachedNotify = it
    }
  }
}
