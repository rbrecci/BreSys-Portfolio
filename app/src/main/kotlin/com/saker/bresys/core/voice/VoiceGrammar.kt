package com.saker.bresys.core.voice

import com.saker.bresys.core.voice.recognizers.ExpenseRecognizer
import com.saker.bresys.core.voice.recognizers.IncomeRecognizer
import com.saker.bresys.core.voice.recognizers.MoodRecognizer
import com.saker.bresys.core.voice.recognizers.NoteRecognizer
import com.saker.bresys.core.voice.recognizers.SleepRecognizer
import com.saker.bresys.core.voice.recognizers.TaskRecognizer
import com.saker.bresys.core.voice.recognizers.WaterRecognizer

/**
 * A nota de confianca de uma intencao.
 *
 * Mora aqui e nao em cada reconhecedor porque a formula e o que torna as sete
 * intencoes comparaveis: se cada uma pontuasse do seu jeito, o maior numero nao
 * diria mais qual entendeu melhor a frase.
 */
internal object Confidence {

  private const val TRIGGER = 0.6
  private const val REQUIRED = 0.2
  private const val COMPLEMENT = 0.1
  private const val ORPHAN = 0.3

  /**
   * O obrigatorio ausente custa o mesmo que presente rende: "gastei" sozinho cai para
   * 0,4 e abre o card em branco em vez de passar no piso com o valor em foco. Campo
   * presente mas duvidoso (agua sem numero, sono acima de 24 horas) conta como
   * presente, porque quem avisa que e duvidoso e o `weakFields`.
   *
   * `complement` e bonus de uma vez, nao por complemento, para que o teto de uma
   * intencao bem entendida fique em 0,9 e sobre folga acima dela.
   */
  fun score(required: Boolean, complement: Boolean, orphan: Boolean): Double {
    var score = TRIGGER
    score += if (required) REQUIRED else -REQUIRED
    if (complement) score += COMPLEMENT
    if (orphan) score -= ORPHAN
    return score.coerceIn(0.0, 1.0)
  }
}

/**
 * O roteador: roda os sete reconhecedores na mesma fala e entrega o que entendeu
 * mais. Empate resolve pela posicao do gatilho e depois pela ordem da lista, com
 * nota em ultimo por ser o guarda-chuva, e abaixo do minimo o card abre em branco com o texto cru em vez de
 * gravar palpite.
 */
class VoiceGrammar(private val recognizers: List<Recognizer> = default) {

  fun parse(raw: String, ctx: ParseContext): ParsedEvent? = parse(NormalizedText.of(raw), ctx)

  fun parse(text: NormalizedText, ctx: ParseContext): ParsedEvent? =
    explain(text, ctx).firstOrNull()?.takeIf { it.confidence >= MIN_CONFIDENCE }

  /** Toda tentativa, inclusive a recusada, para a tela de laboratorio de frase. */
  fun explain(text: NormalizedText, ctx: ParseContext): List<ParsedEvent> {
    if (text.isBlank) return emptyList()
    // A posicao do gatilho desempata antes da ordem da lista: "ganhei 50 e gastei 200"
    // e receita porque o que ela disse primeiro foi o ganho. Sem gatilho (a nota)
    // fica por ultimo, e `sortedWith` e estavel, entao a ordem da lista ainda decide
    // o que sobrar empatado.
    return recognizers
      .mapNotNull { it.recognize(text, ctx) }
      .sortedWith(compareByDescending<ParsedEvent> { it.confidence }.thenBy(nullsLast()) { it.triggerStart })
  }

  companion object {
    const val MIN_CONFIDENCE = 0.5

    val default: List<Recognizer> =
      listOf(
        ExpenseRecognizer,
        IncomeRecognizer,
        WaterRecognizer,
        MoodRecognizer,
        SleepRecognizer,
        TaskRecognizer,
        NoteRecognizer,
      )
  }
}
