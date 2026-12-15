package com.saker.bresys.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.saker.bresys.RootMenuContentPadding
import com.saker.bresys.core.data.Reminder
import com.saker.bresys.core.data.ReminderKind
import com.saker.bresys.core.data.SYNC_NOW_WORK_NAME
import com.saker.bresys.core.data.RESTORE_WORK_NAME
import com.saker.bresys.core.data.enqueueSyncNow
import com.saker.bresys.core.items.AgendaPlanner
import com.saker.bresys.core.notify.CupTileService
import com.saker.bresys.core.notify.MiuiSetup
import com.saker.bresys.core.notify.Notifier
import com.saker.bresys.core.notify.VoiceTileService
import com.saker.bresys.core.ui.SectionCard
import com.saker.bresys.core.ui.formatDayHour
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.launch

/**
 * Tela de diagnostico do motor de lembretes.
 *
 * A regra da tela e nao mentir. O que tem API de leitura aparece como concedido ou
 * faltando; o que a MIUI esconde aparece como nao verificavel, com o botao que abre
 * a tela certa e uma frase dizendo o que acontece sem aquilo. Um "tudo certo" falso
 * seria pior que admitir que o app nao consegue medir.
 */
@Composable
fun DiagnosticsScreen(
  container: com.saker.bresys.core.di.AppContainer,
  onOpenGrammarLab: () -> Unit,
  onOpenReminderHealth: () -> Unit,
  onOpenDataExport: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val viewModel: DiagnosticsViewModel = viewModel(
    factory = DiagnosticsViewModel.factory(container),
  )
  LaunchedEffect(viewModel) { viewModel.reread() }
  val github by viewModel.github.collectAsStateWithLifecycle()
  val pluggy by viewModel.pluggy.collectAsStateWithLifecycle()
  val restore by viewModel.restore.collectAsStateWithLifecycle()
  val agenda by viewModel.agenda.collectAsStateWithLifecycle()
  val context = LocalContext.current
  val reminders by container.reminders.observeAll().collectAsStateWithLifecycle(
    initialValue = emptyList(),
  )
  val water = reminders.firstOrNull { it.kind == ReminderKind.WATER }
  var checks by remember { mutableStateOf(readChecks(context, water, container.notifier)) }

  // Relê ao voltar da tela do sistema, que e exatamente quando o estado muda, e
  // tambem quando o lembrete troca de canal, porque o padrao de vibracao escolhido
  // decide qual canal a linha de vibracao esta lendo.
  LifecycleResumeEffect(water) {
    checks = readChecks(context, water, container.notifier)
    onPauseOrDispose { }
  }

  val pending by container.syncQueue.observePendingCount().collectAsStateWithLifecycle(
    initialValue = 0,
  )
  val conflicts by container.syncQueue.observeConflictCount().collectAsStateWithLifecycle(
    initialValue = 0,
  )
  val lastSync by container.syncStatus.observeLastSuccess().collectAsStateWithLifecycle(
    initialValue = null,
  )
  val lastFailure by container.syncStatus.observeLastFailure().collectAsStateWithLifecycle(
    initialValue = null,
  )
  val syncNow by WorkManager.getInstance(context)
    .getWorkInfosForUniqueWorkFlow(SYNC_NOW_WORK_NAME)
    .collectAsStateWithLifecycle(initialValue = emptyList())
  val syncing = syncNow.any { it.state == WorkInfo.State.RUNNING }
  val restoreWork by WorkManager.getInstance(context)
    .getWorkInfosForUniqueWorkFlow(RESTORE_WORK_NAME)
    .collectAsStateWithLifecycle(initialValue = emptyList())
  val restoring = restoreWork.any { it.state == WorkInfo.State.RUNNING }
  val restoreQueued = restoreWork.any {
    it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED
  }
  val syncEnabled = container.remoteSink.isConfigured
  val scope = rememberCoroutineScope()
  // Leitura pontual e nao fluxo: a sessao muda no ciclo do worker, nao enquanto a tela
  // esta aberta, e recarregar ao voltar da tela do sistema ja cobre o caso real.
  var hasSession by remember { mutableStateOf(false) }
  LaunchedEffect(syncEnabled) { hasSession = container.remoteSession.userId() != null }

  Column(
    modifier = modifier
      .fillMaxWidth()
      .verticalScroll(rememberScrollState())
      .padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = RootMenuContentPadding),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    SectionCard(title = "O app consegue verificar") {
      DiagnosticRow(
        label = "Permissão de notificação",
        status = statusOf(checks.notifications),
        explanation = "Sem ela o lembrete não aparece e não vibra.",
        actionLabel = "Abrir notificações",
        onAction = { MiuiSetup.openNotificationSettings(context) },
      )
      DiagnosticRow(
        label = "Vibração do canal",
        status = statusOf(checks.channelVibration),
        explanation = "O canal pode ter sido silenciado nas configurações, e o app não " +
          "reverte escolha sua.",
        actionLabel = "Abrir o canal",
        onAction = {
          val channelId = water?.channelId
          if (channelId != null) {
            MiuiSetup.openChannelSettings(context, channelId)
          } else {
            MiuiSetup.openNotificationSettings(context)
          }
        },
      )
      DiagnosticRow(
        label = "Otimização de bateria ignorada",
        status = statusOf(checks.batteryUnrestricted),
        explanation = "Com a otimização ligada o sistema adia o alarme com a tela apagada, " +
          "que é quando você esquece de beber água.",
        actionLabel = "Pedir exceção",
        onAction = { MiuiSetup.openIgnoreBatteryOptimizations(context) },
      )
      DiagnosticRow(
        label = "Alarme exato permitido",
        status = statusOf(checks.exactAlarms),
        explanation = "A hidratação não usa alarme exato de propósito. Isto fica aqui para o " +
          "dia em que existir lembrete de remédio em horário crítico.",
        actionLabel = "Abrir alarmes",
        onAction = { MiuiSetup.openExactAlarmSettings(context) },
      )
    }

    SectionCard(title = "A MIUI não deixa o app verificar") {
      DiagnosticRow(
        label = "Notificação na tela de bloqueio",
        status = NOT_VERIFIABLE,
        explanation = "Com o Android liberado, a MIUI ainda tem uma chave por app para mostrar " +
          "notificação na tela de bloqueio, e o app não consegue lê-la. Desligada, o botão " +
          "Registrar do lembrete só aparece com o aparelho desbloqueado.",
        actionLabel = "Abrir notificações do app",
        onAction = { MiuiSetup.openNotificationSettings(context) },
      )
      DiagnosticRow(
        label = "Autostart em segundo plano",
        status = NOT_VERIFIABLE,
        explanation = "Vem desligada por padrão. Sem ela a MIUI não deixa o app voltar depois " +
          "de ser morto, e o lembrete para de existir sem avisar.",
        actionLabel = "Abrir autostart",
        onAction = { MiuiSetup.openAutostart(context) },
      )
      DiagnosticRow(
        label = "Economia de bateria sem restrições",
        status = NOT_VERIFIABLE,
        explanation = "Em qualquer modo de economia a MIUI derruba o agendamento em segundo " +
          "plano.",
        actionLabel = "Abrir economia",
        onAction = { MiuiSetup.openBatterySaver(context) },
      )
      DiagnosticRow(
        label = "Travar nos recentes",
        status = NOT_VERIFIABLE,
        explanation = "Sem travar, limpar a lista de apps recentes cancela o agendamento. " +
          "Isso se faz na própria lista de recentes, no cadeado do cartão do app.",
        actionLabel = "Abrir o app nas configurações",
        onAction = { MiuiSetup.openAppSettings(context) },
      )
    }

    SectionCard(title = "Conector GitHub") {
      GithubConnectorCard(github)
    }

    SectionCard(title = "Conector Pluggy") {
      PluggyConnectorCard(pluggy)
    }

    SectionCard(title = "Seus dados") {
      Text(text = "Exporte os dados deste aparelho em JSON ou CSVs (ZIP).")
      OutlinedButton(onClick = onOpenDataExport) { Text("Exportar dados") }
    }

    SectionCard(title = "Saúde dos lembretes") {
      Text(
        text = "Horários perdidos, atrasos do sistema e disparos sem registro ficam em uma tela própria.",
        style = MaterialTheme.typography.bodySmall,
      )
      OutlinedButton(onClick = onOpenReminderHealth) {
        Text(text = "Abrir saúde dos lembretes")
      }
    }

    SectionCard(title = "Agenda de datas") {
      Text(
        text = agenda.lastSweepAt?.let { "Agenda: última varredura há ${sweepAgeText(it, container.clock.instant())}." }
          ?: "Agenda: nenhuma varredura registrada ainda.",
        style = MaterialTheme.typography.bodyMedium,
      )
      if (agenda.stale) {
        Text(
          text = "A agenda não varre há mais de ${AgendaPlanner.STALE_AFTER_HOURS} h. A MIUI pode ter " +
            "barrado o trabalho em segundo plano, e aviso de vencimento não chega sem varredura.",
          style = MaterialTheme.typography.bodyMedium,
        )
        OutlinedButton(onClick = { MiuiSetup.openAutostart(context) }) { Text(text = "Abrir autostart") }
      }
    }

    SectionCard(title = "Entrada rápida") {
      Text(
        text = "Os tiles de voz e de copo não entram sozinhos nas Configurações Rápidas: na MIUI " +
          "cada um precisa ser arrastado uma vez da gaveta de tiles disponíveis para a área " +
          "visível. Os botões abaixo pedem ao sistema para adicioná-los, e vale conferir na " +
          "gaveta depois, porque a MIUI pode ignorar o pedido sem avisar. O tile de copo " +
          "registra um copo de água em um toque, sem abrir o app.",
        style = MaterialTheme.typography.bodySmall,
      )
      if (VoiceTileService.canRequestAddTile()) {
        OutlinedButton(onClick = { VoiceTileService.requestAddTile(context) }) {
          Text(text = "Pedir para adicionar o tile de voz")
        }
        OutlinedButton(onClick = { CupTileService.requestAddTile(context) }) {
          Text(text = "Pedir para adicionar o tile de copo")
        }
      } else {
        Text(
          text = "Este Android é anterior ao 13, onde o pedido nem existe: só arrastando na mão.",
          style = MaterialTheme.typography.bodySmall,
        )
      }
      Text(
        text = "O atalho de toque longo no ícone do app não precisa de nada: ele já aparece como " +
          "\"Falar\".",
        style = MaterialTheme.typography.bodySmall,
      )
      Text(
        text = "O widget da água se adiciona pelo launcher: toque longo na tela inicial, Widgets, " +
          "BreSys. Fora dos toques, ele atualiza por ciclos de até 30 minutos, e um copo registrado " +
          "por voz só aparece nele no próximo ciclo.",
        style = MaterialTheme.typography.bodySmall,
      )
    }

    SectionCard(title = "Laboratório de frase") {
      Text(
        text = "Para ajustar a gramática de voz é preciso a frase crua que ela errou. O " +
          "laboratório interpreta texto digitado e mostra o que cada extrator consumiu, sem " +
          "gravar nada.",
        style = MaterialTheme.typography.bodySmall,
      )
      OutlinedButton(onClick = onOpenGrammarLab) { Text(text = "Abrir o laboratório") }
    }

    SectionCard(title = "Restauração dos dados") {
      Text(text = restore.message, style = MaterialTheme.typography.bodyMedium)
      if (restoreQueued && container.restoreConfigured) {
        Text(
          text = "Aguardando execução. O Android precisa de rede e pode adiar o trabalho.",
          style = MaterialTheme.typography.bodySmall,
        )
      }
      Text(
        text = restore.lastAttemptAt?.let { "Última tentativa: ${it.formatDayHour()}." }
          ?: "Nenhuma tentativa até agora.",
        style = MaterialTheme.typography.bodySmall,
      )
      Text(
        text = restore.lastSuccessAt?.let { "Última restauração completa: ${it.formatDayHour()}." }
          ?: "Nenhuma restauração completa até agora.",
        style = MaterialTheme.typography.bodySmall,
      )
      restore.error?.let { Text(text = "Motivo: $it", style = MaterialTheme.typography.bodySmall) }
      Text(text = "Pendências: ${restore.pendingCount}", style = MaterialTheme.typography.bodyMedium)
      restore.issues.forEach { issue ->
        val entity = when (issue.entity) {
          "events" -> "Evento"
          "reminders" -> "Lembrete"
          "reminder_logs" -> "Histórico de lembrete"
          else -> "Registro"
        }
        Text(
          text = "$entity ${issue.remoteId}: ${issue.reason}",
          style = MaterialTheme.typography.bodySmall,
        )
        issue.localId?.let { Text(text = "ID local: $it", style = MaterialTheme.typography.bodySmall) }
      }
      OutlinedButton(
        onClick = viewModel::restoreNow,
        enabled = container.restoreConfigured && !restoring,
      ) {
        Text(text = "Restaurar agora")
      }
    }

    SectionCard(title = "Fila de sincronização") {
      // A regra da tela vale aqui tambem: fila zerada sozinha nao prova nada, porque
      // "subiu tudo" e "o trabalho nunca rodou" produzem o mesmo zero, e na MIUI a
      // segunda hipotese e real. Por isso as quatro linhas e nao so a contagem.
      Text(
        text = if (syncEnabled) {
          "Sincronização ligada."
        } else {
          "A edição de portfólio mantém os dados neste aparelho."
        },
        style = MaterialTheme.typography.bodyMedium,
      )
      Text(
        text = if (!syncEnabled) {
          "Integrações com o servidor desativadas."
        } else if (hasSession) {
          "Sessão autenticada guardada no aparelho."
        } else {
          "Sem sessão ainda. A primeira subida faz o login sozinha."
        },
        style = MaterialTheme.typography.bodySmall,
      )
      Text(
        text = if (pending == 0) {
          "Nada esperando para subir."
        } else {
          "$pending registro(s) esperando para subir."
        },
        style = MaterialTheme.typography.bodyMedium,
      )
      Text(
        text = lastSync?.let { "Último ciclo completo em ${it.formatDayHour()}." }
          ?: "Nenhum ciclo completo até agora.",
        style = MaterialTheme.typography.bodySmall,
      )
      lastFailure?.let {
        Text(
          text = "O último ciclo parou: $it",
          style = MaterialTheme.typography.bodyMedium,
        )
      }
      if (conflicts > 0) {
        Text(
          text = "$conflicts registro(s) pararam de tentar: o servidor recusou o " +
            "conteúdo. Eles não sobem sozinhos: depois de corrigir a causa, use o botão abaixo.",
          style = MaterialTheme.typography.bodyMedium,
        )
        OutlinedButton(
          onClick = {
            scope.launch {
              container.syncQueue.requeueConflicts()
              enqueueSyncNow(context)
            }
          },
        ) {
          Text(text = "Tentar os recusados de novo")
        }
      }
      if (syncEnabled) {
        OutlinedButton(onClick = { enqueueSyncNow(context) }, enabled = !syncing) {
          Text(text = if (syncing) "Sincronizando..." else "Sincronizar agora")
        }
      }
    }
  }
}

