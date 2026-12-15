package com.saker.bresys.core.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * O `SpeechRecognizer` do proprio Android, que e pt-BR excelente, zero MB no app e
 * custo zero.
 *
 * Duas exigencias do framework moldam esta classe: ele precisa ser criado e operado
 * na thread principal, e precisa de `destroy()` explicito, senao o microfone fica
 * preso depois da tela sair.
 */
class AndroidTranscriber(context: Context) : Transcriber {

  private val appContext: Context = context.applicationContext
  private val mainHandler = Handler(Looper.getMainLooper())

  /** A sessao viva, guardada so para poder encerrar a anterior e liberar o microfone. */
  private var session: SpeechRecognizer? = null

  /**
   * Falso de proposito. O `EXTRA_PREFER_OFFLINE` e respeitado de forma
   * inconsistente, e o modelo offline de pt-BR geralmente nao vem instalado, entao
   * dizer que roda offline enganaria a tela de diagnostico.
   */
  override val isOffline: Boolean = false

  override val isAvailable: Boolean
    get() = SpeechRecognizer.isRecognitionAvailable(appContext)

  override suspend fun transcribe(): Result<Transcription> =
    withContext(Dispatchers.Main.immediate) {
      if (!isAvailable) return@withContext Result.failure(VoiceFailure.Unavailable)
      if (!hasMicPermission()) return@withContext Result.failure(VoiceFailure.MissingPermission)

      // ERROR_RECOGNIZER_BUSY acontece quando uma escuta anterior nao foi encerrada,
      // e o jeito de nao cair nele e encerrar antes de abrir a proxima.
      release()

      suspendCancellableCoroutine { continuation ->
        val recognizer = SpeechRecognizer.createSpeechRecognizer(appContext)
        session = recognizer

        continuation.invokeOnCancellation {
          // O cancelamento chega em qualquer thread, e destruir fora da principal
          // deixa o microfone aberto.
          mainHandler.post { release() }
        }

        recognizer.setRecognitionListener(Listener(continuation) { release() })
        recognizer.startListening(listeningIntent())
      }
    }

  private fun release() {
    session?.let { recognizer ->
      runCatching {
        recognizer.cancel()
        recognizer.destroy()
      }
    }
    session = null
  }

  private fun hasMicPermission(): Boolean =
    ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
      PackageManager.PERMISSION_GRANTED

  private fun listeningIntent(): Intent =
    Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
      putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
      putExtra(RecognizerIntent.EXTRA_LANGUAGE, LANGUAGE)
      putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, LANGUAGE)
      // Tres resultados porque a alternativa serve para o laboratorio de frase
      // descobrir que a gramatica errou por causa da transcricao, e nao do padrao.
      putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
      putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
      putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
    }

  /**
   * O listener do framework fala em callback e a tela fala em `suspend`, entao o
   * unico trabalho daqui e garantir que a continuation seja retomada uma vez so.
   */
  private class Listener(
    private val continuation: CancellableContinuation<Result<Transcription>>,
    private val onFinished: () -> Unit,
  ) : RecognitionListener {

    private var finished = false

    override fun onResults(results: Bundle?) {
      val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
      finish(Result.success(Transcription(text = spoken.firstOrNull().orEmpty(), alternatives = spoken.drop(1))))
    }

    override fun onError(error: Int) {
      // Ouvir e nao entender, ou nao ouvir nada, nao e defeito: devolve texto vazio
      // e o card abre em branco com o texto cru.
      if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
        finish(Result.success(Transcription("")))
        return
      }
      finish(Result.failure(VoiceFailure.Recognition(error, reasonOf(error))))
    }

    private fun finish(result: Result<Transcription>) {
      if (finished) return
      finished = true
      onFinished()
      if (continuation.isActive) continuation.resumeWith(Result.success(result))
    }

    override fun onReadyForSpeech(params: Bundle?) = Unit

    override fun onBeginningOfSpeech() = Unit

    override fun onRmsChanged(rmsdB: Float) = Unit

    override fun onBufferReceived(buffer: ByteArray?) = Unit

    override fun onEndOfSpeech() = Unit

    override fun onPartialResults(partialResults: Bundle?) = Unit

    override fun onEvent(eventType: Int, params: Bundle?) = Unit
  }

  companion object {
    private const val LANGUAGE = "pt-BR"

    /** Texto curto e em portugues porque ele aparece na tela, nao so no log. */
    fun reasonOf(code: Int): String =
      when (code) {
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
          "sem internet para o reconhecimento do Google"
        SpeechRecognizer.ERROR_AUDIO -> "problema na captura do microfone"
        SpeechRecognizer.ERROR_SERVER -> "o servidor de reconhecimento recusou"
        SpeechRecognizer.ERROR_CLIENT -> "o reconhecedor do aparelho falhou"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "sem permissão para o microfone"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "o reconhecedor está ocupado"
        else -> "erro $code do reconhecedor"
      }
  }
}
