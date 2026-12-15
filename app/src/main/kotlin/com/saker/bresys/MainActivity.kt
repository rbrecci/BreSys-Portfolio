package com.saker.bresys

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import com.saker.bresys.core.ui.BreSysTheme

class MainActivity : ComponentActivity() {

  /**
   * Pedido de captura por voz vindo do tile ou do atalho. Fica em estado porque com
   * `launchMode="singleTop"` ele tambem chega depois de a tela estar montada, pelo
   * `onNewIntent`, e nesse caminho nao existe `onCreate` para ler a intent.
   */
  private var voiceCaptureRequested by mutableStateOf(false)

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)

    // Com estado salvo a Activity esta sendo recriada, tipicamente no giro da tela, e
    // `getIntent` devolve a mesma intent de antes. Reler o destino ali reabriria a
    // captura sozinha depois de a pessoa ter voltado para outra tela.
    if (savedInstanceState == null) voiceCaptureRequested = wantsVoiceCapture(intent)

    val container = (application as BreSysApp).container

    enableEdgeToEdge()
    setContent {
      val permissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

      // O resultado do microfone importa para a tela de voz, que muda de estado com
      // ele, entao o retorno do dialogo vai para quem pediu em vez de ser descartado.
      var recordAudioResult by remember { mutableStateOf<((Boolean) -> Unit)?>(null) }
      val recordAudioLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
          recordAudioResult?.invoke(granted)
          recordAudioResult = null
        }

      BreSysTheme {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
          MainNavigation(
            container = container,
            onEnsureNotificationPermission = {
              // Android 13 exige o dialogo, e ele so faz sentido no primeiro lembrete ligado.
              if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
                  PackageManager.PERMISSION_GRANTED
              ) {
                permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
              }
            },
            hasRecordAudioPermission = {
              ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            },
            onRequestRecordAudioPermission = { onResult ->
              recordAudioResult = onResult
              recordAudioLauncher.launch(Manifest.permission.RECORD_AUDIO)
            },
            openVoiceCapture = voiceCaptureRequested,
            onVoiceCaptureOpened = { voiceCaptureRequested = false },
          )
        }
      }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    if (wantsVoiceCapture(intent)) voiceCaptureRequested = true
  }

  /**
   * Dois caminhos para o mesmo pedido. A action e a que aguenta launcher que descarta
   * extra de atalho estatico, caso conhecido na MIUI, e a extra continua valendo
   * porque e por ela que o tile pede.
   */
  private fun wantsVoiceCapture(intent: Intent?): Boolean {
    if (intent == null) return false
    if (intent.action == ACTION_VOICE_CAPTURE) return true
    return intent.getStringExtra(EXTRA_DESTINATION) == DESTINATION_VOICE
  }

  companion object {
    /** Declarada no manifesto e usada pelo `shortcuts.xml`. Os tres tem que casar. */
    const val ACTION_VOICE_CAPTURE: String = "com.saker.bresys.action.VOICE_CAPTURE"

    /** Lida aqui, escrita pelo tile e pelo `shortcuts.xml`. Os tres tem que casar. */
    const val EXTRA_DESTINATION: String = "com.saker.bresys.extra.DESTINATION"

    const val DESTINATION_VOICE: String = "voice"
  }
}
