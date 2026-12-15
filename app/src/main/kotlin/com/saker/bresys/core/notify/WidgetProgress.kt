package com.saker.bresys.core.notify

/** Percentual da barra do widget, de 0 a 100. Sem meta valida a barra fica vazia. */
fun progressPercent(total: Double, target: Double?): Int {
  if (target == null || target <= 0.0) return 0
  return (total / target * 100).toInt().coerceIn(0, 100)
}
