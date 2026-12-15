package com.saker.bresys.core.items

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.saker.bresys.core.data.DataModule
import com.saker.bresys.core.data.FinanceRepositoryState
import com.saker.bresys.core.finance.BUDGET_KIND
import com.saker.bresys.core.finance.BudgetNotice
import com.saker.bresys.core.finance.budgetNotices
import com.saker.bresys.core.finance.budgetStatuses
import com.saker.bresys.core.notify.MiuiSetup
import com.saker.bresys.core.notify.NotificationChannels
import com.saker.bresys.core.notify.stableRequestCode
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val AGENDA_WORK_NAME = "bresys-agenda"

private const val AGENDA_INTERVAL_HOURS = 12L

// A varredura ao abrir o app e a periodica podem coincidir, e as duas leem e regravam o
// conjunto de avisos: sem a trava, as duas avisariam o mesmo item.
private val sweepMutex = Mutex()

/** Varredura periodica da agenda. Nao precisa de rede, entao nao pede restricao nenhuma. */
class AgendaWorker(
  appContext: Context,
  params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

  override suspend fun doWork(): ListenableWorker.Result {
    runAgendaSweep(applicationContext)
    return ListenableWorker.Result.success()
  }
}

fun enqueuePeriodicAgenda(context: Context) {
  val request = PeriodicWorkRequestBuilder<AgendaWorker>(AGENDA_INTERVAL_HOURS, TimeUnit.HOURS).build()
  WorkManager.getInstance(context).enqueueUniquePeriodicWork(
    AGENDA_WORK_NAME,
    // KEEP para o app abrir sem reiniciar o intervalo a cada vez.
    ExistingPeriodicWorkPolicy.KEEP,
    request,
  )
}

/**
 * Avisa o que a agenda pede para hoje, mais os orcamentos que chegaram a 80% ou 100% do limite
 * no mes, e grava o carimbo da varredura.
 *
 * Sem permissao de notificacao nada e mostrado e nada e marcado como avisado, para a
 * proxima varredura tentar de novo. O carimbo e gravado mesmo assim: ele diz que a
 * varredura rodou, e a falta de permissao ja tem a sua linha no Diagnostico.
 */
suspend fun runAgendaSweep(context: Context) {
  sweepMutex.withLock {
    val data = DataModule.from(context)
    val today = LocalDate.now(data.clock)
    val items = data.items.observeDated().first()
    val selection = AgendaPlanner.dedupe(
      AgendaPlanner.notices(items, today),
      data.appPrefs.agendaNotified(),
      today,
    )
    // Sem snapshot do mes (cache vazio ou virada de mes sem atualizar) nao ha o que checar, e nada e marcado.
    val budgetNotices = (data.finance.observe().first() as? FinanceRepositoryState.Cached)?.let { cached ->
      val budgets = data.items.observeByKind(BUDGET_KIND).first()
      budgetNotices(budgetStatuses(budgets, cached.dashboard), YearMonth.from(today))
        .filter { it.key !in selection.kept }
    }.orEmpty()
    val canShow = canShow(context)
    val delivered = if (canShow) selection.fresh.onEach { show(context, it) }.map { it.key } else emptyList()
    val deliveredBudget = if (canShow) budgetNotices.onEach { show(context, it) }.map { it.key } else emptyList()
    data.appPrefs.saveAgendaSweep(data.clock.instant(), selection.kept + delivered + deliveredBudget)
  }
}

private fun canShow(context: Context): Boolean {
  if (!MiuiSetup.notificationsGranted(context) || !NotificationManagerCompat.from(context).areNotificationsEnabled()) {
    return false
  }
  NotificationChannels.ensureAgenda(context)
  val manager = context.getSystemService(NotificationManager::class.java) ?: return false
  val channel = manager.getNotificationChannel(NotificationChannels.AGENDA_CHANNEL_ID) ?: return false
  return channel.importance != NotificationManager.IMPORTANCE_NONE
}

private fun show(context: Context, notice: AgendaNotice) =
  postNotification(context, notice.key, notice.item.title, textOf(notice))

private fun show(context: Context, notice: BudgetNotice) =
  postNotification(
    context,
    notice.key,
    "Orçamento do mês",
    textOf(notice),
    publicText = "Um orçamento chegou ao limite de aviso.",
  )

private fun postNotification(
  context: Context,
  key: String,
  title: String,
  text: String,
  publicText: String? = null,
) {
  val code = stableRequestCode(key)
  val builder = NotificationCompat.Builder(context, NotificationChannels.AGENDA_CHANNEL_ID)
    // Icone do framework pelo mesmo motivo do lembrete: o modulo nao tem drawable proprio ainda.
    .setSmallIcon(android.R.drawable.ic_popup_reminder)
    .setContentTitle(title)
    .setContentText(text)
    .setCategory(NotificationCompat.CATEGORY_REMINDER)
    .setAutoCancel(true)
    .setContentIntent(openAppIntent(context, code))
  // Valor em reais nao aparece na tela de bloqueio: ela mostra so a versao publica.
  if (publicText != null) {
    builder
      .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
      .setPublicVersion(
        NotificationCompat.Builder(context, NotificationChannels.AGENDA_CHANNEL_ID)
          .setSmallIcon(android.R.drawable.ic_popup_reminder)
          .setContentTitle(title)
          .setContentText(publicText)
          .build(),
      )
  }
  val notification = builder.build()
  NotificationManagerCompat.from(context).notify(code, notification)
}

private fun openAppIntent(context: Context, code: Int): PendingIntent? {
  val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return null
  return PendingIntent.getActivity(
    context,
    code,
    launch,
    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
  )
}

private fun textOf(notice: AgendaNotice): String =
  when {
    notice.daysUntil < 0 ->
      if (notice.daysUntil == -1) "Venceu há 1 dia." else "Venceu há ${-notice.daysUntil} dias."
    notice.daysUntil == 0 -> "É hoje."
    notice.daysUntil == 1 -> "É amanhã."
    else -> "Faltam ${notice.daysUntil} dias."
  }

private fun textOf(notice: BudgetNotice): String {
  val spent = formatMoney(notice.spentCents)
  val limit = formatMoney(notice.limitCents)
  val name = notice.item.title
  return if (notice.threshold >= 100) {
    "Orçamento $name estourado: $spent de $limit."
  } else {
    "Orçamento $name: ${notice.percent}% usado, $spent de $limit."
  }
}

private fun formatMoney(cents: Long): String = String.format(Locale.forLanguageTag("pt-BR"), "R$ %.2f", cents / 100.0)
