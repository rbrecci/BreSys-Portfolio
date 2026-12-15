package com.saker.bresys.core.notify

import android.app.PendingIntent
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import com.saker.bresys.MainActivity
import com.saker.bresys.R
import java.util.function.Consumer

/**
 * Tile das Configuracoes Rapidas que abre a captura por voz ja escutando.
 *
 * Duas coisas aqui parecem detalhe e nao sao:
 *
 * 1. Na API 34 o `startActivityAndCollapse(Intent)` passou a lancar excecao, e a
 *    unica forma suportada de abrir tela a partir do tile e o `PendingIntent`. A
 *    sobrecarga de `Intent` fica so para aparelho abaixo de 34, onde a de
 *    `PendingIntent` nao existe.
 * 2. Com a tela bloqueada o desbloqueio vem antes de qualquer tela, porque o card de
 *    confirmacao mostra valor em dinheiro. `unlockAndRun` e quem garante a ordem.
 */
class VoiceTileService : TileService() {

  /** Tile de acao, nao interruptor: nao existe estado ligado para manter. */
  override fun onStartListening() {
    super.onStartListening()
    val tile = qsTile ?: return
    tile.state = Tile.STATE_INACTIVE
    tile.updateTile()
  }

  override fun onClick() {
    super.onClick()
    if (isLocked) unlockAndRun { open() } else open()
  }

  private fun open() {
    val intent =
      Intent(this, MainActivity::class.java)
        .putExtra(MainActivity.EXTRA_DESTINATION, MainActivity.DESTINATION_VOICE)
        // SINGLE_TOP com o `launchMode` da activity faz a extra chegar no
        // `onNewIntent` em vez de nascer uma segunda MainActivity.
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
      startActivityAndCollapse(
        PendingIntent.getActivity(
          this,
          REQUEST_CODE,
          intent,
          PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
      )
    } else {
      @Suppress("DEPRECATION") startActivityAndCollapse(intent)
    }
  }

  companion object {
    private const val REQUEST_CODE = 4201

    /**
     * Pede ao sistema para colocar o tile na gaveta. Existe desde a API 33, e abaixo
     * dela devolve falso: ali o unico caminho e arrastar o tile na mao, que e o que a
     * tela de diagnostico explica.
     *
     * O resultado e ignorado de proposito. O sistema responde "adicionado" ou
     * "recusado", e na MIUI o pedido pode simplesmente nao produzir dialogo nenhum,
     * entao transformar esse retorno em promessa de que o tile esta la seria mentir.
     * Quem diz a verdade e a linha da tela de diagnostico, que continua mandando
     * conferir na gaveta.
     */
    fun requestAddTile(context: Context): Boolean =
      requestAddTile(context, VoiceTileService::class.java, R.string.tile_voice_label, R.drawable.ic_voice_tile)

    /** Serve a qualquer tile do app: so o servico, o rotulo e o icone mudam de um para outro. */
    fun requestAddTile(
      context: Context,
      service: Class<out TileService>,
      @StringRes labelRes: Int,
      @DrawableRes iconRes: Int,
    ): Boolean {
      if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
      val statusBar = context.getSystemService(StatusBarManager::class.java) ?: return false
      statusBar.requestAddTileService(
        ComponentName(context, service),
        context.getString(labelRes),
        Icon.createWithResource(context, iconRes),
        ContextCompat.getMainExecutor(context),
        Consumer<Int> {},
      )
      return true
    }

    /** Abaixo da API 33 nao existe pedido: so arrastar o tile na mao. */
    fun canRequestAddTile(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
  }
}
