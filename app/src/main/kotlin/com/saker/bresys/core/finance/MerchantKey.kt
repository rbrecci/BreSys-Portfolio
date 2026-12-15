package com.saker.bresys.core.finance

import java.text.Normalizer

private val combiningMarks = Regex("\\p{M}")

// (?U) para o \s casar espaco nao separavel como no JS, e a chave bater com a do servidor
private val whitespaceRuns = Regex("(?U)\\s+")

/**
 * Mesma regra de `normalizeMerchantKey` em `finance-sync/lib/recurring.ts`: a regra
 * criada aqui so casa no servidor se as duas chaves forem identicas. Regra de
 * categoria passa so o estabelecimento; a queda para `description` e da recorrencia.
 */
fun normalizeMerchantKey(merchant: String?, description: String? = null): String? {
  val value = merchant?.trim()?.ifEmpty { null } ?: description?.trim()?.ifEmpty { null } ?: return null
  return Normalizer.normalize(value, Normalizer.Form.NFD)
    .replace(combiningMarks, "")
    .lowercase()
    .replace(whitespaceRuns, " ")
    .trim()
    .ifEmpty { null }
}
