package com.saker.bresys

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.AttachMoney
import androidx.compose.material.icons.filled.Insights as InsightsMenuIcon
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Search as SearchIcon
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Today
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.items.TASK_KIND
import com.saker.bresys.feature.areas.AreaEntry
import com.saker.bresys.feature.areas.AreaGroup
import com.saker.bresys.feature.areas.AreasScreen
import com.saker.bresys.feature.body.BodyScreen
import com.saker.bresys.feature.settings.DiagnosticsScreen
import com.saker.bresys.feature.settings.DataExportScreen
import com.saker.bresys.feature.finance.FinanceScreen
import com.saker.bresys.feature.focus.FocusScreen
import com.saker.bresys.feature.habits.HabitsScreen
import com.saker.bresys.feature.insights.InsightsScreen
import com.saker.bresys.feature.items.ItemEditScreen
import com.saker.bresys.feature.items.ItemsScreen
import com.saker.bresys.feature.projects.ProjectsScreen
import com.saker.bresys.feature.reminders.ReminderEditScreen
import com.saker.bresys.feature.reminders.RemindersScreen
import com.saker.bresys.feature.projects.ProjectDetailScreen
import com.saker.bresys.feature.search.SearchScreen
import com.saker.bresys.feature.tasks.TasksScreen
import com.saker.bresys.feature.timeline.TimelineScreen
import com.saker.bresys.feature.today.TodayScreen
import com.saker.bresys.feature.voice.GrammarLabScreen
import com.saker.bresys.feature.voice.VoiceCaptureScreen
import com.saker.bresys.feature.water.ReminderHealthScreen
import com.saker.bresys.feature.water.WaterSettingsScreen
import com.saker.bresys.feature.water.WaterSettingsViewModel

private data class RootDestination(val key: NavKey, val label: String, val icon: ImageVector)

private val RootDestinations =
  listOf(
    RootDestination(Today, "Hoje", Icons.Filled.Today),
    RootDestination(Tasks, "Tarefas", Icons.Filled.TaskAlt),
    RootDestination(Habits, "Hábitos", Icons.Filled.Repeat),
    RootDestination(Focus, "Foco", Icons.Filled.Timer),
    RootDestination(Timeline, "Timeline", Icons.Filled.Timeline),
    RootDestination(Body, "Corpo", Icons.Filled.MonitorHeart),
    RootDestination(WaterSettings, "Água", Icons.Filled.WaterDrop),
    RootDestination(Reminders, "Lembretes", Icons.Filled.Notifications),
    RootDestination(Diagnostics, "Diagnóstico", Icons.Filled.BugReport),
    RootDestination(Projects, "Projetos", Icons.Filled.Code),
    RootDestination(Finance, "Finanças", Icons.Filled.AttachMoney),
    RootDestination(Insights, "Insights", Icons.Filled.InsightsMenuIcon),
    RootDestination(Items, "Registros", Icons.Filled.Inventory2),
    RootDestination(Areas, "Áreas", Icons.Filled.Apps),
  )

private val MenuDestinations =
  listOf(Today, Timeline, Items, Areas).map { key -> RootDestinations.first { it.key == key } }

private val AreaGroups =
  listOf(
    "Dia a dia" to listOf(Tasks, Habits, Focus),
    "Corpo e rotina" to listOf(Body, WaterSettings, Reminders),
    "Dinheiro e código" to listOf(Finance, Projects, Insights),
    "Sistema" to listOf(Diagnostics),
  )

private fun menuKeyOf(root: NavKey): NavKey =
  if (MenuDestinations.any { it.key == root }) root else Areas

internal val RootMenuContentPadding = 96.dp

