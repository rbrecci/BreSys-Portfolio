package com.saker.bresys.feature.voice

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.di.AppContainer
import com.saker.bresys.core.ui.SectionCard
import kotlinx.coroutines.delay

/**
 * Captura por voz em uma tela só. A permissão é pedida no toque do microfone, nunca
 * no boot: pedir permissão antes de a pessoa querer usar a feature é o jeito mais
 * rápido de ela ser negada para sempre.
 *
 * `autoStart` vem do tile e do atalho, que existem para falar sem abrir o app na
 * mão. Ele dispara o mesmo caminho do toque do microfone, inclusive o pedido de
 * permissão: tile nenhum autoriza escuta que a pessoa não autorizou.
 */
@Composable
fun VoiceCaptureScreen(
  container: AppContainer,
  hasRecordAudioPermission: () -> Boolean,
  onRequestRecordAudioPermission: ((Boolean) -> Unit) -> Unit,
  modifier: Modifier = Modifier,
  autoStart: Boolean = false,
) {
  val viewModel: VoiceViewModel = viewModel(factory = VoiceViewModel.factory(container, APP_ZONE))
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val context = LocalContext.current
  val activity = remember(context) {
    var current = context
    while (current is ContextWrapper && current !is Activity) current = current.baseContext
    current as? Activity
  }

  // Sair da tela solta o microfone, mas a recriacao da Activity no giro preserva a escuta.
  DisposableEffect(activity) {
    onDispose {
      if (activity?.isChangingConfigurations != true) viewModel.cancel()
    }
  }

  // `rememberSaveable` e o ponto da guarda: `LaunchedEffect` roda de novo quando a
  // Activity e recriada no giro da tela, e sem a marca salva a escuta reiniciaria
  // sozinha depois de ja ter sido cancelada.
  var autoStarted by rememberSaveable { mutableStateOf(false) }
  LaunchedEffect(autoStart, autoStarted) {
    if (!autoStart || autoStarted) return@LaunchedEffect
    autoStarted = true
    viewModel.onMicTap(hasRecordAudioPermission())
  }

  Column(
    modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp),
  ) {
    when (val current = state) {
      VoiceUiState.Idle ->
        SectionCard(title = "Registrar por voz") {
          Text(
            text = "Toque e fale uma frase só, como \"gastei 32 reais no mercado\" ou \"bebi um copo\".",
            style = MaterialTheme.typography.bodyMedium,
          )
          Text(
            text = "O microfone é usado só enquanto você fala, e nada é salvo antes de você conferir.",
            style = MaterialTheme.typography.bodySmall,
          )
          MicButton(onClick = { viewModel.onMicTap(hasRecordAudioPermission()) })
        }

      VoiceUiState.Unavailable ->
        SectionCard(title = "Sem reconhecimento de fala") {
          Text(
            text =
              "Este aparelho não tem serviço de reconhecimento de fala disponível. Use o registro " +
                "manual na tela Hoje.",
            style = MaterialTheme.typography.bodyMedium,
          )
        }

      is VoiceUiState.NeedsPermission ->
        if (current.permanentlyDenied) {
          SectionCard(title = "Microfone bloqueado") {
            Text(
              text =
                "O microfone foi negado em definitivo. Libere a permissão nas configurações do app " +
                  "para voltar a registrar por voz.",
              style = MaterialTheme.typography.bodyMedium,
            )
            Button(onClick = { context.startActivity(appSettings(context.packageName)) }) {
              Text("Abrir configurações do app")
            }
          }
        } else {
          SectionCard(title = "Preciso do microfone") {
            Text(
              text = "A captura por voz precisa do microfone para ouvir a frase. Sem ele não há o que interpretar.",
              style = MaterialTheme.typography.bodyMedium,
            )
            Button(
              onClick = {
                onRequestRecordAudioPermission { granted ->
                  viewModel.onPermissionResult(granted, canAskAgain = canAskMicAgain(context))
                }
              }
            ) {
              Text("Permitir microfone")
            }
          }
        }

      VoiceUiState.Listening ->
        SectionCard(title = "Ouvindo") {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CircularProgressIndicator()
            Text(text = "Fale agora.", style = MaterialTheme.typography.bodyMedium)
          }
          OutlinedButton(onClick = viewModel::cancel) { Text("Cancelar") }
        }

      VoiceUiState.Parsing ->
        SectionCard(title = "Interpretando") {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CircularProgressIndicator()
            Text(text = "Procurando o que você registrou.", style = MaterialTheme.typography.bodyMedium)
          }
        }

      is VoiceUiState.Review ->
        ConfirmationCard(
          review = current,
          onChangeType = viewModel::changeType,
          onEditTitle = viewModel::editTitle,
          onEditAmount = viewModel::editAmount,
          onEditQuantity = viewModel::editQuantity,
          onEditWhen = viewModel::editWhen,
          onSave = viewModel::save,
          onDiscard = viewModel::discard,
        )

      is VoiceUiState.Saved -> SavedCard(saved = current, onUndo = viewModel::undo, onClose = viewModel::dismissUndo)

      is VoiceUiState.Failed ->
        SectionCard(title = "Não deu para ouvir") {
          Text(text = current.message, style = MaterialTheme.typography.bodyMedium)
          MicButton(onClick = { viewModel.onMicTap(hasRecordAudioPermission()) })
        }
    }
  }
}

@Composable
private fun MicButton(onClick: () -> Unit) {
  Button(onClick = onClick, modifier = Modifier.fillMaxWidth().height(72.dp)) {
    Icon(Icons.Filled.Mic, contentDescription = null)
    Spacer(Modifier.width(8.dp))
    Text(text = "Falar", style = MaterialTheme.typography.titleMedium)
  }
}

/**
 * A barra de desfazer fecha sozinha em cinco segundos. Fechar não apaga: o copo já
 * está contado, e desfazer apaga o evento em vez de somar um negativo.
 */
@Composable
private fun SavedCard(saved: VoiceUiState.Saved, onUndo: () -> Unit, onClose: () -> Unit) {
  SectionCard(title = "Registrado") {
    Text(text = saved.label, style = MaterialTheme.typography.bodyMedium)
    if (saved.undoable) {
      LaunchedEffect(saved.eventId) {
        delay(5_000)
        onClose()
      }
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = onUndo) { Text("Desfazer") }
      }
    } else {
      Button(onClick = onClose) { Text("Registrar outro") }
    }
  }
}

private fun appSettings(packageName: String): Intent =
  Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))

private fun canAskMicAgain(context: Context): Boolean {
  var current = context
  while (current is ContextWrapper) {
    if (current is Activity) {
      return ActivityCompat.shouldShowRequestPermissionRationale(
        current,
        Manifest.permission.RECORD_AUDIO,
      )
    }
    current = current.baseContext
  }
  return false
}
