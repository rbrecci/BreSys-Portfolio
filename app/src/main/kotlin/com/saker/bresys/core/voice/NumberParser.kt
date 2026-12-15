package com.saker.bresys.core.voice

/**
 * Um numero achado na fala, com o trecho exato que ele consumiu do texto
 * normalizado. A posicao importa tanto quanto o valor: e por ela que o extrator de
 * titulo sabe onde o valor acaba e o estabelecimento comeca, e e por ela que o
 * roteador descobre que sobrou numero sem dono no texto.
 */
data class NumberMatch(
  val value: Double,
  val start: Int,
  val end: Int,
  /** Teve "reais", "conto", "pila" ou "R$" colado. Quantidade de agua nao tem. */
  val isCurrency: Boolean,
) {
  /** Dinheiro sai em centavos inteiros, nunca em `Double`. */
  val cents: Long
    get() = Math.round(value * 100)
}

/**
 * Numero falado e numero digitado no mesmo passe.
 *
 * A ambiguidade do "e" em portugues se resolve pela ordem dos componentes: a
 * composicao aditiva e decrescente, entao "trinta e dois" e 30+2 e "mil e
 * quinhentos" e 1000+500. Quando a ordem e crescente, como em "dois e cinquenta",
 * nao e composicao: e reais e centavos, e vale 2,50. Essa unica regra cobre os dois
 * jeitos de falar preco sem precisar saber de antemao qual deles a pessoa usou.
 */
object NumberParser {

  private val words: Map<String, Int> =
    mapOf(
      "zero" to 0,
      "um" to 1,
      "uma" to 1,
      "dois" to 2,
      "duas" to 2,
      "tres" to 3,
      "quatro" to 4,
      "cinco" to 5,
      "seis" to 6,
      "meia" to 6,
      "sete" to 7,
      "oito" to 8,
      "nove" to 9,
      "dez" to 10,
      "onze" to 11,
      "doze" to 12,
      "treze" to 13,
      "quatorze" to 14,
      "catorze" to 14,
      "quinze" to 15,
      "dezesseis" to 16,
      "dezessete" to 17,
      "dezoito" to 18,
      "dezenove" to 19,
      "vinte" to 20,
      "trinta" to 30,
      "quarenta" to 40,
      "cinquenta" to 50,
      "sessenta" to 60,
      "setenta" to 70,
      "oitenta" to 80,
      "noventa" to 90,
      "cem" to 100,
      "cento" to 100,
      "duzentos" to 200,
      "trezentos" to 300,
      "quatrocentos" to 400,
      "quinhentos" to 500,
      "seiscentos" to 600,
      "setecentos" to 700,
      "oitocentos" to 800,
      "novecentos" to 900,
    )

  private val currencySuffixes = setOf("reais", "real", "conto", "contos", "pila", "pilas")
  private val currencyPrefixes = setOf("r$", "rs", "$")
  private val wholeCurrencyWords = setOf("real", "reais")
  private val centWords = setOf("centavo", "centavos")

  /** "meia hora" e "meia noite" sao tempo, nao moeda, e nao viram numero. */
  private val meiaBlockers = setOf("hora", "horas", "noite", "duzia", "duzias")

  private val tokenizer = Regex("r\\$|\\$|[0-9]+(?:[.,][0-9]+)*|[a-z]+")

  private data class Token(val text: String, val start: Int, val end: Int)

  fun parse(raw: String): List<NumberMatch> = parse(NormalizedText.of(raw))

  fun parse(text: NormalizedText): List<NumberMatch> {
    val tokens = tokenizer.findAll(text.value).map { Token(it.value, it.range.first, it.range.last + 1) }.toList()
    val matches = mutableListOf<NumberMatch>()
    var i = 0

    while (i < tokens.size) {
      val chain = readChain(tokens, i)
      if (chain == null) {
        i++
        continue
      }
      matches += chain.match
      i = chain.nextIndex
    }
    return matches
  }

  private class Chain(val match: NumberMatch, val nextIndex: Int)