/**
 * `openVoiceCapture` e o pedido que chegou pelo tile ou pelo atalho. Ele e consumido
 * em vez de ficar ligado porque o mesmo pedido precisa poder chegar de novo depois
 * de a pessoa voltar para Hoje, e um booleano que nunca desliga nao reabriria nada.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainNavigation(
  container: AppContainer,
  onEnsureNotificationPermission: () -> Unit,
  hasRecordAudioPermission: () -> Boolean,
  onRequestRecordAudioPermission: ((Boolean) -> Unit) -> Unit,
  openVoiceCapture: Boolean = false,
  onVoiceCaptureOpened: () -> Unit = {},
) {
  val originalViewModelStoreOwner = checkNotNull(LocalViewModelStoreOwner.current)
  val backStack = rememberNavBackStack(Today)
  val root = backStack.firstOrNull() ?: Today
  var menuExpanded by rememberSaveable { mutableStateOf(false) }
  // Com mais de uma chave na pilha a tela e de detalhe: ela mantem o voltar e nao abre o menu.
  val isTopLevel = backStack.size <= 1
  val isToday = isTopLevel && root == Today

  LaunchedEffect(isTopLevel) {
    if (!isTopLevel) menuExpanded = false
  }

  // A pilha e remontada em vez de empilhada para o botao voltar cair em Hoje em uma
  // volta, venha o pedido da tela de bloqueio ou do app aberto em outra aba.
  LaunchedEffect(openVoiceCapture) {
    if (!openVoiceCapture) return@LaunchedEffect
    backStack.clear()
    backStack.add(Today)
    backStack.add(VoiceCapture(autoStart = true))
    menuExpanded = false
    onVoiceCaptureOpened()
  }

  Scaffold(
    topBar = {
      if (isTopLevel) {
        TopAppBar(
          title = { Text(RootDestinations.firstOrNull { it.key == root }?.label.orEmpty()) },
          actions = {
            IconButton(onClick = { if (backStack.lastOrNull() != Search) backStack.add(Search) }) {
              Icon(Icons.Filled.SearchIcon, contentDescription = "Buscar eventos e registros")
            }
          },
        )
      }
    }
  ) { padding ->
    Box(modifier = Modifier.fillMaxSize().padding(padding)) {
      NavDisplay(
        backStack = backStack,
        entryDecorators = listOf(
          rememberSaveableStateHolderNavEntryDecorator(),
          rememberViewModelStoreNavEntryDecorator(),
          NavEntryDecorator<NavKey> { entry ->
            // Formularios e busca nascem vazios, e a Saude e de um lembrete por vez,
            // entao o ViewModel deles morre com a entrada.
            val ownStore =
              entry.contentKey == DataExport.toString() ||
                entry.contentKey == Body.toString() ||
                entry.contentKey == Search.toString() ||
                entry.contentKey.toString().startsWith("ItemEdit(") ||
                entry.contentKey.toString().startsWith("ReminderEdit(") ||
                entry.contentKey.toString().startsWith("ReminderHealth(")
            if (ownStore) entry.Content()
            else CompositionLocalProvider(LocalViewModelStoreOwner provides originalViewModelStoreOwner) {
              entry.Content()
            }
          },
        ),
        onBack = { backStack.removeLastOrNull() },
        modifier = Modifier.fillMaxSize(),
        entryProvider =
          entryProvider {
            entry<Areas> {
              AreasScreen(
                groups = AreaGroups.map { (label, keys) ->
                  AreaGroup(
                    label = label,
                    entries = keys.map { key ->
                      val destination = RootDestinations.first { it.key == key }
                      AreaEntry(
                        label = destination.label,
                        icon = destination.icon,
                        onOpen = {
                          backStack.clear()
                          backStack.add(destination.key)
                          menuExpanded = false
                        },
                      )
                    },
                  )
                },
              )
            }
            entry<Today> {
              TodayScreen(
                container = container,
                onOpenWaterSettings = { backStack.add(WaterSettings) },
                onOpenReminderHealth = { backStack.add(ReminderHealth(WaterSettingsViewModel.WATER_REMINDER_ID)) },
                onOpenTasks = {
                  backStack.clear()
                  backStack.add(Tasks)
                },
                onOpenHabits = {
                  backStack.clear()
                  backStack.add(Habits)
                },
                onOpenFocus = {
                  backStack.clear()
                  backStack.add(Focus)
                },
              )
            }
            entry<Focus> {
              FocusScreen(
                container = container,
                onEnsureNotificationPermission = onEnsureNotificationPermission,
              )
            }
            entry<Habits> {
              HabitsScreen(
                container = container,
                onNew = { kind ->
                  val edit = ItemEdit(kind)
                  if (backStack.lastOrNull() != edit) backStack.add(edit)
                },
                onEdit = { kind, itemId ->
                  val edit = ItemEdit(kind, itemId)
                  if (backStack.lastOrNull() != edit) backStack.add(edit)
                },
              )
            }
            entry<Tasks> {
              TasksScreen(
                container = container,
                onNew = {
                  val edit = ItemEdit(TASK_KIND)
                  if (backStack.lastOrNull() != edit) backStack.add(edit)
                },
                onEdit = { itemId ->
                  val edit = ItemEdit(TASK_KIND, itemId)
                  if (backStack.lastOrNull() != edit) backStack.add(edit)
                },
              )
            }
            entry<Timeline> { TimelineScreen(container = container) }
            entry<Body> {
              BodyScreen(
                container = container,
                onOpenWater = { backStack.add(WaterSettings) },
                onOpenReminders = { backStack.add(Reminders) },
              )
            }
            entry<Search> {
              SearchScreen(
                container = container,
                onBack = { if (backStack.size > 1) backStack.removeLastOrNull() },
                onEdit = { kind, itemId ->
                  val edit = ItemEdit(kind, itemId)
                  if (backStack.lastOrNull() != edit) backStack.add(edit)
                },
              )
            }
            entry<Finance> { FinanceScreen(container = container) }
            entry<Insights> { InsightsScreen(container = container) }
            entry<Items> {
              ItemsScreen(
                container = container,
                onNew = { kind ->
                  val edit = ItemEdit(kind)
                  if (backStack.lastOrNull() != edit) backStack.add(edit)
                },
                onEdit = { kind, itemId ->
                  val edit = ItemEdit(kind, itemId)
                  if (backStack.lastOrNull() != edit) backStack.add(edit)
                },
              )
            }
            entry<ItemEdit> { key ->
              ItemEditScreen(
                container = container,
                kind = key.kind,
                itemId = key.itemId,
                onBack = { if (backStack.size > 1) backStack.removeLastOrNull() },
              )
            }
            entry<Projects> {
              ProjectsScreen(
                container = container,
                onOpenProject = { slug ->
                  val detail = ProjectDetail(slug)
                  if (backStack.lastOrNull() != detail) backStack.add(detail)
                },
              )
            }
            entry<ProjectDetail> { key ->
              ProjectDetailScreen(
                container = container,
                slug = key.slug,
                onBack = { if (backStack.size > 1) backStack.removeLastOrNull() },
              )
            }
            entry<VoiceCapture> { key ->
              VoiceCaptureScreen(
                container = container,
                hasRecordAudioPermission = hasRecordAudioPermission,
                onRequestRecordAudioPermission = onRequestRecordAudioPermission,
                autoStart = key.autoStart,
              )
            }
            entry<WaterSettings> {
              WaterSettingsScreen(
                container = container,
                onEnsureNotificationPermission = onEnsureNotificationPermission,
                onDone = { if (backStack.size > 1) backStack.removeLastOrNull() },
              )
            }
            entry<Reminders> {
              RemindersScreen(
                container = container,
                onNew = {
                  val edit = ReminderEdit()
                  if (backStack.lastOrNull() != edit) backStack.add(edit)
                },
                onEdit = { reminderId ->
                  val edit = ReminderEdit(reminderId)
                  if (backStack.lastOrNull() != edit) backStack.add(edit)
                },
                onOpenWater = { backStack.add(WaterSettings) },
                onOpenHealth = { reminderId ->
                  val health = ReminderHealth(reminderId)
                  if (backStack.lastOrNull() != health) backStack.add(health)
                },
              )
            }
            entry<ReminderEdit> { key ->
              ReminderEditScreen(
                container = container,
                reminderId = key.reminderId,
                onEnsureNotificationPermission = onEnsureNotificationPermission,
                onBack = { if (backStack.size > 1) backStack.removeLastOrNull() },
              )
            }
            entry<ReminderHealth> { key ->
              ReminderHealthScreen(
                container = container,
                reminderId = key.reminderId,
                onOpenDiagnostics = { backStack.add(Diagnostics) },
                onOpenSettings = {
                  backStack.add(
                    if (key.reminderId == WaterSettingsViewModel.WATER_REMINDER_ID) WaterSettings
                    else ReminderEdit(key.reminderId),
                  )
                },
              )
            }
            entry<Diagnostics> {
              DiagnosticsScreen(
                container = container,
                onOpenGrammarLab = { backStack.add(GrammarLab) },
                onOpenDataExport = {
                  if (backStack.lastOrNull() != DataExport) backStack.add(DataExport)
                },
                onOpenReminderHealth = {
                  val health = ReminderHealth(WaterSettingsViewModel.WATER_REMINDER_ID)
                  if (backStack.lastOrNull() != health) backStack.add(health)
                },
              )
            }
            entry<GrammarLab> { GrammarLabScreen(container = container) }
            entry<DataExport> {
              DataExportScreen(
                container = container,
                onBack = { if (backStack.size > 1) backStack.removeLastOrNull() },
              )
            }
          },
      )
      BackHandler(enabled = isTopLevel && menuExpanded) { menuExpanded = false }
      if (isTopLevel) {
        if (isToday) {
          FloatingActionButton(
            onClick = { backStack.add(VoiceCapture()) },
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 88.dp, bottom = 16.dp),
          ) {
            Icon(Icons.Filled.Mic, contentDescription = "Registrar por voz")
          }
        }
        RootMenu(
          root = root,
          expanded = menuExpanded,
          onToggle = { menuExpanded = !menuExpanded },
          onSelect = { destination ->
            backStack.clear()
            backStack.add(destination.key)
            menuExpanded = false
          },
          modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
        )
      }
    }
  }
}

@Composable
private fun RootMenu(
  root: NavKey,
  expanded: Boolean,
  onToggle: () -> Unit,
  onSelect: (RootDestination) -> Unit,
  modifier: Modifier = Modifier,
) {
  BoxWithConstraints(modifier = modifier) {
    AnimatedVisibility(
      visible = expanded,
      modifier = Modifier.align(Alignment.BottomEnd),
      enter = expandVertically(expandFrom = Alignment.Bottom) + fadeIn(),
      exit = shrinkVertically(shrinkTowards = Alignment.Bottom) + fadeOut(),
    ) {
      Surface(
        shape = RoundedCornerShape(percent = 50),
        color = MaterialTheme.colorScheme.surfaceContainer,
        shadowElevation = 4.dp,
      ) {
        Column(
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(4.dp),
          modifier = Modifier
            .heightIn(max = (maxHeight - 8.dp).coerceAtLeast(0.dp))
            .padding(top = 8.dp, bottom = 4.dp),
        ) {
          Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
          ) {
            MenuDestinations.forEach { destination ->
              Surface(
                shape = CircleShape,
                color = if (menuKeyOf(root) == destination.key) {
                  MaterialTheme.colorScheme.secondaryContainer
                } else {
                  MaterialTheme.colorScheme.surfaceContainer
                },
              ) {
                IconButton(
                  onClick = { onSelect(destination) },
                  modifier = Modifier.semantics { contentDescription = destination.label },
                ) {
                  Icon(destination.icon, contentDescription = null)
                }
              }
            }
          }
          IconButton(onClick = onToggle, modifier = Modifier.semantics { contentDescription = "Fechar menu" }) {
            Icon(Icons.Filled.Close, contentDescription = null)
          }
        }
      }
    }
    if (!expanded) {
      FloatingActionButton(onClick = onToggle, modifier = Modifier.align(Alignment.BottomEnd)) {
        Icon(Icons.Filled.Menu, contentDescription = "Abrir menu")
      }
    }
  }
}