@Composable
private fun PluggyConnectorCard(pluggy: PluggyDiagnostic) {
  val run = pluggy.run
  when {
    run == null && pluggy.cachedAt == null -> GithubLine("Sem dados do conector neste aparelho ainda.")
    run == null -> GithubLine("Nenhuma execução conhecida do conector.")
    run.status.equals("running", ignoreCase = true) ->
      GithubLine("Em andamento desde ${run.startedAt.formatDayHour()}.")
    run.status.equals("ok", ignoreCase = true) ->
      GithubLine("Concluída em ${(run.finishedAt ?: run.startedAt).formatDayHour()}.")
    run.status.equals("error", ignoreCase = true) -> {
      GithubLine("Falhou em ${(run.finishedAt ?: run.startedAt).formatDayHour()}.")
      run.error?.takeIf { it.isNotBlank() }?.let { GithubDetailLine("Motivo: $it") }
    }
    else -> GithubLine("Estado desconhecido: ${run.status}.")
  }
  if (pluggy.items.isEmpty() && pluggy.cachedAt != null) {
    GithubDetailLine("Nenhum item Pluggy encontrado na leitura salva.")
  }
  pluggy.items.forEach { item ->
    val institution = item.institution?.takeIf { it.isNotBlank() } ?: "Instituição não informada"
    val status = item.status?.takeIf { it.isNotBlank() } ?: "sem status"
    GithubLine("$institution: $status${if (item.needsAttention) " (requer atenção)" else ""}.")
    item.error?.takeIf { it.isNotBlank() }?.let { GithubDetailLine("Motivo: $it") }
    item.lastSyncedAt?.let { GithubDetailLine("Última atualização: ${it.formatDayHour()}.") }
  }
  pluggy.cachedAt?.let { GithubDetailLine("Dados lidos do Postgres em ${it.formatDayHour()}.") }
  when (val read = pluggy.read) {
    PluggyReadState.Pending -> GithubDetailLine("Consultando o servidor...")
    PluggyReadState.Current -> GithubDetailLine("Consulta feita agora.")
    PluggyReadState.CacheKept -> GithubDetailLine("Consulta pulada: o cache tem menos de uma hora.")
    is PluggyReadState.Failed -> {
      GithubDetailLine(
        "A consulta de agora falhou${read.cause?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""}.",
      )
      if (pluggy.cachedAt != null) {
        GithubDetailLine("O que aparece acima é o último cache, não uma leitura atual.")
      } else {
        GithubDetailLine("Sem rede e sem cache: não há como saber o estado do conector.")
      }
    }
  }
}

