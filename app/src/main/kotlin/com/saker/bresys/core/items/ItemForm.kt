package com.saker.bresys.core.items

import com.saker.bresys.core.data.Item
import com.saker.bresys.core.data.ItemRepeat
import com.saker.bresys.core.finance.parseMoneyToCents
import java.time.LocalDate
import java.time.format.DateTimeParseException

sealed interface FieldCheck {
  /** `stored` e o texto que vai para o item, vazio quando o campo opcional ficou em branco. */
  data class Valid(val stored: String) : FieldCheck

  data class Invalid(val message: String) : FieldCheck
}

data class FormResult(val values: Map<String, String>, val errors: Map<String, String>) {
  val isValid: Boolean
    get() = errors.isEmpty()
}

private val numberPattern = Regex("[0-9]+(?:[.,][0-9]+)?")
private val projectSlugPattern = Regex("[a-z0-9-]+")

fun checkField(field: FieldSpec, raw: String): FieldCheck {
  val text = raw.trim()
  val type = field.type
  // Lines decide sozinho o que fazer com texto em branco, porque a mensagem de obrigatorio e propria.
  if (text.isEmpty() && type != FieldType.Bool && type !is FieldType.Lines) {
    return if (field.required) FieldCheck.Invalid("Campo obrigatório.") else FieldCheck.Valid("")
  }
  return when (type) {
    FieldType.Bool -> FieldCheck.Valid(if (text == "true") "true" else "false")
    FieldType.Text,
    FieldType.LongText -> FieldCheck.Valid(text)
    FieldType.Number ->
      if (numberPattern.matches(text)) FieldCheck.Valid(text.replace(',', '.'))
      else FieldCheck.Invalid("Informe um número válido.")
    FieldType.Money ->
      parseMoneyToCents(text)?.let { FieldCheck.Valid(it.toString()) }
        ?: FieldCheck.Invalid("Informe um valor entre R$ 0,01 e R$ 999.999,99.")
    FieldType.Date ->
      parseDate(text)?.let { FieldCheck.Valid(it.toString()) }
        ?: FieldCheck.Invalid("Informe uma data válida.")
    is FieldType.Choice ->
      if (text in type.options) FieldCheck.Valid(text) else FieldCheck.Invalid("Escolha uma das opções.")
    FieldType.Project ->
      if (projectSlugPattern.matches(text)) FieldCheck.Valid(text) else FieldCheck.Invalid("Projeto inválido.")
    is FieldType.Lines -> checkLines(field, type, text)
  }
}

private fun checkLines(field: FieldSpec, type: FieldType.Lines, text: String): FieldCheck {
  val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
  return when {
    lines.isEmpty() -> if (field.required) FieldCheck.Invalid("Informe ao menos um passo.") else FieldCheck.Valid("")
    lines.size > type.max -> FieldCheck.Invalid("No máximo ${type.max} passos.")
    else -> FieldCheck.Valid(lines.joinToString("\n"))
  }
}

private fun parseDate(text: String): LocalDate? =
  try {
    LocalDate.parse(text)
  } catch (_: DateTimeParseException) {
    null
  }

/** `values` so tem campo preenchido: o que ficou em branco nao vira chave em `data`. */
fun validateForm(spec: ItemKindSpec, raw: Map<String, String>): FormResult {
  val values = mutableMapOf<String, String>()
  val errors = mutableMapOf<String, String>()
  spec.fields.forEach { field ->
    when (val check = checkField(field, raw[field.key].orEmpty())) {
      is FieldCheck.Valid -> if (check.stored.isNotEmpty()) values[field.key] = check.stored
      is FieldCheck.Invalid -> errors[field.key] = check.message
    }
  }
  val repeating = values[REPEAT_KEY]?.let { it != "none" } == true
  if (repeating && DUE_KEY !in values && DUE_KEY !in errors) {
    errors[REPEAT_KEY] = "Escolha a data antes de repetir."
  }
  return FormResult(values, errors)
}

/** Opcao do campo `REPEAT_KEY` nas colunas `repeat` e `repeat_every`. Opcao desconhecida vale "nao repete". */
fun repeatColumns(choice: String): Pair<ItemRepeat, Int?> =
  when (choice) {
    "daily" -> ItemRepeat.DAYS to 1
    "weekly" -> ItemRepeat.DAYS to 7
    "monthly" -> ItemRepeat.MONTHLY to null
    else -> ItemRepeat.NONE to null
  }

