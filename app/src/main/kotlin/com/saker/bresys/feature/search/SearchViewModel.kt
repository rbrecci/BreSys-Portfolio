package com.saker.bresys.feature.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.saker.bresys.core.data.EventRepository
import com.saker.bresys.core.data.Item
import com.saker.bresys.core.data.ItemRepository
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.TimelineFilter
import com.saker.bresys.core.items.ItemKinds
import com.saker.bresys.core.search.searchItems
import com.saker.bresys.core.search.searchTerms
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

data class SearchUiState(
  val query: String = "",
  val items: List<Item> = emptyList(),
  val events: List<Event> = emptyList(),
)

class SearchViewModel(items: ItemRepository, events: EventRepository) : ViewModel() {
  private val text = MutableStateFlow("")
  val query: StateFlow<String> = text

  private val kindLabels = ItemKinds.associate { it.kind to it.label }
  private val allItems = combine(ItemKinds.map { items.observeByKind(it.kind) }) { lists ->
    lists.flatMap { it }
  }

  @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
  val uiState: StateFlow<SearchUiState> =
    text
      .debounce(250)
      .map { it.trim() }
      .distinctUntilChanged()
      .flatMapLatest { current ->
        if (searchTerms(current).isEmpty()) {
          flowOf(SearchUiState(query = current))
        } else {
          combine(
            allItems,
            events.observeTimeline(
              TimelineFilter(query = current, statuses = setOf(EventStatus.CONFIRMED, EventStatus.PENDING)),
              limit = 30,
            ),
          ) { records, matches ->
            SearchUiState(
              query = current,
              items = searchItems(records, current) { kind -> kindLabels.getValue(kind) },
              events = matches,
            )
          }
        }
      }
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SearchUiState())

  fun setQuery(query: String) {
    text.value = query
  }

  companion object {
    fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
      initializer { SearchViewModel(items = container.items, events = container.events) }
    }
  }
}