@Composable
private fun GithubConnectorCard(github: GithubDiagnostic) {
  when (val run = github.run) {
    GithubRunState.Unavailable -> GithubLine("Sem dados do conector neste aparelho ainda.")
    GithubRunState.NoRun -> GithubLine("Nenhuma execução conhecida do conector.")
    is GithubRunState.Running -> GithubLine(
      "Em andamento desde ${run.startedAt.formatDayHour()}.",
    )
    is GithubRunState.Succeeded -> {
      GithubLine("Concluída em ${(run.finishedAt ?: run.startedAt).formatDayHour()}.")
      if (run.finishedAt != null) {
        GithubDetailLine("Início: ${run.startedAt.formatDayHour()}.")
      }
    }
    is GithubRunState.Failed -> {
      GithubLine("Falhou em ${(run.finishedAt ?: run.startedAt).formatDayHour()}.")
      run.message?.takeIf { it.isNotBlank() }?.let {
        GithubDetailLine("Motivo: $it")
      }
    }
    is GithubRunState.UnknownStatus -> GithubLine(
      "Estado desconhecido: ${run.raw}. Início: ${run.startedAt.formatDayHour()}.",
    )
  }
  github.cachedAt?.let {
    GithubDetailLine("Dados lidos do Postgres em ${it.formatDayHour()}.")
  }
  when (val read = github.read) {
    GithubReadState.Pending -> GithubDetailLine("Consultando o servidor...")
    GithubReadState.Current -> GithubDetailLine("Consulta feita agora.")
    GithubReadState.CacheKept -> GithubDetailLine("Consulta pulada: o cache tem menos de uma hora.")
    is GithubReadState.Failed -> {
      GithubDetailLine(
        "A consulta de agora falhou${read.cause?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""}.",
      )
      if (github.cachedAt != null) {
        GithubDetailLine("O que aparece acima é o último cache, não uma leitura atual.")
      } else {
        GithubDetailLine("Sem rede e sem cache: não há como saber o estado do conector.")
      }
    }
  }
  GithubDetailLine(
    "Atividade de repositório privado aparece só como contagem no calendário, sem detalhe por repositório.",
  )
}

