package com.saker.bresys.core.data

import android.content.Context
import androidx.room.withTransaction
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.saker.bresys.core.finance.projectCategoryOverrides
import com.saker.bresys.core.export.LocalDataExporter
import com.saker.bresys.core.hydration.WaterGoalRepository
import com.saker.bresys.core.notify.NotifyEntryPoint
import com.saker.bresys.core.remote.RemoteModule
import com.saker.bresys.core.remote.RemoteSource
import com.saker.bresys.core.remote.SupabaseSession
import com.saker.bresys.core.weather.OpenMeteoClient
import com.saker.bresys.core.weather.WeatherConnectivity
import com.saker.bresys.core.weather.WeatherRepository
import java.io.File
import java.time.Clock
import java.time.ZoneId
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob

/** Fuso de apresentacao do app. O dado e gravado em UTC e lido neste fuso. */
val APP_ZONE: ZoneId = ZoneId.of("America/Sao_Paulo")

internal fun composeRestoreCoordinator(
  source: RemoteSource,
  dao: RestoreDao,
  queueDao: SyncQueueDao,
  ownerId: suspend () -> String?,
  clock: Clock,
  mutex: Mutex,
  inTransaction: suspend (suspend () -> Unit) -> Unit,
  finalizeScheduling: suspend () -> Unit,
  authRejected: () -> Boolean = { false },
): RestoreCoordinator {
  val writer = RoomRestoreWriter(dao, queueDao, RestoreMergePolicy(), clock, inTransaction)
  return RestoreCoordinator(source, writer::applyPage, dao, ownerId, clock, mutex, finalizeScheduling, authRejected)
}

internal suspend fun restoreOwnerId(session: SupabaseSession): String? =
  if (session.accessToken() == null) null else session.userId()

/**
 * Montagem da camada de dados. O container do app consome daqui em vez de
 * construir Room e repositorio na mao.
 *
 * `from` existe porque o `SyncWorker` nasce fora do ciclo de vida do app e precisa
 * da mesma instancia de base: duas instancias de Room apontando para o mesmo
 * arquivo e invalidacao de query perdida.
 */
class DataModule(context: Context) {
  private val appContext: Context = context.applicationContext

  val clock: Clock by lazy { Clock.system(APP_ZONE) }

  val database: BreSysDatabase by lazy { BreSysDatabase.build(appContext) }

  val dataExporter: LocalDataExporter by lazy {
    LocalDataExporter(RoomExportReader(database)::readSnapshot, File(appContext.cacheDir, "exports"), clock, Dispatchers.IO)
  }

  /**
   * Ponto unico de troca do destino remoto. O modulo remoto decide sozinho entre o sink
   * de verdade e o `Noop`, lendo a credencial do build: sem configuracao preenchida a
   * sincronizacao nasce desligada e a fila continua registrando local.
   */
  val remote: RemoteModule by lazy { RemoteModule(appContext, clock) }

  val remoteSink: RemoteSink by lazy {
    if (remote.credentials.isComplete) remote.sink else NoopRemoteSink()
  }

  val appPrefs: AppPrefs by lazy { AppPrefs(appContext) }

  private val weatherScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Default) }
  private val weatherConnectivity by lazy { WeatherConnectivity(appContext) }

  val weather: WeatherRepository by lazy {
    val client = OpenMeteoClient()
    WeatherRepository(
      preferences = appPrefs.observeWeather(),
      saveCity = appPrefs::saveWeatherCity,
      saveCache = appPrefs::saveWeatherCache,
      fetchWeather = client::fetchWeather,
      searchCities = client::searchCities,
      connectivity = weatherConnectivity.online,
      scope = weatherScope,
      clock = clock,
    )
  }

  val waterGoals: WaterGoalRepository by lazy {
    WaterGoalRepository(events, reminders, appPrefs.observeWeather(), weather.observe(), weather::readSnapshot, clock)
  }

  val syncQueue: SyncQueue by lazy { RoomSyncQueue(database.syncQueue(), clock) }

  internal val syncMutex = Mutex()

  val restoreState by lazy { database.restore().observeState() }
  val restoreIssues by lazy { database.restore().observeIssues() }

  internal val restoreCoordinator: RestoreCoordinator by lazy {
    composeRestoreCoordinator(
      source = remote.source, dao = database.restore(), queueDao = database.syncQueue(),
      ownerId = { restoreOwnerId(remote.session) },
      authRejected = { remote.session.credentialsRejected },
      clock = clock, mutex = syncMutex,
      inTransaction = { block -> database.withTransaction { block() } },
      finalizeScheduling = { NotifyEntryPoint.notify(appContext).scheduler.restoreSchedules() },
    )
  }

  suspend fun enqueueRestore(manual: Boolean = false) {
    val state = database.restore().state() ?: return
    if (!manual && state.phase in listOf(RestorePhase.SKIPPED, RestorePhase.COMPLETE, RestorePhase.PARTIAL)) return
    val request = OneTimeWorkRequestBuilder<RestoreWorker>()
      .setInputData(workDataOf(RESTORE_MANUAL_KEY to manual))
      .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
      .build()
    WorkManager.getInstance(appContext).enqueueUniqueWork(RESTORE_WORK_NAME, ExistingWorkPolicy.KEEP, request)
  }

  val events: EventRepository by lazy {
    RoomEventRepository(database.events(), syncQueue, clock) { block -> database.withTransaction { block() } }
  }

  val reminders: ReminderRepository by lazy {
    RoomReminderRepository(database.reminders(), syncQueue, clock) { block -> database.withTransaction { block() } }
  }

  val reminderLogs: ReminderLogRepository by lazy {
    RoomReminderLogRepository(database.reminderLogs(), syncQueue, clock) { block -> database.withTransaction { block() } }
  }

  val items: ItemRepository by lazy {
    RoomItemRepository(database.items(), syncQueue, clock) { block -> database.withTransaction { block() } }
  }

  val projects: ProjectRepository by lazy {
    RoomProjectRepository(database.remoteCache(), remote.reader::select, clock)
  }

  private val rawFinance: RoomFinanceRepository by lazy {
    RoomFinanceRepository(database.remoteCache(), remote.reader::select, clock)
  }

  val financeCategories: FinanceCategoryRepository by lazy {
    RoomFinanceCategoryRepository(
      database.transactionCategoryOverrides(), database.syncQueue(), clock,
      rawFinance::readSnapshot, { block -> database.withTransaction { block() } },
    )
  }

  val financeRules: FinanceRuleRepository by lazy {
    RoomFinanceRuleRepository(
      database.rules(), database.syncQueue(), clock,
      rawFinance::readSnapshot, { block -> database.withTransaction { block() } },
    )
  }

  val finance: FinanceRepository by lazy {
    object : FinanceRepository by rawFinance {
      override fun observe() = combine(rawFinance.observe(), financeCategories.observe()) { state, choices ->
        projectCategoryOverrides(state, choices).state
      }
    }
  }

  companion object {
    @Volatile
    private var instance: DataModule? = null

    fun from(context: Context): DataModule =
      instance ?: synchronized(this) {
        instance ?: DataModule(context).also { instance = it }
      }
  }
}
