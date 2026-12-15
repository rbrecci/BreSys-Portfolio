package com.saker.bresys.feature.settings

import android.content.ContentResolver
import android.net.Uri
import com.saker.bresys.core.export.ExportArtifact
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

fun exportDocumentDestination(resolver: ContentResolver): suspend (String) -> OutputStream? = { uri ->
  resolver.openOutputStream(Uri.parse(uri), "w")
}

internal suspend fun copyExportDocument(
  artifact: ExportArtifact,
  uri: String,
  openDestination: suspend (String) -> OutputStream?,
) {
  val context = currentCoroutineContext()
  context.ensureActive()
  val output = openDestination(uri) ?: throw IOException("Destino de exportação indisponível.")
  output.use {
    artifact.file.inputStream().use { input ->
      val buffer = ByteArray(64 * 1024)
      while (true) {
        context.ensureActive()
        val count = input.read(buffer)
        if (count < 0) break
        output.write(buffer, 0, count)
      }
    }
    context.ensureActive()
    output.flush()
  }
  context.ensureActive()
}
