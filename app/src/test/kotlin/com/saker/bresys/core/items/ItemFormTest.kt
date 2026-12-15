package com.saker.bresys.core.items

import com.saker.bresys.core.data.Item
import com.saker.bresys.core.data.ItemRepeat
import com.saker.bresys.feature.items.ItemEditUiState
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ItemFormTest {
  private val requiredText = FieldSpec("number", "Número", FieldType.Text, required = true)
  private val optionalText = FieldSpec("issuer", "Órgão emissor", FieldType.Text)
  private val money = FieldSpec("price", "Preço", FieldType.Money)
  private val number = FieldSpec("pages", "Páginas", FieldType.Number)
  private val date = FieldSpec(DUE_KEY, "Validade", FieldType.Date)
  private val document = ItemKinds.first { it.kind == "document" }
  private val birthday = ItemKinds.first { it.kind == "birthday" }
  private val budget = ItemKinds.first { it.kind == "budget" }
  private val savingsGoal = ItemKinds.first { it.kind == "savings_goal" }
  private val debt = ItemKinds.first { it.kind == "debt" }
  private val healthRecord = ItemKinds.first { it.kind == "health_record" }
  private val repeatChoice =
    FieldType.Choice(
      listOf("none", "daily", "weekly", "monthly"),
      mapOf("none" to "Não repete", "daily" to "Todo dia", "weekly" to "Toda semana", "monthly" to "Todo mês"),
    )
  private val taskLike =
    ItemKindSpec(
      kind = "task",
      label = "Tarefas",
      icon = document.icon,
      fields =
        listOf(
          FieldSpec(TITLE_KEY, "Tarefa", FieldType.Text, required = true),
          FieldSpec(DUE_KEY, "Data", FieldType.Date),
          FieldSpec(REPEAT_KEY, "Repete", repeatChoice),
          FieldSpec(PROJECT_KEY, "Projeto", FieldType.Project),
        ),
      listed = false,
    )

  private fun valid(stored: String) = FieldCheck.Valid(stored)

  private fun invalid(message: String) = FieldCheck.Invalid(message)

  @Test
  fun healthRecordIsListedAndDeclaresOnlyItsSixFieldsInOrder() {
    assertTrue(healthRecord in RegistrosKinds)
    assertTrue(healthRecord.dated)
    assertEquals(
      listOf(TITLE_KEY, "record_type", "provider", "performed_on", DUE_KEY, "notes"),
      healthRecord.fields.map { it.key },
    )
    assertEquals(
      listOf(FieldType.Text, healthRecord.fields[1].type, FieldType.Text, FieldType.Date, FieldType.Date, FieldType.LongText),
      healthRecord.fields.map { it.type },
    )
    assertEquals(setOf(TITLE_KEY, "record_type"), healthRecord.fields.filter { it.required }.map { it.key }.toSet())
  }

  @Test
  fun healthRecordRequiresTitleAndTypeButNoDates() {
    assertEquals(setOf(TITLE_KEY, "record_type"), validateForm(healthRecord, emptyMap()).errors.keys)
    listOf("appointment", "exam", "vaccine").forEach { type ->
      val result = validateForm(healthRecord, mapOf(TITLE_KEY to " Registro ", "record_type" to type))
      assertTrue(type, result.isValid)
      val item = buildItem(healthRecord, result.values, existing = null)
      assertEquals("health_record", item.kind)
      assertEquals("Registro", item.title)
      assertEquals(mapOf("record_type" to type), item.data)
      assertNull(item.dueOn)
      assertEquals(ItemRepeat.NONE, item.repeat)
      assertNull(item.repeatEvery)
      assertEquals(7, item.notifyDaysBefore)
    }
  }

  @Test
  fun healthRecordTypeRejectsUnknownChoicesAndLabelsAsValues() {
    val choice = healthRecord.fields.first { it.key == "record_type" }.type as FieldType.Choice
    assertEquals(listOf("appointment", "exam", "vaccine"), choice.options)
    assertEquals(listOf("Consulta", "Exame", "Vacina"), choice.options.map { choice.labelOf(it) })
    listOf("other", "Consulta", "Exame", "Vacina", "").forEach { type ->
      val result = validateForm(healthRecord, mapOf(TITLE_KEY to "Registro", "record_type" to type))
      assertEquals(type, setOf("record_type"), result.errors.keys)
      assertEquals(if (type.isEmpty()) "Campo obrigatório." else "Escolha uma das opções.", result.errors["record_type"])
    }
  }

  @Test
  fun healthRecordRejectsImpossibleOrNonIsoDatesInBothDateFields() {
    val base = mapOf(TITLE_KEY to "Exame", "record_type" to "exam")
    listOf("performed_on", DUE_KEY).forEach { key ->
      listOf("2026-02-30", "2027-02-29", "2026-13-01", "20/10/2026").forEach { typed ->
        val result = validateForm(healthRecord, base + (key to typed))
        assertEquals("$key: $typed", mapOf(key to "Informe uma data válida."), result.errors)
      }
    }
  }

  @Test
  fun healthRecordStoresPerformedDateInDataAndNextDateInDueColumnAndOpensBothBack() {
    val raw =
      mapOf(
        TITLE_KEY to "Retorno",
        "record_type" to "appointment",
        "provider" to "Clínica",
        "performed_on" to "2026-10-20",
        DUE_KEY to "2026-11-03",
        "notes" to "Levar exames\nConferir retorno",
      )
    val result = validateForm(healthRecord, raw)
    assertTrue(result.isValid)
    val item = buildItem(healthRecord, result.values, existing = null)
    assertEquals(LocalDate.of(2026, 11, 3), item.dueOn)
    assertEquals(raw - TITLE_KEY - DUE_KEY, item.data)
    assertEquals(raw, toFormValues(healthRecord, item))
  }

  @Test
  fun healthRecordWithOnlyPerformedDateRemainsHistorical() {
    val result =
      validateForm(
        healthRecord,
        mapOf(TITLE_KEY to "Vacina", "record_type" to "vaccine", "performed_on" to "2028-02-29"),
      )
    assertTrue(result.isValid)
    val item = buildItem(healthRecord, result.values, existing = null)
    assertNull(item.dueOn)
    assertEquals(mapOf("record_type" to "vaccine", "performed_on" to "2028-02-29"), item.data)
  }

  @Test
  fun editingHealthRecordKeepsUnknownDataAndDateUntilExplicitlyChanged() {
    val existing =
      Item(
        id = "health",
        kind = "health_record",
        title = "Consulta",
        data = mapOf("record_type" to "appointment", "provider" to "Clínica", "notes" to "Antigas", "future_key" to "x"),
        dueOn = LocalDate.of(2026, 10, 20),
        projectSlug = "bresys",
      )
    val opened = toFormValues(healthRecord, existing)
    val unchanged = buildItem(healthRecord, validateForm(healthRecord, opened).values, existing)
    assertEquals(existing.dueOn, unchanged.dueOn)
    val raw = opened + mapOf("provider" to "", "notes" to "Novas", DUE_KEY to "2026-11-03")
    val result = validateForm(healthRecord, raw)
    assertTrue(result.isValid)
    val edited = buildItem(healthRecord, result.values, existing)
    assertEquals(existing.id, edited.id)
    assertEquals(existing.projectSlug, edited.projectSlug)
    assertEquals(mapOf("record_type" to "appointment", "notes" to "Novas", "future_key" to "x"), edited.data)
    assertEquals(LocalDate.of(2026, 11, 3), edited.dueOn)
  }

  @Test
  fun requiredFieldRejectsEmptyAndBlankText() {
    assertEquals(invalid("Campo obrigatório."), checkField(requiredText, ""))
    assertEquals(invalid("Campo obrigatório."), checkField(requiredText, "   "))
    assertEquals(valid("123"), checkField(requiredText, "  123 "))
  }

  @Test
  fun optionalFieldAcceptsEmpty() {
    assertEquals(valid(""), checkField(optionalText, ""))
    assertEquals(valid(""), checkField(money, " "))
    assertEquals(valid(""), checkField(date, ""))
  }

  @Test
  fun requiredMoneyAndDateRejectEmpty() {
    assertEquals(invalid("Campo obrigatório."), checkField(money.copy(required = true), ""))
    assertEquals(invalid("Campo obrigatório."), checkField(date.copy(required = true), ""))
  }

  @Test
  fun moneyIsStoredAsCentsText() {
    val cases =
      mapOf(
        "12,50" to "1250",
        "12.50" to "1250",
        "12" to "1200",
        "12,5" to "1250",
        "0,01" to "1",
        "1.234,56" to "123456",
        "R$ 12,50" to "1250",
      )
    cases.forEach { (typed, cents) -> assertEquals(typed, valid(cents), checkField(money, typed)) }
  }

  @Test
  fun invalidMoneyIsRejectedWithMessage() {
    val message = "Informe um valor entre R$ 0,01 e R$ 999.999,99."
    listOf("abc", "12,505", "-5", "0", "0,00", "12,", "1.2.3", "10000000").forEach { typed ->
      assertEquals(typed, invalid(message), checkField(money, typed))
    }
  }

  @Test
  fun numberAcceptsIntegerAndDecimalWithCommaOrDot() {
    assertEquals(valid("1999"), checkField(number, "1999"))
    assertEquals(valid("12.5"), checkField(number, "12,5"))
    assertEquals(valid("12.5"), checkField(number, "12.5"))
  }

  @Test
  fun invalidNumberIsRejected() {
    listOf("abc", "-3", "1,2,3", "12a", ",5").forEach { typed ->
      assertEquals(typed, invalid("Informe um número válido."), checkField(number, typed))
    }
  }

  @Test
  fun dateAcceptsOnlyRealIsoDays() {
    assertEquals(valid("2026-10-19"), checkField(date, "2026-10-19"))
    assertEquals(valid("2028-02-29"), checkField(date, "2028-02-29"))
    listOf("2026-02-30", "2027-02-29", "2026-13-01", "19/10/2026", "2026-1-5", "abc").forEach { typed ->
      assertEquals(typed, invalid("Informe uma data válida."), checkField(date, typed))
    }
  }

  @Test
  fun boolIsAlwaysTrueOrFalse() {
    val flag = FieldSpec("done", "Feito", FieldType.Bool, required = true)
    assertEquals(valid("true"), checkField(flag, "true"))
    assertEquals(valid("false"), checkField(flag, "false"))
    assertEquals(valid("false"), checkField(flag, ""))
  }

  @Test
  fun choiceAcceptsOnlyListedOptions() {
    val status = FieldSpec("status", "Situação", FieldType.Choice(listOf("lendo", "lido")))
    assertEquals(valid("lido"), checkField(status, "lido"))
    assertEquals(valid(""), checkField(status, ""))
    assertEquals(invalid("Escolha uma das opções."), checkField(status, "abandonado"))
  }

  @Test
  fun choiceLabelsDoNotChangeWhatIsStoredOrValidated() {
    val category =
      FieldSpec("category", "Categoria", FieldType.Choice(listOf("groceries"), mapOf("groceries" to "Mercado")))
    assertEquals(valid("groceries"), checkField(category, "groceries"))
    assertEquals(invalid("Escolha uma das opções."), checkField(category, "Mercado"))
  }

  @Test
  fun budgetNeedsNameCategoryAndLimit() {
    val result = validateForm(budget, emptyMap())
    assertFalse(result.isValid)
    assertEquals(setOf(TITLE_KEY, "category", "limit"), result.errors.keys)
  }

  @Test
  fun budgetCategoryMustBeOneOfTheSpendingSlugs() {
    val base = mapOf(TITLE_KEY to "Mercado do mês", "limit" to "800")
    listOf("groceries", "delivery", "transport", "housing", "health", "leisure", "subscriptions", "other")
      .forEach { slug -> assertTrue(slug, validateForm(budget, base + ("category" to slug)).isValid) }
    listOf("salary", "transferencia", "Mercado", "").forEach { slug ->
      val result = validateForm(budget, base + ("category" to slug))
      assertFalse(slug, result.isValid)
      assertEquals(setOf("category"), result.errors.keys)
    }
    assertEquals(
      "Escolha uma das opções.",
      validateForm(budget, base + ("category" to "salary")).errors.getValue("category"),
    )
  }

  @Test
  fun everyBudgetCategoryHasALabel() {
    val choice = budget.fields.first { it.key == "category" }.type as FieldType.Choice
    assertEquals(
      listOf("Mercado", "Delivery", "Transporte", "Moradia", "Saúde", "Lazer", "Assinaturas", "Outros"),
      choice.options.map { choice.labels.getValue(it) },
    )
  }

  @Test
  fun budgetLimitMustBePositiveMoney() {
    val base = mapOf(TITLE_KEY to "Lazer", "category" to "leisure")
    listOf("0", "0,00", "-5", "abc").forEach { typed ->
      val result = validateForm(budget, base + ("limit" to typed))
      assertEquals(typed, setOf("limit"), result.errors.keys)
    }
    assertEquals("30000", validateForm(budget, base + ("limit" to "300")).values["limit"])
  }

  @Test
  fun budgetItemHasNoDueDateAndNoAgendaNotice() {
    val values =
      validateForm(budget, mapOf(TITLE_KEY to "Mercado", "category" to "groceries", "limit" to "800,50")).values
    val item = buildItem(budget, values, existing = null)
    assertFalse(budget.dated)
    assertNull(item.dueOn)
    assertFalse(item.data.containsKey(DUE_KEY))
    assertEquals(mapOf("category" to "groceries", "limit" to "80050"), item.data)
    assertEquals(ItemRepeat.NONE, item.repeat)
    assertNull(item.notifyDaysBefore)
  }

  @Test
  fun savingsGoalWithoutDeadlineOrSavedAmount() {
    val result = validateForm(savingsGoal, mapOf(TITLE_KEY to "Viagem", "target" to "5000"))
    assertTrue(result.isValid)
    val item = buildItem(savingsGoal, result.values, existing = null)
    assertNull(item.dueOn)
    assertEquals(mapOf("target" to "500000"), item.data)
    assertEquals(ItemRepeat.NONE, item.repeat)
    assertEquals(7, item.notifyDaysBefore)
    assertTrue(savingsGoal.dated)
  }

  @Test
  fun savingsGoalWithDeadlineAndSavedAmount() {
    val result =
      validateForm(
        savingsGoal,
        mapOf(TITLE_KEY to "Notebook", "target" to "4000", "saved" to "1250,75", DUE_KEY to "2027-03-15"),
      )
    assertTrue(result.isValid)
    val item = buildItem(savingsGoal, result.values, existing = null)
    assertEquals(LocalDate.of(2027, 3, 15), item.dueOn)
    assertEquals(mapOf("target" to "400000", "saved" to "125075"), item.data)
  }

  @Test
  fun savingsGoalNeedsNameAndPositiveTarget() {
    assertEquals(setOf(TITLE_KEY, "target"), validateForm(savingsGoal, emptyMap()).errors.keys)
    assertEquals(setOf("target"), validateForm(savingsGoal, mapOf(TITLE_KEY to "X", "target" to "0")).errors.keys)
    assertEquals(
      setOf("saved"),
      validateForm(savingsGoal, mapOf(TITLE_KEY to "X", "target" to "10", "saved" to "-1")).errors.keys,
    )
  }

  @Test
  fun savingsGoalRoundTripsThroughFormValues() {
    val values = mapOf(TITLE_KEY to "Moto", "target" to "9000", "saved" to "100,05", DUE_KEY to "2028-01-02")
    val item = buildItem(savingsGoal, validateForm(savingsGoal, values).values, existing = null)
    assertEquals(
      mapOf(TITLE_KEY to "Moto", "target" to "9000,00", "saved" to "100,05", DUE_KEY to "2028-01-02"),
      toFormValues(savingsGoal, item),
    )
  }

  @Test
  fun validDebtKeepsDirectionAndCentsAndIsDated() {
    val result =
      validateForm(
        debt,
        mapOf(TITLE_KEY to "Ana", "amount" to "50,00", "direction" to "owe_me", DUE_KEY to "2026-11-05"),
      )
    assertTrue(result.isValid)
    val item = buildItem(debt, result.values, existing = null)
    assertEquals(mapOf("amount" to "5000", "direction" to "owe_me"), item.data)
    assertEquals(LocalDate.of(2026, 11, 5), item.dueOn)
    assertEquals(ItemRepeat.NONE, item.repeat)
    assertEquals(3, item.notifyDaysBefore)
    assertTrue(debt.dated)
  }

  @Test
  fun debtWithoutAgreedDateIsStillValid() {
    val result = validateForm(debt, mapOf(TITLE_KEY to "Caio", "amount" to "12,50", "direction" to "i_owe"))
    assertTrue(result.isValid)
    assertNull(buildItem(debt, result.values, existing = null).dueOn)
  }

  @Test
  fun debtDirectionMustBeOneOfTheTwoOptionsAndHasLabels() {
    val base = mapOf(TITLE_KEY to "Ana", "amount" to "10")
    listOf("both", "Me deve", "").forEach { typed ->
      val result = validateForm(debt, base + ("direction" to typed))
      assertEquals(typed, setOf("direction"), result.errors.keys)
    }
    val choice = debt.fields.first { it.key == "direction" }.type as FieldType.Choice
    assertEquals(listOf("owe_me", "i_owe"), choice.options)
    assertEquals(listOf("Me deve", "Eu devo"), choice.options.map { choice.labelOf(it) })
  }

  @Test
  fun debtNeedsPersonAmountAndDirection() {
    assertEquals(setOf(TITLE_KEY, "amount", "direction"), validateForm(debt, emptyMap()).errors.keys)
    assertEquals(
      setOf("amount"),
      validateForm(debt, mapOf(TITLE_KEY to "Ana", "direction" to "owe_me", "amount" to "0")).errors.keys,
    )
  }

  @Test
  fun formWithEmptyRequiredFieldIsNotValid() {
    val result = validateForm(document, mapOf("number" to "123"))
    assertFalse(result.isValid)
    assertEquals(mapOf(TITLE_KEY to "Campo obrigatório."), result.errors)
  }

  @Test
  fun birthdayNeedsNameAndDate() {
    val result = validateForm(birthday, mapOf(BIRTH_YEAR_KEY to "2000"))
    assertFalse(result.isValid)
    assertEquals(setOf(TITLE_KEY, DUE_KEY), result.errors.keys)
  }

  @Test
  fun formKeepsOnlyFilledFieldsInValues() {
    val result = validateForm(document, mapOf(TITLE_KEY to " CNH ", "number" to "", DUE_KEY to "2030-05-01"))
    assertTrue(result.isValid)
    assertEquals(mapOf(TITLE_KEY to "CNH", DUE_KEY to "2030-05-01"), result.values)
  }

  @Test
  fun documentWithoutExpiryHasNoDueDate() {
    val values = validateForm(document, mapOf(TITLE_KEY to "RG", "number" to "12.345")).values
    val item = buildItem(document, values, existing = null)
    assertNull(item.dueOn)
    assertEquals("RG", item.title)
    assertEquals(mapOf("number" to "12.345"), item.data)
    assertEquals(ItemRepeat.NONE, item.repeat)
    assertEquals(30, item.notifyDaysBefore)
  }

  @Test
  fun birthdayItemRepeatsYearlyAndNotifiesSevenDaysBefore() {
    val values =
      validateForm(
          birthday,
          mapOf(TITLE_KEY to "Ana", DUE_KEY to "2000-02-29", BIRTH_YEAR_KEY to "2000"),
        )
        .values
    val item = buildItem(birthday, values, existing = null)
    assertEquals(LocalDate.of(2000, 2, 29), item.dueOn)
    assertEquals(ItemRepeat.YEARLY, item.repeat)
    assertEquals(7, item.notifyDaysBefore)
    assertEquals(mapOf(BIRTH_YEAR_KEY to "2000"), item.data)
  }

  @Test
  fun editingKeepsIdentityAndUntouchedColumns() {
    val existing =
      Item(id = "abc", kind = "document", title = "Velho", projectSlug = "bresys", repeatEvery = 3)
    val item = buildItem(document, mapOf(TITLE_KEY to "Novo"), existing)
    assertEquals("abc", item.id)
    assertEquals("Novo", item.title)
    assertEquals("bresys", item.projectSlug)
    assertEquals(3, item.repeatEvery)
  }

  @Test
  fun itemRoundTripsThroughFormValues() {
    val item =
      Item(
        id = "x",
        kind = "document",
        title = "Passaporte",
        data = mapOf("number" to "AB123", "issuer" to "PF", "ignorado" to "x"),
        dueOn = LocalDate.of(2031, 1, 2),
      )
    assertEquals(
      mapOf(TITLE_KEY to "Passaporte", "number" to "AB123", "issuer" to "PF", DUE_KEY to "2031-01-02"),
      toFormValues(document, item),
    )
  }

  @Test
  fun centsComeBackAsReaisForEditing() {
    assertEquals("12,50", inputText(money, "1250"))
    assertEquals("0,05", inputText(money, "5"))
    assertEquals("1,00", inputText(money, "100"))
    assertEquals("1234,56", inputText(money, "123456"))
    assertEquals("texto", inputText(optionalText, "texto"))
    assertEquals("12,50", inputText(money, checkField(money, "12,50").let { (it as FieldCheck.Valid).stored }))
  }

  @Test
  fun leapDayBirthdayFallsOnFebruary28InCommonYears() {
    val leapDay = LocalDate.of(2000, 2, 29)
    assertEquals(LocalDate.of(2027, 2, 28), yearlyOccurrence(leapDay, 2027))
    assertEquals(LocalDate.of(2100, 2, 28), yearlyOccurrence(leapDay, 2100))
    assertEquals(LocalDate.of(2028, 2, 29), yearlyOccurrence(leapDay, 2028))
    assertEquals(LocalDate.of(2000, 2, 29), yearlyOccurrence(leapDay, 2000))
  }

  @Test
  fun ordinaryBirthdayKeepsItsDay() {
    assertEquals(LocalDate.of(2031, 5, 10), yearlyOccurrence(LocalDate.of(2000, 5, 10), 2031))
  }

  @Test
  fun nextOccurrenceOfLeapDayBirthday() {
    val leapDay = LocalDate.of(2000, 2, 29)
    assertEquals(LocalDate.of(2027, 2, 28), nextYearlyOccurrence(leapDay, LocalDate.of(2027, 1, 10)))
    assertEquals(LocalDate.of(2027, 2, 28), nextYearlyOccurrence(leapDay, LocalDate.of(2027, 2, 28)))
    assertEquals(LocalDate.of(2028, 2, 29), nextYearlyOccurrence(leapDay, LocalDate.of(2027, 3, 1)))
  }

  @Test
  fun nextOccurrenceIsTodayOnTheBirthdayAndNextYearAfterIt() {
    val base = LocalDate.of(2000, 5, 10)
    assertEquals(LocalDate.of(2026, 5, 10), nextYearlyOccurrence(base, LocalDate.of(2026, 5, 10)))
    assertEquals(LocalDate.of(2027, 5, 10), nextYearlyOccurrence(base, LocalDate.of(2026, 5, 11)))
    assertEquals(LocalDate.of(2027, 5, 10), nextYearlyOccurrence(base, LocalDate.of(2026, 10, 19)))
  }

  @Test
  fun ageIsTheOccurrenceYearMinusBirthYear() {
    val occurrence = LocalDate.of(2027, 2, 28)
    assertEquals(27, birthdayAge("2000", occurrence))
    assertEquals(0, birthdayAge("2027", occurrence))
    assertNull(birthdayAge(null, occurrence))
    assertNull(birthdayAge("", occurrence))
    assertNull(birthdayAge("abc", occurrence))
    assertNull(birthdayAge("2030", occurrence))
  }

  @Test
  fun yearlyItemsAreOrderedByNextOccurrenceNotByStoredDate() {
    val today = LocalDate.of(2026, 10, 19)
    val december = Item("a", "birthday", "Zeca", dueOn = LocalDate.of(1990, 12, 1), repeat = ItemRepeat.YEARLY)
    val november = Item("b", "birthday", "Bia", dueOn = LocalDate.of(2005, 11, 5), repeat = ItemRepeat.YEARLY)
    val passed = Item("c", "birthday", "Caio", dueOn = LocalDate.of(1980, 3, 1), repeat = ItemRepeat.YEARLY)
    assertEquals(listOf("b", "a", "c"), listOf(december, passed, november).sortedForList(today).map { it.id })
  }

  @Test
  fun unknownDataKeysSurviveEditingAndDeclaredBlankFieldsStillDisappear() {
    val existing =
      Item(
        id = "d",
        kind = "document",
        title = "RG",
        data = mapOf("postponed" to "2", "futuro" to "x", "number" to "123", "issuer" to "SSP"),
      )
    val item = buildItem(document, mapOf(TITLE_KEY to "RG", "issuer" to "PF"), existing)
    assertEquals(mapOf("postponed" to "2", "futuro" to "x", "issuer" to "PF"), item.data)
  }

  @Test
  fun declaredKeyInTheFormWinsOverTheStoredOne() {
    val existing = Item(id = "d", kind = "document", title = "RG", data = mapOf("number" to "123"))
    val item = buildItem(document, mapOf(TITLE_KEY to "RG", "number" to "456"), existing)
    assertEquals(mapOf("number" to "456"), item.data)
  }

  @Test
  fun repeatChoicesMapToColumnsAndBack() {
    assertEquals(ItemRepeat.NONE to null, repeatColumns("none"))
    assertEquals(ItemRepeat.DAYS to 1, repeatColumns("daily"))
    assertEquals(ItemRepeat.DAYS to 7, repeatColumns("weekly"))
    assertEquals(ItemRepeat.MONTHLY to null, repeatColumns("monthly"))
    assertEquals(ItemRepeat.NONE to null, repeatColumns(""))
    listOf("none", "daily", "weekly", "monthly").forEach { choice ->
      val (repeat, every) = repeatColumns(choice)
      assertEquals(choice, repeatChoiceOf(Item("x", "task", "T", repeat = repeat, repeatEvery = every)))
    }
  }

  @Test
  fun unmappedRepeatCombinationsReadAsNone() {
    assertEquals("none", repeatChoiceOf(Item("x", "task", "T", repeat = ItemRepeat.DAYS, repeatEvery = 3)))
    assertEquals("none", repeatChoiceOf(Item("x", "task", "T", repeat = ItemRepeat.DAYS, repeatEvery = null)))
    assertEquals("none", repeatChoiceOf(Item("x", "task", "T", repeat = ItemRepeat.YEARLY)))
    assertEquals("none", repeatChoiceOf(Item("x", "task", "T", repeat = ItemRepeat.MONTHLY, repeatEvery = 2)))
  }

  @Test
  fun repeatingWithoutADateIsAnErrorOnTheRepeatField() {
    listOf("daily", "weekly", "monthly").forEach { choice ->
      val result = validateForm(taskLike, mapOf(TITLE_KEY to "Regar", REPEAT_KEY to choice))
      assertFalse(choice, result.isValid)
      assertEquals(mapOf(REPEAT_KEY to "Escolha a data antes de repetir."), result.errors)
    }
    val dated = mapOf(TITLE_KEY to "Regar", REPEAT_KEY to "daily", DUE_KEY to "2026-10-21")
    assertTrue(validateForm(taskLike, dated).isValid)
    assertTrue(validateForm(taskLike, mapOf(TITLE_KEY to "Regar", REPEAT_KEY to "none")).isValid)
    assertTrue(validateForm(taskLike, mapOf(TITLE_KEY to "Regar")).isValid)
  }

  @Test
  fun repeatingWithoutADateKeepsSaveDisabled() {
    val blocked = ItemEditUiState(taskLike, mapOf(TITLE_KEY to "Regar", REPEAT_KEY to "weekly"), loading = false)
    assertFalse(blocked.canSave)
    assertTrue(blocked.copy(values = blocked.values + (DUE_KEY to "2026-10-21")).canSave)
  }

  @Test
  fun repeatStaysOutOfData() {
    val raw = mapOf(TITLE_KEY to "Regar", DUE_KEY to "2026-10-21", REPEAT_KEY to "weekly")
    val item = buildItem(taskLike, validateForm(taskLike, raw).values, existing = null)
    assertEquals(emptyMap<String, String>(), item.data)
  }

  @Test
  fun buildItemMapsEachRepeatChoiceToTheColumns() {
    val base = mapOf(TITLE_KEY to "Regar", DUE_KEY to "2026-10-21")
    val daily = buildItem(taskLike, base + (REPEAT_KEY to "daily"), existing = null)
    assertEquals(ItemRepeat.DAYS, daily.repeat)
    assertEquals(1, daily.repeatEvery)
    val weekly = buildItem(taskLike, base + (REPEAT_KEY to "weekly"), existing = null)
    assertEquals(ItemRepeat.DAYS, weekly.repeat)
    assertEquals(7, weekly.repeatEvery)
    val monthly = buildItem(taskLike, base + (REPEAT_KEY to "monthly"), existing = weekly)
    assertEquals(ItemRepeat.MONTHLY, monthly.repeat)
    assertNull(monthly.repeatEvery)
    assertEquals(LocalDate.of(2026, 10, 21), monthly.dueOn)
  }

  @Test
  fun backToNoRepeatKeepsTheDateAndClearsTheInterval() {
    val existing =
      Item("t", "task", "Regar", dueOn = LocalDate.of(2026, 10, 21), repeat = ItemRepeat.DAYS, repeatEvery = 7)
    val none = buildItem(taskLike, mapOf(TITLE_KEY to "Regar", DUE_KEY to "2026-10-21", REPEAT_KEY to "none"), existing)
    assertEquals(LocalDate.of(2026, 10, 21), none.dueOn)
    assertEquals(ItemRepeat.NONE, none.repeat)
    assertNull(none.repeatEvery)
    val blank = buildItem(taskLike, mapOf(TITLE_KEY to "Regar", DUE_KEY to "2026-10-21"), existing)
    assertEquals(ItemRepeat.NONE, blank.repeat)
    assertNull(blank.repeatEvery)
  }

  @Test
  fun newItemWithRepeatIsCreatedNormally() {
    val raw = mapOf(TITLE_KEY to "Pagar luz", DUE_KEY to "2026-10-30", REPEAT_KEY to "monthly")
    val item = buildItem(taskLike, validateForm(taskLike, raw).values, existing = null)
    assertEquals("", item.id)
    assertEquals("task", item.kind)
    assertEquals(ItemRepeat.MONTHLY, item.repeat)
  }

  @Test
  fun typeWithoutRepeatFieldKeepsItsFixedRepeat() {
    val item = buildItem(birthday, mapOf(TITLE_KEY to "Ana", DUE_KEY to "2000-05-10"), existing = null)
    assertEquals(ItemRepeat.YEARLY, item.repeat)
    assertNull(item.repeatEvery)
  }

  @Test
  fun projectMustBeALowercaseSlug() {
    val field = FieldSpec(PROJECT_KEY, "Projeto", FieldType.Project)
    assertEquals(valid("projeto-exemplo"), checkField(field, "projeto-exemplo"))
    assertEquals(valid("bresys2"), checkField(field, " bresys2 "))
    assertEquals(valid(""), checkField(field, ""))
    listOf("Projeto Exemplo", "projeto exemplo", "Bresys", "a_b", "ação", "a/b").forEach { typed ->
      assertEquals(typed, invalid("Projeto inválido."), checkField(field, typed))
    }
    val wrong = validateForm(taskLike, mapOf(TITLE_KEY to "X", PROJECT_KEY to "Projeto Exemplo"))
    assertEquals(setOf(PROJECT_KEY), wrong.errors.keys)
    assertTrue(validateForm(taskLike, mapOf(TITLE_KEY to "X", PROJECT_KEY to "projeto-exemplo")).isValid)
  }

  @Test
  fun projectSlugGoesToTheColumnNotToData() {
    val values = validateForm(taskLike, mapOf(TITLE_KEY to "X", PROJECT_KEY to "projeto-exemplo")).values
    val item = buildItem(taskLike, values, existing = null)
    assertEquals("projeto-exemplo", item.projectSlug)
    assertEquals(emptyMap<String, String>(), item.data)
  }

  @Test
  fun clearingTheProjectInAFormThatDeclaresItRemovesTheSlug() {
    val existing = Item("t", "task", "X", projectSlug = "bresys")
    assertNull(buildItem(taskLike, mapOf(TITLE_KEY to "X"), existing).projectSlug)
  }

  @Test
  fun slugOfAProjectMissingFromTheCacheIsStillSaved() {
    val existing = Item("t", "task", "X", projectSlug = "projeto-que-sumiu")
    val values = validateForm(taskLike, toFormValues(taskLike, existing)).values
    assertEquals("projeto-que-sumiu", buildItem(taskLike, values, existing).projectSlug)
  }

  @Test
  fun typeWithoutProjectFieldKeepsTheSlugOfTheItem() {
    val existing = Item("d", "document", "RG", projectSlug = "bresys")
    assertEquals("bresys", buildItem(document, mapOf(TITLE_KEY to "RG"), existing).projectSlug)
  }

  @Test
  fun formValuesFillRepeatAndProjectFromTheColumns() {
    val item =
      Item(
        "t",
        "task",
        "Regar",
        dueOn = LocalDate.of(2026, 10, 21),
        repeat = ItemRepeat.DAYS,
        repeatEvery = 7,
        projectSlug = "bresys",
      )
    assertEquals(
      mapOf(TITLE_KEY to "Regar", DUE_KEY to "2026-10-21", REPEAT_KEY to "weekly", PROJECT_KEY to "bresys"),
      toFormValues(taskLike, item),
    )
    val plain = Item("d", "document", "RG", projectSlug = "bresys", repeat = ItemRepeat.MONTHLY)
    assertEquals(mapOf(TITLE_KEY to "RG"), toFormValues(document, plain))
  }

  @Test
  fun unlistedKindsStayOutOfTheRegistrosChips() {
    assertFalse(taskLike.listed)
    assertTrue(RegistrosKinds.all { it.listed })
    assertEquals(ItemKinds.filter { it.listed }, RegistrosKinds)
  }

  @Test
  fun listIsOrderedByDueDateThenTitleWithUndatedLast() {
    val today = LocalDate.of(2026, 10, 19)
    val noDate = Item("n", "document", "Alfa")
    val later = Item("l", "document", "Beta", dueOn = LocalDate.of(2027, 1, 1))
    val sameDayB = Item("b", "document", "beta", dueOn = LocalDate.of(2026, 12, 1))
    val sameDayA = Item("a", "document", "Zulu", dueOn = LocalDate.of(2026, 12, 1))
    val sameDayC = Item("c", "document", "Alfa", dueOn = LocalDate.of(2026, 12, 1))
    assertEquals(
      listOf("c", "b", "a", "l", "n"),
      listOf(noDate, later, sameDayA, sameDayB, sameDayC).sortedForList(today).map { it.id },
    )
  }

  private val steps = FieldSpec("steps", "Passos", FieldType.Lines(20), required = true)
  private val routine = ItemKinds.first { it.kind == "routine" }
  private val habit = ItemKinds.first { it.kind == "habit" }

  @Test
  fun linesAreTrimmedBlanksDroppedAndJoinedWithNewline() {
    assertEquals(valid("Acordar\nBeber água"), checkField(steps, "  Acordar \n\n   \r\n Beber água\r\n  "))
  }

  @Test
  fun linesRequiredWithOnlyBlankLinesAsksForAStep() {
    val message = invalid("Informe ao menos um passo.")
    assertEquals(message, checkField(steps, ""))
    assertEquals(message, checkField(steps, " \n  \n"))
  }

  @Test
  fun linesOptionalWithOnlyBlankLinesIsEmpty() {
    assertEquals(valid(""), checkField(steps.copy(required = false), "\n \n"))
  }

  @Test
  fun twentyStepsPassAndTwentyOneFail() {
    fun lines(n: Int) = (1..n).joinToString("\n") { "Passo $it" }
    assertEquals(valid(lines(20)), checkField(steps, lines(20)))
    assertEquals(invalid("No máximo 20 passos."), checkField(steps, lines(21)))
  }

  @Test
  fun blankLinesDoNotCountTowardTheLimit() {
    val raw = (1..20).joinToString("\n\n") { "Passo $it" }
    assertTrue(checkField(steps, raw) is FieldCheck.Valid)
  }

  @Test
  fun habitAndRoutineAreUnlistedUndatedKinds() {
    assertFalse(habit.listed)
    assertFalse(routine.listed)
    assertFalse(habit.dated)
    assertFalse(routine.dated)
    assertEquals(listOf(TITLE_KEY, "per_week"), habit.fields.map { it.key })
    assertEquals(listOf(TITLE_KEY, "steps", "per_week"), routine.fields.map { it.key })
    assertEquals(FieldType.Lines(20), routine.fields.first { it.key == "steps" }.type)
    assertTrue(routine.fields.first { it.key == "steps" }.required)
  }

  @Test
  fun perWeekOffersOneToSevenAndRejectsAnythingElse() {
    val perWeek = habit.fields.first { it.key == "per_week" }
    val choice = perWeek.type as FieldType.Choice
    assertEquals(listOf("1", "2", "3", "4", "5", "6", "7"), choice.options)
    assertEquals("1 vez por semana", choice.labelOf("1"))
    assertEquals("6 vezes por semana", choice.labelOf("6"))
    assertEquals("Todo dia", choice.labelOf("7"))
    assertFalse(perWeek.required)
    assertEquals(valid("3"), checkField(perWeek, "3"))
    assertEquals(valid(""), checkField(perWeek, ""))
    assertEquals(invalid("Escolha uma das opções."), checkField(perWeek, "8"))
    assertEquals(invalid("Escolha uma das opções."), checkField(perWeek, "0"))
  }

  @Test
  fun routineFormStoresNormalizedStepsAndOpensThemBack() {
    val result = validateForm(routine, mapOf(TITLE_KEY to "Manhã", "steps" to " Acordar \n\nAlongar ", "per_week" to "5"))
    assertTrue(result.isValid)
    val built = buildItem(routine, result.values, null)
    assertEquals("Acordar\nAlongar", built.data["steps"])
    assertEquals("5", built.data["per_week"])
    assertNull(built.dueOn)
    assertEquals("Acordar\nAlongar", toFormValues(routine, built)["steps"])
  }

  @Test
  fun routineWithoutStepsIsInvalidAndHabitWithoutPerWeekIsValid() {
    val noSteps = validateForm(routine, mapOf(TITLE_KEY to "Manhã", "steps" to "  \n "))
    assertEquals("Informe ao menos um passo.", noSteps.errors["steps"])
    assertTrue(validateForm(habit, mapOf(TITLE_KEY to "Correr")).isValid)
  }
}
