package com.saker.bresys.core.notify

import android.content.Context
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.saker.bresys.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Tile das Configuracoes Rapidas que registra um copo de agua em um toque, sem abrir
 * o app.
 *
 * Diferente do tile de voz, este nao pede desbloqueio: agua nao e dado sensivel, e o
 * unico motivo para desbloquear antes seria proteger valor em dinheiro.
 *
 * O escopo so morre em `onDestroy`. Cancelar em `onStopListening` mataria a gravacao
 * de quem toca e recolhe a gaveta no mesmo gesto, entao a gravacao em si roda como
 * `NonCancellable`: o copo e o slot do lembrete sao duas escritas, e partir no meio
 * deixaria o log de saude acusando "ignorado" num copo bebido.
 */
class CupTileService : TileService() {

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  /** Tile de acao, nao interruptor: o estado nunca fica ligado. */
  override fun onStartListening() {
    super.onStartListening()
    scope.launch { showProgress() }
  }

  override fun onClick() {
    super.onClick()
    scope.launch {
      val recorder = NotifyEntryPoint.notify(this@CupTileService).cupRecorder
      withContext(NonCancellable) { recorder.recordCup() }
      showProgress()
    }
  }

  override fun onDestroy() {
    scope.cancel()
    super.onDestroy()
  }

  private suspend fun showProgress() {
    val progress = NotifyEntryPoint.notify(this).cupRecorder.todayProgress()
    val tile = qsTile ?: return
    tile.state = Tile.STATE_INACTIVE
    // O subtitulo existe desde a API 29 e o app aceita a 26. Abaixo disso o toque
    // grava do mesmo jeito, so nao mostra o total.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) tile.subtitle = progress.subtitle()
    tile.updateTile()
  }

  companion object {
    /** Mesmo pedido e mesma ressalva do tile de voz, ver `VoiceTileService.requestAddTile`. */
    fun requestAddTile(context: Context): Boolean =
      VoiceTileService.requestAddTile(
        context,
        CupTileService::class.java,
        R.string.tile_cup_label,
        R.drawable.ic_cup_tile,
      )
  }
}
