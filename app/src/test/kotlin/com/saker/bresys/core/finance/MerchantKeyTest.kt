package com.saker.bresys.core.finance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Mesmos exemplos de `recurring.test.ts` e `categorize.test.ts`: servidor e app precisam gerar a mesma chave. */
class MerchantKeyTest {
  @Test
  fun `tira acento, caixa e espacos repetidos`() {
    assertEquals("pao de acucar", normalizeMerchantKey("Pão de Açúcar"))
    assertEquals("pao de acucar", normalizeMerchantKey("PAO DE ACUCAR"))
    assertEquals("clube saude", normalizeMerchantKey("  CLUBE  SAÚDE "))
  }

  @Test
  fun `colapsa tab, quebra de linha e espaco nao separavel`() {
    assertEquals("plano mensal", normalizeMerchantKey("  PLÁNO\tMENSAL "))
    assertEquals("loja a b", normalizeMerchantKey("Loja\nA B"))
  }

  @Test
  fun `percentual, ponto e parenteses ficam literais`() {
    assertEquals("50% loja (a.b)", normalizeMerchantKey("50% Loja (A.B)"))
    assertEquals("a%b", normalizeMerchantKey("A%B"))
  }

  @Test
  fun `cai para a descricao so quando o estabelecimento e vazio`() {
    assertEquals("clube saude", normalizeMerchantKey("  CLUBE  SAÚDE ", "outro"))
    assertEquals("plano mensal", normalizeMerchantKey(null, "  PLÁNO\tMENSAL "))
    assertEquals("descricao", normalizeMerchantKey(" \t", "DescriÇão"))
  }

  @Test
  fun `sem descricao, estabelecimento vazio ou nulo nao tem chave`() {
    assertNull(normalizeMerchantKey(null))
    assertNull(normalizeMerchantKey(""))
    assertNull(normalizeMerchantKey("   "))
    assertNull(normalizeMerchantKey(null, null))
    assertNull(normalizeMerchantKey(" ", "\n"))
  }
}
