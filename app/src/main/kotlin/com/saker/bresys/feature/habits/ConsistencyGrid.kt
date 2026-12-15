package com.saker.bresys.feature.habits

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

private const val COLUMNS = 12
private const val ROWS = 7

/** 12 semanas (colunas, da mais antiga a atual) por 7 dias (linhas, segunda no topo). */
@Composable
fun ConsistencyGrid(consistency: ConsistencyState, modifier: Modifier = Modifier) {
  val done = MaterialTheme.colorScheme.primary
  val missed = MaterialTheme.colorScheme.surfaceVariant
  val outline = MaterialTheme.colorScheme.outlineVariant
  val summary = "Semanas que bateram a meta: ${consistency.hitWeeks} de $COLUMNS"

  Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Canvas(
      modifier =
        Modifier.fillMaxWidth()
          .aspectRatio(COLUMNS.toFloat() / ROWS)
          .semantics { contentDescription = summary },
    ) {
      val gap = 3.dp.toPx()
      val cell = minOf((size.width - gap * (COLUMNS - 1)) / COLUMNS, (size.height - gap * (ROWS - 1)) / ROWS)
      val radius = CornerRadius(cell / 4)
      consistency.weeks.forEachIndexed { column, week ->
        for (row in 0 until ROWS) {
          val topLeft = Offset(column * (cell + gap), row * (cell + gap))
          val square = Size(cell, cell)
          when (consistency.cellOf(week.weekStart.plusDays(row.toLong()))) {
            GridCell.DONE -> drawRoundRect(done, topLeft, square, radius)
            GridCell.MISSED -> drawRoundRect(missed, topLeft, square, radius)
            GridCell.EMPTY -> drawRoundRect(outline, topLeft, square, radius, style = Stroke(1.dp.toPx()))
          }
        }
      }
    }
    Text(summary, style = MaterialTheme.typography.bodyMedium)
  }
}
