package com.saker.bresys.core.search

import com.saker.bresys.core.data.Item
import java.text.Normalizer
import java.util.Locale

private val combiningMarks = Regex("\\p{M}+")
private val whitespaceRuns = Regex("[\\s\\p{Z}]+")

fun normalizeForSearch(text: String): String =
  Normalizer.normalize(text, Normalizer.Form.NFD)
    .replace(combiningMarks, "")
    .lowercase(Locale.ROOT)

fun searchTerms(query: String): List<String> {
  val normalized = normalizeForSearch(query).trim()
  if (normalized.length < 2) return emptyList()
  return normalized.split(whitespaceRuns).filter { it.isNotEmpty() }
}

fun searchItems(items: List<Item>, query: String, kindLabel: (String) -> String): List<Item> {
  val terms = searchTerms(query)
  if (terms.isEmpty()) return emptyList()
  return items.mapNotNull { item ->
    val title = normalizeForSearch(item.title)
    val text = "$title ${normalizeForSearch(item.data.values.joinToString(" "))}"
    if (terms.all { it in text }) item to title else null
  }.sortedWith(
    compareByDescending<Pair<Item, String>> { (_, title) -> terms.all { it in title } }
      .thenBy { (item, _) -> normalizeForSearch(kindLabel(item.kind)) }
      .thenBy { (_, title) -> title },
  ).take(30).map { (item, _) -> item }
}
