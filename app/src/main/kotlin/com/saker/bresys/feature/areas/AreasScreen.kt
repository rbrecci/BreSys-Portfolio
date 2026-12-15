package com.saker.bresys.feature.areas

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.saker.bresys.RootMenuContentPadding

data class AreaEntry(val label: String, val icon: ImageVector, val onOpen: () -> Unit)

data class AreaGroup(val label: String, val entries: List<AreaEntry>)

@Composable
fun AreasScreen(groups: List<AreaGroup>) {
  LazyColumn(
    modifier = Modifier.fillMaxSize(),
    contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = RootMenuContentPadding),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    groups.forEach { group ->
      item {
        Text(group.label, style = MaterialTheme.typography.titleMedium)
      }
      items(group.entries) { entry ->
        Card(modifier = Modifier.fillMaxWidth().clickable(onClick = entry.onOpen)) {
          Row(
            modifier = Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(entry.icon, contentDescription = null, modifier = Modifier.size(24.dp))
            Text(entry.label, style = MaterialTheme.typography.titleMedium)
          }
        }
      }
    }
  }
}
