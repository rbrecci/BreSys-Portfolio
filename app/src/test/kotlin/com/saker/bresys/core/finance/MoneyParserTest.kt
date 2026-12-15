package com.saker.bresys.core.finance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MoneyParserTest {

  @Test
  fun acceptsWholeReaisAndOneOrTwoDecimalPlaces() {
    val cases = mapOf(
      "12" to 1200L,
      "12,5" to 1250L,
      "12,50" to 1250L,
      "12.50" to 1250L,
      "12.5" to 1250L,
      "0,01" to 1L,
      "19,90" to 1990L,
    )

    cases.forEach { (text, expected) ->
      assertEquals(text, expected, parseMoneyToCents(text))
    }
  }

  @Test
  fun acceptsBrazilianThousandsWithDecimalComma() {
    assertEquals(123456L, parseMoneyToCents("1.234,56"))
    assertEquals(123450L, parseMoneyToCents("1.234,5"))
    assertEquals(99999999L, parseMoneyToCents("999.999,99"))
  }

  @Test
  fun ignoresCurrencyPrefixAndSpaces() {
    listOf("R\$ 12,50", " 12,50 ", "R \$ 1 2, 5 0", "\tR\$\u00a012,50\n").forEach { text ->
      assertEquals(text, 1250L, parseMoneyToCents(text))
    }
  }

  @Test
  fun acceptsInclusiveMaximumAndRejectsGreaterValues() {
    assertEquals(99999999L, parseMoneyToCents("999999,99"))
    assertNull(parseMoneyToCents("1000000"))
    assertNull(parseMoneyToCents("1.000.000,00"))
    assertNull(parseMoneyToCents("9223372036854775807"))
    assertNull(parseMoneyToCents("999999999999999999999999999999"))
  }

  @Test
  fun rejectsEmptyTextNegativeAndZero() {
    listOf("", "  ", "R\$", "-12", "-12,50", "R\$ -12,50", "0", "0,0", "0.00", "000,00").forEach { text ->
      assertNull(text, parseMoneyToCents(text))
    }
  }

  @Test
  fun rejectsExcessDecimalsTextAndMalformedSeparators() {
    listOf(
      "12,500", "12.500", "1.234,567", "doze", "12 reais", "1e2", "+12", "NaN",
      "12,", ".50", ",50", "12,,50", "12..50", "1,234.56", "12.34,56", "1.23.456,78",
      "R\$R\$12,50", "12,50R\$",
    ).forEach { text ->
      assertNull(text, parseMoneyToCents(text))
    }
  }
}