  /**
   * Le uma cadeia inteira a partir de `from`, ou devolve nulo quando ali nao comeca
   * numero. O prefixo de moeda e olhado para tras porque "R$" vem antes do valor e o
   * trecho consumido precisa englobar os dois.
   */
  private fun readChain(tokens: List<Token>, from: Int): Chain? {
    val first = readAtomic(tokens, from, previousWasNumber = false) ?: return null

    var acc = first.value
    var last = first.value
    var index = first.nextIndex
    var thousandApplied = false
    var decimalClosed = first.hasDecimal

    while (index < tokens.size && !decimalClosed) {
      val token = tokens[index]

      if (token.text == "mil" && !thousandApplied && acc < 1000) {
        acc *= 1000
        last = acc
        thousandApplied = true
        index++
        continue
      }

      // "dois e meio" e meia unidade a mais. Sem isso a cadeia parava no dois e a
      // agua gravava 2 ml direto, porque o "e" virava a unidade do copo.
      if (token.text == "e" && tokens.getOrNull(index + 1)?.text == "meio" && acc % 1.0 == 0.0) {
        acc += 0.5
        index += 2
        break
      }

      // O "e" e opcional: "cento vinte e cinco" tambem aparece na transcricao.
      val afterConnector = if (token.text == "e") index + 1 else index
      if (afterConnector >= tokens.size) break

      val next = readAtomic(tokens, afterConnector, previousWasNumber = true) ?: break

      if (next.value < last) {
        acc += next.value
        last = next.value
        index = next.nextIndex
        decimalClosed = next.hasDecimal
        continue
      }

      // Crescente e abaixo de cem: nao e composicao, sao os centavos, e a cadeia
      // fecha ali. Crescente e acima, como em "cinquenta e duzentos", nao faz
      // sentido somar nem virar centavo, entao o segundo numero comeca outra cadeia.
      if (next.value < 100) {
        acc += next.value / 100.0
        index = next.nextIndex
      }
      break
    }

    val prefixIndex = from - 1
    val hasPrefix = prefixIndex >= 0 && tokens[prefixIndex].text in currencyPrefixes
    val suffix = tokens.getOrNull(index)
    val hasSuffix = suffix != null && suffix.text in currencySuffixes

    val start = if (hasPrefix) tokens[prefixIndex].start else tokens[from].start
    var end = if (hasSuffix) suffix.end else tokens[index - 1].end
    var nextIndex = if (hasSuffix) index + 1 else index

    // "um real e cinquenta": os centavos vem depois da palavra da moeda, e sem isto
    // viravam outro numero e o gasto saia com R$ 1,00.
    if (hasSuffix && suffix.text in wholeCurrencyWords && acc % 1.0 == 0.0 &&
      tokens.getOrNull(nextIndex)?.text == "e"
    ) {
      val cents = readChain(tokens, nextIndex + 1)
      if (cents != null && !cents.match.isCurrency && cents.match.value % 1.0 == 0.0 && cents.match.value < 100) {
        acc += cents.match.value / 100.0
        end = cents.match.end
        nextIndex = cents.nextIndex
        tokens.getOrNull(nextIndex)?.takeIf { it.text in centWords }?.let {
          end = it.end
          nextIndex++
        }
      }
    }

    return Chain(
      NumberMatch(value = acc, start = start, end = end, isCurrency = hasPrefix || hasSuffix),
      nextIndex,
    )
  }

  private class Atomic(val value: Double, val nextIndex: Int, val hasDecimal: Boolean)

  private fun readAtomic(tokens: List<Token>, at: Int, previousWasNumber: Boolean): Atomic? {
    val token = tokens.getOrNull(at) ?: return null

    if (token.text.first().isDigit()) {
      val parsed = parseDigits(token.text) ?: return null
      return Atomic(parsed.first, at + 1, parsed.second)
    }

    if (token.text == "mil") return Atomic(1000.0, at + 1, hasDecimal = false)

    if (token.text == "meia") {
      if (!previousWasNumber) return null
      val following = tokens.getOrNull(at + 1)?.text
      if (following in meiaBlockers) return null
      return Atomic(6.0, at + 1, hasDecimal = false)
    }

    val value = words[token.text] ?: return null
    return Atomic(value.toDouble(), at + 1, hasDecimal = false)
  }

  /**
   * Ponto antes de exatamente tres digitos e separador de milhar, senao "1.500"
   * viraria um e meio. Virgula e sempre decimal.
   */
  private fun parseDigits(token: String): Pair<Double, Boolean>? {
    if (token.contains(',')) {
      val cleaned = token.replace(".", "")
      val decimalIndex = cleaned.lastIndexOf(',')
      val whole = cleaned.substring(0, decimalIndex).ifEmpty { "0" }
      val fraction = cleaned.substring(decimalIndex + 1)
      val value = "$whole.$fraction".toDoubleOrNull() ?: return null
      return value to true
    }

    if (!token.contains('.')) return token.toDoubleOrNull()?.let { it to false }

    val lastGroup = token.substringAfterLast('.')
    return if (lastGroup.length == 3) {
      token.replace(".", "").toDoubleOrNull()?.let { it to false }
    } else {
      token.toDoubleOrNull()?.let { it to true }
    }
  }
}
