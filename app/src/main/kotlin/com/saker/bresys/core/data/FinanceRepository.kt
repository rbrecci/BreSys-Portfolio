package com.saker.bresys.core.data

import com.saker.bresys.core.remote.SelectResult
import java.io.IOException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.YearMonth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject

data class FinanceAccount(
  val id: String,
  val name: String,
  val type: String,
  val balanceCents: Long?,
  val creditLimitCents: Long?,
  val dueDay: Int?,
  val closeDay: Int? = null,
)

data class FinanceTransaction(
  val id: String,
  val accountId: String?,
  val occurredAt: Instant,
  val amountCents: Long,
  val description: String?,
  val merchant: String?,
  val categoryId: String?,
  val pluggyCategory: String?,
  val pending: Boolean,
  val categorySource: String? = null,
  val essential: Boolean? = null,
  val recurring: Boolean = false,
)

data class FinanceCategory(val id: String, val slug: String, val name: String, val essential: Boolean)

data class FinanceItem(
  val id: String,
  val institution: String?,
  val status: String?,
  val error: String?,
  val lastSyncedAt: Instant?,
)

data class FinanceDashboard(
  val accounts: List<FinanceAccount>,
  val transactions: List<FinanceTransaction>,
  val categories: List<FinanceCategory>,
  val items: List<FinanceItem>,
  val lastConnectorRun: ConnectorRun?,
  val previousMonth: List<FinanceTransaction> = emptyList(),
  // false em snapshot anterior a versao 2: previousMonth vazio la nao quer dizer mes sem movimento
  val previousMonthKnown: Boolean = true,
)

sealed interface FinanceRepositoryState {
  data object Empty : FinanceRepositoryState

  data class Cached(val dashboard: FinanceDashboard, val fetchedAt: Instant) : FinanceRepositoryState
}

sealed interface FinanceRefreshResult {
  data class Refreshed(val fetchedAt: Instant) : FinanceRefreshResult

  data class CacheStillValid(val fetchedAt: Instant) : FinanceRefreshResult

  data class Failed(val cause: Exception, val cachedAt: Instant?) : FinanceRefreshResult
}

// Sobe quando o snapshot ganha campo que o app novo precisa ler do servidor, para a primeira abertura buscar tudo.
private const val FINANCE_CACHE_VERSION = 2

