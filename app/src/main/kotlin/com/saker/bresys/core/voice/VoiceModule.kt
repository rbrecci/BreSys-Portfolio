package com.saker.bresys.core.voice

import android.content.Context

/**
 * Montagem manual da camada de voz, no mesmo formato do `DataModule` e do
 * `NotifyModule`.
 *
 * A gramatica e sem estado e por isso uma instancia serve tela, tile e laboratorio
 * ao mesmo tempo. O transcritor guarda a sessao viva de microfone, entao tambem
 * precisa ser unico: duas instancias brigariam pelo mesmo microfone e o segundo
 * pedido cairia em `ERROR_RECOGNIZER_BUSY`.
 */
class VoiceModule(context: Context) {

  private val appContext: Context = context.applicationContext

  val transcriber: Transcriber by lazy { AndroidTranscriber(appContext) }

  val grammar: VoiceGrammar by lazy { VoiceGrammar() }
}
