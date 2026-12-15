package com.saker.bresys.feature.settings

import com.saker.bresys.core.export.ExportContract
import org.junit.Assert.assertEquals
import org.junit.Test

class DataExportLabelsTest {
  @Test
  fun `todo dataset do contrato tem rotulo na tela de sucesso`() {
    val sem = ExportContract.datasets.map { it.name }.filter { it !in datasetLabels }
    assertEquals(emptyList<String>(), sem)
  }
}
