package com.saker.bresys.core.voice

/**
 * Uma sessao de escuta. A interface existe para o whisper.cpp entrar depois sem
 * tocar em tela nem em gramatica, que e a questao A03 ainda aberta.
 */
interface Transcriber {
  /** Cancelavel pelo escopo de quem chama. Falha nunca e excecao, e sim `Result`. */
  suspend fun transcribe(): Result<Transcription>

  /** Se a transcricao roda sem rede. Mentir aqui enganaria a tela de diagnostico. */
  val isOffline: Boolean

  /** Falso quando o aparelho nao tem servico de reconhecimento, e a feature se esconde. */
  val isAvailable: Boolean
}

data class Transcription(val text: String, val alternatives: List<String> = emptyList()) {
  val isEmpty: Boolean
    get() = text.isBlank()
}

/**
 * Falha de escuta, separada por causa porque cada uma tem uma saida diferente na
 * tela: sem servico a feature desaparece, sem permissao aparece o pedido, e erro de
 * reconhecimento vira uma linha de aviso com o codigo, que e o que serve para
 * diagnosticar depois.
 *
 * Silencio nao esta aqui: ouvir e nao entender devolve `Transcription` vazia, porque
 * nao e defeito, e o card abre em branco do mesmo jeito.
 */
sealed class VoiceFailure(message: String) : Exception(message) {

  object Unavailable : VoiceFailure("Este aparelho não tem reconhecimento de fala disponível")

  object MissingPermission : VoiceFailure("Sem permissão para usar o microfone")

  class Recognition(val code: Int, val reason: String) : VoiceFailure("Falha ao ouvir: $reason")
}
