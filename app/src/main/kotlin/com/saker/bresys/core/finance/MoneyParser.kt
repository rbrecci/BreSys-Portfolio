package com.saker.bresys.core.finance

private const val MAX_AMOUNT_CENTS = 99_999_999L

private val moneyPattern = Regex("[0-9]+(?:[.,][0-9]{1,2})?|[0-9]{1,3}(?:\\.[0-9]{3})+,[0-9]{1,2}")

fun parseMoneyToCents(text: String): Long? {
  val normalized = text.filterNot { it.isWhitespace() }.removePrefix("R\$")
  if (!moneyPattern.matches(normalized)) return null

  val decimalSeparator = if (normalized.contains(',')) ',' else '.'
  val wholeText = normalized.substringBefore(decimalSeparator).replace(".", "")
  val fractionText = normalized.substringAfter(decimalSeparator, "")
  val whole = wholeText.toLongOrNull() ?: return null
  if (whole > MAX_AMOUNT_CENTS / 100) return null

  val cents = whole * 100 + fractionText.padEnd(2, '0').toLong()
  return cents.takeIf { it in 1..MAX_AMOUNT_CENTS }
}
