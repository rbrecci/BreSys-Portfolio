package com.saker.bresys.core.notify

/** D8: com 1 ignorado a notificacao vai para o canal `_loud`, com 2 ou mais para o `_urgent`. */
enum class EscalationLevel { NONE, LOUD, URGENT }

fun escalationLevel(ignored: Int): EscalationLevel = when {
  ignored <= 0 -> EscalationLevel.NONE
  ignored == 1 -> EscalationLevel.LOUD
  else -> EscalationLevel.URGENT
}