class RoomFinanceRepository(
  private val cache: RemoteCacheDao,
  private val remoteSelect: suspend (String, String) -> SelectResult,
  private val clock: Clock,
) : FinanceRepository {
  private val refreshMutex = Mutex()

  internal suspend fun readSnapshot(): FinanceRepositoryState =
    cache.get(cacheKey(clock.instant()))?.toState() ?: FinanceRepositoryState.Empty

  @OptIn(ExperimentalCoroutinesApi::class)
  override fun observe(): Flow<FinanceRepositoryState> =
    flow {
      while (true) {
        val now = clock.instant()
        emit(cacheKey(now))
        val nextMonth = YearMonth.from(now.atZone(APP_ZONE)).plusMonths(1)
          .atDay(1).atStartOfDay(APP_ZONE).toInstant()
        delay(Duration.between(now, nextMonth).toMillis().coerceAtLeast(1))
      }
    }.distinctUntilChanged().flatMapLatest { key -> cache.observe(key) }
      .map { entry -> entry?.toState() ?: FinanceRepositoryState.Empty }
      .catch { emit(FinanceRepositoryState.Empty) }

  override suspend fun refresh(force: Boolean): FinanceRefreshResult = refreshMutex.withLock {
    val key = cacheKey(clock.instant())
    val previous = cache.get(key)
    val now = clock.instant()
    val cachedDashboard = previous?.decodeDashboard()
    if (!force && previous != null && cachedDashboard != null &&
      previous.fetchedAt.isAfter(now.minus(Duration.ofHours(1))) && previous.hasCurrentVersion()
    ) return@withLock FinanceRefreshResult.CacheStillValid(previous.fetchedAt)

    try {
      val dashboard = fetchDashboard(now)
      cache.upsert(RemoteCacheEntity(key, dataJson.encodeToString(dashboard.toCache()), now))
      FinanceRefreshResult.Refreshed(now)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (failure: Exception) {
      FinanceRefreshResult.Failed(failure, previous?.takeIf { cachedDashboard != null }?.fetchedAt)
    }
  }

  private suspend fun fetchDashboard(now: Instant): FinanceDashboard {
    val month = YearMonth.from(now.atZone(APP_ZONE))
    val from = month.atDay(1).atStartOfDay(APP_ZONE).toInstant()
    val to = month.plusMonths(1).atDay(1).atStartOfDay(APP_ZONE).toInstant()
    val previousFrom = month.minusMonths(1).atDay(1).atStartOfDay(APP_ZONE).toInstant()
    val accounts = selectRows<FinanceAccountRow>(
      "accounts", "select=id,name,type,balance_cents,credit_limit_cents,due_day,close_day&order=name.asc",
    ).map { FinanceAccount(it.id, it.name, it.type, it.balanceCents, it.creditLimitCents, it.dueDay, it.closeDay) }
    val transactions = selectTransactions(from, to)
    val previousMonth = selectTransactions(previousFrom, from)
    val categories = selectRows<FinanceCategoryRow>(
      "categories", "select=id,slug,name,essential&order=name.asc",
    ).map { FinanceCategory(it.id, it.slug, it.name, it.essential) }
    val items = selectRows<FinanceItemRow>(
      "pluggy_items", "select=id,institution,status,error,last_synced_at&order=institution.asc",
    ).map { FinanceItem(it.id, it.institution, it.status, it.error, it.lastSyncedAt?.let(::parseInstant)) }
    val lastRun = selectRows<FinanceConnectorRunRow>(
      "connector_runs",
      "select=id,connector,started_at,finished_at,status,error,stats&connector=eq.pluggy&order=started_at.desc&limit=1",
    ).firstOrNull()?.toModel()
    return FinanceDashboard(accounts, transactions, categories, items, lastRun, previousMonth)
  }

  private suspend fun selectTransactions(from: Instant, to: Instant): List<FinanceTransaction> =
    selectRows<FinanceTransactionRow>(
      "transactions",
      "select=id,account_id,occurred_at,amount_cents,description,merchant,category_id,pluggy_category,pending,category_source,essential,recurring&occurred_at=gte.$from&occurred_at=lt.$to&order=occurred_at.desc",
    ).map { it.toModel() }

  private suspend inline fun <reified T> selectRows(table: String, query: String): List<T> =
    when (val result = remoteSelect(table, query)) {
      is SelectResult.Success -> dataJson.decodeFromString(result.body)
      SelectResult.Unauthorized -> throw IOException("Sessao recusada pelo servidor")
      is SelectResult.Rejected -> throw IOException("HTTP ${result.status}: ${result.body.orEmpty()}")
      is SelectResult.Unavailable -> throw result.cause
    }

  private fun cacheKey(now: Instant): String = "finance-dashboard-${YearMonth.from(now.atZone(APP_ZONE))}"

  private fun RemoteCacheEntity.decodeDashboard(): FinanceDashboard? =
    try { dataJson.decodeFromString<FinanceDashboardCache>(json).toModel() } catch (_: Exception) { null }

  private fun RemoteCacheEntity.hasCurrentVersion(): Boolean =
    try { dataJson.decodeFromString<FinanceDashboardCache>(json).version >= FINANCE_CACHE_VERSION } catch (_: Exception) { false }

  private fun RemoteCacheEntity.toState(): FinanceRepositoryState {
    val dashboard = decodeDashboard() ?: return FinanceRepositoryState.Empty
    return FinanceRepositoryState.Cached(dashboard, fetchedAt)
  }

  private fun FinanceDashboard.toCache(): FinanceDashboardCache = FinanceDashboardCache(
    accounts.map { FinanceAccountRow(it.id, it.name, it.type, it.balanceCents, it.creditLimitCents, it.dueDay, it.closeDay) },
    transactions.map { it.toRow() },
    categories.map { FinanceCategoryRow(it.id, it.slug, it.name, it.essential) },
    items.map { FinanceItemRow(it.id, it.institution, it.status, it.error, it.lastSyncedAt?.toString()) },
    lastConnectorRun?.let { FinanceConnectorRunRow.fromModel(it) },
    previousMonth.map { it.toRow() },
    FINANCE_CACHE_VERSION,
  )

  private fun FinanceTransaction.toRow(): FinanceTransactionRow = FinanceTransactionRow(
    id, accountId, occurredAt.toString(), amountCents, description,
    merchant, categoryId, pluggyCategory, pending, categorySource, essential, recurring,
  )

  private fun FinanceTransactionRow.toModel(): FinanceTransaction = FinanceTransaction(
    id, accountId, parseInstant(occurredAt), amountCents, description,
    merchant, categoryId, pluggyCategory, pending, categorySource, essential, recurring,
  )

  private fun FinanceDashboardCache.toModel(): FinanceDashboard = FinanceDashboard(
    accounts.map { FinanceAccount(it.id, it.name, it.type, it.balanceCents, it.creditLimitCents, it.dueDay, it.closeDay) },
    transactions.map { it.toModel() },
    categories.map { FinanceCategory(it.id, it.slug, it.name, it.essential) },
    items.map { FinanceItem(it.id, it.institution, it.status, it.error, it.lastSyncedAt?.let(::parseInstant)) },
    lastConnectorRun?.toModel(),
    previousMonth.map { it.toModel() },
    version >= FINANCE_CACHE_VERSION,
  )

  private fun parseInstant(value: String): Instant = OffsetDateTime.parse(value).toInstant()
}

@Serializable
private data class FinanceAccountRow(
  val id: String,
  val name: String,
  val type: String,
  @SerialName("balance_cents") val balanceCents: Long?,
  @SerialName("credit_limit_cents") val creditLimitCents: Long?,
  @SerialName("due_day") val dueDay: Int?,
  @SerialName("close_day") val closeDay: Int? = null,
)

@Serializable
private data class FinanceTransactionRow(
  val id: String,
  @SerialName("account_id") val accountId: String?,
  @SerialName("occurred_at") val occurredAt: String,
  @SerialName("amount_cents") val amountCents: Long,
  val description: String?,
  val merchant: String?,
  @SerialName("category_id") val categoryId: String?,
  @SerialName("pluggy_category") val pluggyCategory: String?,
  val pending: Boolean,
  @SerialName("category_source") val categorySource: String? = null,
  val essential: Boolean? = null,
  val recurring: Boolean = false,
)

@Serializable
private data class FinanceCategoryRow(val id: String, val slug: String, val name: String, val essential: Boolean)

@Serializable
private data class FinanceItemRow(
  val id: String,
  val institution: String?,
  val status: String?,
  val error: String?,
  @SerialName("last_synced_at") val lastSyncedAt: String?,
)

@Serializable
private data class FinanceConnectorRunRow(
  val id: String,
  val connector: String,
  @SerialName("started_at") val startedAt: String,
  @SerialName("finished_at") val finishedAt: String?,
  val status: String,
  val error: String?,
  val stats: JsonObject = JsonObject(emptyMap()),
) {
  fun toModel(): ConnectorRun = ConnectorRun(
    id, connector, OffsetDateTime.parse(startedAt).toInstant(),
    finishedAt?.let { OffsetDateTime.parse(it).toInstant() }, status, error, stats,
  )

  companion object {
    fun fromModel(run: ConnectorRun): FinanceConnectorRunRow = FinanceConnectorRunRow(
      run.id, run.connector, run.startedAt.toString(), run.finishedAt?.toString(),
      run.status, run.error, run.stats,
    )
  }
}

@Serializable
private data class FinanceDashboardCache(
  val accounts: List<FinanceAccountRow>,
  val transactions: List<FinanceTransactionRow>,
  val categories: List<FinanceCategoryRow>,
  val items: List<FinanceItemRow>,
  val lastConnectorRun: FinanceConnectorRunRow?,
  val previousMonth: List<FinanceTransactionRow> = emptyList(),
  val version: Int = 1,
)