@Composable
private fun GithubLine(text: String) {
  Text(text = text, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun GithubDetailLine(text: String) {
  Text(text = text, style = MaterialTheme.typography.bodySmall)
}

private fun sweepAgeText(last: Instant, now: Instant): String {
  val age = Duration.between(last, now).coerceAtLeast(Duration.ZERO)
  return when {
    age.toMinutes() < 60 -> "${age.toMinutes()} min"
    age.toHours() < 24 -> "${age.toHours()} h"
    else -> "${age.toDays()} d"
  }
}

private const val NOT_VERIFIABLE = "Não verificável pelo app"

private fun statusOf(granted: Boolean): String = if (granted) "Concedido" else "Faltando"

@Composable
private fun DiagnosticRow(
  label: String,
  status: String,
  explanation: String,
  actionLabel: String,
  onAction: () -> Unit,
) {
  Column(
    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    verticalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(text = label, style = MaterialTheme.typography.bodyLarge)
      Text(text = status, style = MaterialTheme.typography.labelLarge)
    }
    Text(text = explanation, style = MaterialTheme.typography.bodySmall)
    OutlinedButton(onClick = onAction) { Text(text = actionLabel) }
  }
}

private data class DiagnosticsChecks(
  val notifications: Boolean,
  val channelVibration: Boolean,
  val batteryUnrestricted: Boolean,
  val exactAlarms: Boolean,
)

/**
 * Sem lembrete de agua gravado nao existe canal para ler, e a linha de vibracao
 * aparece como faltando em vez de mentir que esta concedida.
 */
private fun readChecks(
  context: android.content.Context,
  water: Reminder?,
  notifier: Notifier,
) = DiagnosticsChecks(
  notifications = MiuiSetup.notificationsGranted(context),
  channelVibration = water != null && notifier.channelVibrationEnabled(water),
  batteryUnrestricted = MiuiSetup.isIgnoringBatteryOptimizations(context),
  exactAlarms = MiuiSetup.exactAlarmsAllowed(context),
)