/** O inverso de `repeatColumns`. Combinacao que o formulario nao grava volta como "none". */
fun repeatChoiceOf(item: Item): String =
  when (item.repeat to item.repeatEvery) {
    ItemRepeat.DAYS to 1 -> "daily"
    ItemRepeat.DAYS to 7 -> "weekly"
    ItemRepeat.MONTHLY to null -> "monthly"
    else -> "none"
  }

/**
 * `values` e o `FormResult.values` de um formulario valido. Na edicao, o que o formulario
 * nao mostra segue como estava: `repeatEvery` e `projectSlug` quando o tipo nao declara
 * `REPEAT_KEY` e `PROJECT_KEY`, e toda chave de `data` que o tipo nao declara.
 */
fun buildItem(spec: ItemKindSpec, values: Map<String, String>, existing: Item?): Item {
  val base = existing ?: Item(id = "", kind = spec.kind, title = "")
  val declared = spec.fields.mapTo(mutableSetOf()) { it.key }
  val kept = base.data.filterKeys { it !in declared }
  val typed = values.filterKeys { it !in columnKeys }
  val (repeat, repeatEvery) =
    if (REPEAT_KEY in declared) repeatColumns(values[REPEAT_KEY].orEmpty()) else spec.repeat to base.repeatEvery
  val built = base.copy(
    title = values.getValue(TITLE_KEY),
    data = kept + typed,
    dueOn = values[DUE_KEY]?.let(LocalDate::parse),
    repeat = repeat,
    repeatEvery = repeatEvery,
    notifyDaysBefore = spec.notifyDaysBefore,
    projectSlug = if (PROJECT_KEY in declared) values[PROJECT_KEY] else base.projectSlug,
  )
  return if (spec.kind == TASK_KIND) applyTaskRules(existing, built) else built
}

private val columnKeys = setOf(TITLE_KEY, DUE_KEY, REPEAT_KEY, PROJECT_KEY)

/** Valores crus do formulario para abrir um item existente. Chave que o tipo nao declara fica de fora. */
fun toFormValues(spec: ItemKindSpec, item: Item): Map<String, String> = buildMap {
  put(TITLE_KEY, item.title)
  item.dueOn?.let { put(DUE_KEY, it.toString()) }
  if (spec.fields.any { it.key == REPEAT_KEY }) put(REPEAT_KEY, repeatChoiceOf(item))
  if (spec.fields.any { it.key == PROJECT_KEY }) item.projectSlug?.let { put(PROJECT_KEY, it) }
  item.data.forEach { (key, stored) ->
    spec.fields.firstOrNull { it.key == key }?.let { put(key, inputText(it, stored)) }
  }
}

/** Dinheiro volta de centavos para reais, que e como se digita. O resto e guardado como foi digitado. */
fun inputText(field: FieldSpec, stored: String): String {
  if (field.type != FieldType.Money) return stored
  val cents = stored.toLongOrNull() ?: return stored
  return "${cents / 100},${(cents % 100).toString().padStart(2, '0')}"
}

/**
 * `withYear` recua para o ultimo dia valido do mes, e e isso que leva 29/02 para 28/02
 * nos anos que nao sao bissextos.
 */
fun yearlyOccurrence(date: LocalDate, year: Int): LocalDate = date.withYear(year)

/** Hoje conta: quem faz aniversario hoje ainda tem a ocorrencia de hoje. */
fun nextYearlyOccurrence(date: LocalDate, today: LocalDate): LocalDate {
  val thisYear = yearlyOccurrence(date, today.year)
  return if (thisYear.isBefore(today)) yearlyOccurrence(date, today.year + 1) else thisYear
}

/** Idade que a pessoa faz na ocorrencia, ou nulo quando o ano nao foi informado ou nao serve. */
fun birthdayAge(birthYear: String?, occurrence: LocalDate): Int? {
  val year = birthYear?.toIntOrNull() ?: return null
  return (occurrence.year - year).takeIf { it >= 0 }
}

/** Data que importa para a lista: a proxima ocorrencia nos anuais, o vencimento nos demais. */
fun nextDueOn(item: Item, today: LocalDate): LocalDate? {
  val due = item.dueOn ?: return null
  return if (item.repeat == ItemRepeat.YEARLY) nextYearlyOccurrence(due, today) else due
}

fun List<Item>.sortedForList(today: LocalDate): List<Item> =
  sortedWith(
    compareBy(nullsLast<LocalDate>()) { item: Item -> nextDueOn(item, today) }
      .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }
  )
