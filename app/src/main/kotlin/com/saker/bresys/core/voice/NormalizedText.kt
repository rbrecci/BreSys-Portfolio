package com.saker.bresys.core.voice

import java.text.Normalizer

/**
 * A fala em duas versoes ao mesmo tempo.
 *
 * `raw` e exatamente o que o transcritor devolveu, com acento e maiuscula, e e o
 * que vai para `Event.rawText`: sem ele nao da para descobrir depois qual frase a
 * gramatica errou. `value` e a versao achatada, em minusculas e sem acento, contra
 * a qual todo padrao casa, porque a transcricao varia acento e caixa na mesma
 * frase falada duas vezes.
 */
class NormalizedText private constructor(val raw: String, val value: String) {

  val isBlank: Boolean
    get() = value.isBlank()

  /** Verdadeiro quando qualquer uma das palavras aparece delimitada por nao-letra. */
  fun containsWord(vararg words: String): Boolean = words.any { word -> wordRegex(word).containsMatchIn(value) }

  /** Posicao da primeira ocorrencia delimitada, ou nulo. Serve para ancorar extrator. */
  fun indexOfWord(word: String): Int? = wordRegex(word).find(value)?.range?.first

  /** Fim (exclusivo) da primeira ocorrencia delimitada, ou nulo. */
  fun endOfWord(word: String): Int? = wordRegex(word).find(value)?.range?.let { it.last + 1 }

  /** O trecho de `value` entre dois indices, aparado. Vazio quando o intervalo nao existe. */
  fun slice(from: Int, to: Int): String {
    if (from >= to) return ""
    val start = from.coerceIn(0, value.length)
    val end = to.coerceIn(start, value.length)
    return value.substring(start, end).trim()
  }

  override fun toString(): String = value

  companion object {
    private val diacritics = Regex("\\p{Mn}+")
    private val noise = Regex("[?!;:\"'()\\[\\]]+")
    private val spaces = Regex("\\s+")
    private val wordCache = HashMap<String, Regex>()

    fun of(raw: String): NormalizedText = NormalizedText(raw, normalize(raw))

    /**
     * Tira acento por decomposicao em vez de tabela de substituicao, que e o que
     * cobre o alfabeto inteiro sem lista para manter. Virgula e ponto ficam, porque
     * sao separador decimal e de milhar; o resto da pontuacao vira espaco para nao
     * colar palavra em palavra.
     */
    fun normalize(input: String): String =
      Normalizer.normalize(input, Normalizer.Form.NFD)
        .replace(diacritics, "")
        .lowercase()
        .replace(noise, " ")
        .replace(spaces, " ")
        .trim()

    private fun wordRegex(word: String): Regex =
      wordCache.getOrPut(word) {
        Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(normalize(word)) + "(?![\\p{L}\\p{N}])")
      }
  }
}
