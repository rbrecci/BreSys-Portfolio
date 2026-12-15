package com.saker.bresys.feature.items

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.saker.bresys.core.data.Item
import com.saker.bresys.core.data.ItemRepository
import com.saker.bresys.core.data.ProjectRepository
import com.saker.bresys.core.data.ProjectRepositoryState
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.items.ItemKindSpec
import com.saker.bresys.core.items.ItemKinds
import com.saker.bresys.core.items.RegistrosKinds
import com.saker.bresys.core.items.buildItem
import com.saker.bresys.core.items.sortedForList
import com.saker.bresys.core.items.toFormValues
import com.saker.bresys.core.items.validateForm
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ItemsUiState(
  val kind: ItemKindSpec,
  val today: LocalDate,
  val items: List<Item> = emptyList(),
)

class ItemsViewModel(
  private val items: ItemRepository,
  private val clock: Clock,
  private val zone: ZoneId,
) : ViewModel() {

  private val selectedKind = MutableStateFlow(RegistrosKinds.first().kind)

  // O dia e lido a cada inscricao, como em Hoje, para a proxima data nao ficar parada no
  // dia em que o app foi aberto.
  private val today = flow { emit(LocalDate.now(clock.withZone(zone))) }

  @OptIn(ExperimentalCoroutinesApi::class)
  val uiState: StateFlow<ItemsUiState> =
    today
      .flatMapLatest { date ->
        selectedKind.flatMapLatest { kind ->
          items.observeByKind(kind).map { rows ->
            ItemsUiState(kind = specOf(kind), today = date, items = rows.sortedForList(date))
          }
        }
      }
      .stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        ItemsUiState(kind = specOf(selectedKind.value), today = LocalDate.now(clock.withZone(zone))),
      )

  fun selectKind(kind: String) {
    selectedKind.value = kind
  }

  fun archive(id: String) {
    viewModelScope.launch { items.archive(id) }
  }

  fun delete(id: String) {
    viewModelScope.launch { items.delete(id) }
  }

  companion object {
    fun factory(container: AppContainer, zone: ZoneId): ViewModelProvider.Factory = viewModelFactory {
      initializer { ItemsViewModel(items = container.items, clock = container.clock, zone = zone) }
    }
  }
}

private fun specOf(kind: String): ItemKindSpec = ItemKinds.first { it.kind == kind }

data class ItemEditUiState(
  val spec: ItemKindSpec,
  /** Texto cru de cada campo, como foi digitado. */
  val values: Map<String, String> = emptyMap(),
  val loading: Boolean = true,
  val notFound: Boolean = false,
  val saving: Boolean = false,
  val saved: Boolean = false,
  val saveError: String? = null,
) {
  val errors: Map<String, String>
    get() = validateForm(spec, values).errors

  val canSave: Boolean
    get() = !loading && !notFound && !saving && !saved && errors.isEmpty()
}

data class ProjectOption(val slug: String, val name: String)

class ItemEditViewModel(
  private val items: ItemRepository,
  projects: ProjectRepository,
  private val spec: ItemKindSpec,
  itemId: String?,
) : ViewModel() {

  private val form = MutableStateFlow(ItemEditUiState(spec, loading = itemId != null))
  val uiState: StateFlow<ItemEditUiState> = form

  // Vazio sem cache: offline o campo de projeto so mostra o valor que o item ja tem.
  val projectOptions: StateFlow<List<ProjectOption>> =
    projects
      .observe()
      .map { state ->
        if (state is ProjectRepositoryState.Cached) {
          state.dashboard.projects.map { ProjectOption(it.slug, it.name) }
        } else {
          emptyList()
        }
      }
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

  private var existing: Item? = null

  init {
    if (itemId != null) {
      viewModelScope.launch {
        val item = items.observeByKind(spec.kind).first().firstOrNull { it.id == itemId }
        existing = item
        form.update {
          if (item == null) it.copy(loading = false, notFound = true)
          else it.copy(loading = false, values = toFormValues(spec, item))
        }
      }
    }
  }

  fun setValue(key: String, text: String) {
    form.update { if (it.saving) it else it.copy(values = it.values + (key to text), saveError = null) }
  }

  fun save() {
    val current = form.value
    if (!current.canSave) return
    // A trava antecede o launch para proteger tambem dois toques seguidos em Salvar.
    form.value = current.copy(saving = true, saveError = null)
    viewModelScope.launch {
      try {
        items.save(buildItem(spec, validateForm(spec, current.values).values, existing))
        form.update { it.copy(saved = true) }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        form.update { it.copy(saveError = "Não foi possível salvar. Tente novamente.") }
      } finally {
        form.update { it.copy(saving = false) }
      }
    }
  }

  companion object {
    fun factory(container: AppContainer, kind: String, itemId: String?): ViewModelProvider.Factory =
      viewModelFactory {
        initializer {
          ItemEditViewModel(
            items = container.items,
            projects = container.projects,
            spec = specOf(kind),
            itemId = itemId,
          )
        }
      }
  }
}
