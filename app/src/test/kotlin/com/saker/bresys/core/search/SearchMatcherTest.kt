package com.saker.bresys.core.search

import com.saker.bresys.core.data.Item
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchMatcherTest {
  private fun item(
    id: String = "item",
    kind: String = "birthday",
    title: String = "Registro",
    data: Map<String, String> = emptyMap(),
  ) = Item(id = id, kind = kind, title = title, data = data)

  private fun search(items: List<Item>, query: String) = searchItems(items, query) { it }

  @Test
  fun normalizationRemovesComposedAndDecomposedAccentsAndLowercases() {
    assertEquals("joao acao", normalizeForSearch("JOÃO AÇÃO"))
    assertEquals("joao", normalizeForSearch("Joa\u0303o"))
    assertEquals("  25%_ ", normalizeForSearch("  25%_ "))
  }

  @Test
  fun normalizationDoesNotDependOnTheDefaultLocale() {
    val previous = Locale.getDefault()
    try {
      Locale.setDefault(Locale.forLanguageTag("tr-TR"))
      assertEquals("inicio", normalizeForSearch("INÍCIO"))
    } finally {
      Locale.setDefault(previous)
    }
  }

  @Test
  fun termsNormalizeAndSplitWhitespaceWithoutEmptyTerms() {
    assertEquals(listOf("ana", "paula", "souza"), searchTerms("  ÁNA\tPAULA\nSouza  "))
    assertEquals(listOf("ana", "paula"), searchTerms("Ana\u00a0Paula"))
  }

  @Test
  fun emptyBlankAndOneCharacterQueriesReturnNothing() {
    val items = listOf(item(title = "Ana"))
    for (query in listOf("", " \t\n", "a", " á ")) {
      assertTrue(searchTerms(query).isEmpty())
      assertTrue(search(items, query).isEmpty())
    }
  }

  @Test
  fun joaoFindsJoaoWithAccentInTheTitle() {
    val birthday = item(title = "João")
    assertEquals(listOf(birthday), search(listOf(birthday), "joao"))
  }

  @Test
  fun everyTermMustMatchEvenWhenTheTermsAreOutOfOrder() {
    val complete = item(id = "complete", title = "Ana Paula Souza")
    val incomplete = item(id = "incomplete", title = "Ana")
    assertEquals(listOf(complete), search(listOf(incomplete, complete), "paula ana"))
  }

  @Test
  fun termsCanBeSpreadAcrossTitleAndDataValues() {
    val contact = item(title = "Ana", data = mapOf("name" to "Páula", "surname" to "Souza"))
    assertEquals(listOf(contact), search(listOf(contact), "ana paula souza"))
  }

  @Test
  fun dataKeysAndKindLabelsDoNotMatch() {
    val record = item(kind = "ana", data = mapOf("paula" to "Souza"))
    assertTrue(search(listOf(record), "paula").isEmpty())
    assertTrue(searchItems(listOf(record), "ana") { "Ana" }.isEmpty())
  }

  @Test
  fun titleMatchingEveryTermHasPriorityOverDataAndPartialTitleMatches() {
    val valueMatch = item(id = "value", kind = "a", title = "Alfa", data = mapOf("name" to "Ana Paula"))
    val partialTitle = item(id = "partial", kind = "a", title = "Ana", data = mapOf("name" to "Paula"))
    val titleMatch = item(id = "title", kind = "z", title = "Ana Paula Souza")
    assertEquals(
      listOf(titleMatch, valueMatch, partialTitle),
      search(listOf(valueMatch, partialTitle, titleMatch), "ana paula"),
    )
  }

  @Test
  fun tiesAreOrderedByNormalizedKindLabelThenNormalizedTitle() {
    val birthdayZ = item(id = "birthday-z", kind = "z", title = "Zebra", data = mapOf("note" to "busca"))
    val birthdayA = item(id = "birthday-a", kind = "z", title = "Árvore", data = mapOf("note" to "busca"))
    val document = item(id = "document", kind = "a", title = "Abacate", data = mapOf("note" to "busca"))
    val labels = mapOf("a" to "documentos", "z" to "Ániversários")
    assertEquals(
      listOf(birthdayA, birthdayZ, document),
      searchItems(listOf(document, birthdayZ, birthdayA), "busca") { labels.getValue(it) },
    )
  }

  @Test
  fun percentAndUnderscoreAreLiteralCharacters() {
    val percent = item(id = "percent", title = "Desconto 25%")
    val underscore = item(id = "underscore", title = "arquivo_a")
    val other = item(id = "other", title = "Desconto 250 arquivoXa")
    val items = listOf(percent, underscore, other)
    assertEquals(listOf(percent), search(items, "5%"))
    assertEquals(listOf(underscore), search(items, "_a"))
  }

  @Test
  fun moneyMatchesTheStoredCentsWithoutConvertingToCurrency() {
    val bill = item(data = mapOf("amount_cents" to "12345"))
    assertEquals(listOf(bill), search(listOf(bill), "12345"))
    assertTrue(search(listOf(bill), "123,45").isEmpty())
  }

  @Test
  fun limitIsThirtyAfterSortingAllMatches() {
    val items = (35 downTo 1).map { item(id = "$it", title = "Busca ${it.toString().padStart(2, '0')}") }
    val result = search(items, "busca")
    assertEquals(30, result.size)
    assertEquals((1..30).map(Int::toString), result.map { it.id })
  }
}
