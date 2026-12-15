package com.saker.bresys.core.items

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Cake
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Savings
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.ui.graphics.vector.ImageVector
import com.saker.bresys.core.data.ItemRepeat
import com.saker.bresys.core.habits.HABIT_KIND
import com.saker.bresys.core.habits.MAX_STEPS
import com.saker.bresys.core.habits.PER_WEEK_KEY
import com.saker.bresys.core.habits.ROUTINE_KIND
import com.saker.bresys.core.habits.STEPS_KEY

/** Chaves que o formulario mapeia para colunas de `items`, e nao para `data`. */
const val TITLE_KEY = "title"
const val DUE_KEY = "due_on"
const val REPEAT_KEY = "repeat"
const val PROJECT_KEY = "project_slug"

const val BIRTH_YEAR_KEY = "birth_year"

sealed interface FieldType {
  data object Text : FieldType

  data object LongText : FieldType

  /** Uma linha por item, guardado separado por quebra de linha. Linha em branco some, e passar de `max` linhas e erro. */
  data class Lines(val max: Int) : FieldType

  data object Number : FieldType

  /** Digitado em reais, guardado em centavos como texto. */
  data object Money : FieldType

  /** Guardada como data ISO, a mesma forma de `due_on`. */
  data object Date : FieldType

  data object Bool : FieldType

  /** Guardado como slug em `project_slug`. Vale o formato, e nao a existencia, porque o cache de projetos pode estar vazio offline. */
  data object Project : FieldType

  /** O valor guardado e a opcao; `labels` so muda o texto mostrado, e opcao sem rotulo mostra a si mesma. */
  data class Choice(val options: List<String>, val labels: Map<String, String> = emptyMap()) : FieldType {
    fun labelOf(option: String): String = labels[option] ?: option
  }
}

data class FieldSpec(
  val key: String,
  val label: String,
  val type: FieldType,
  val required: Boolean = false,
)

/**
 * Declaracao de um tipo de registro. O titulo e a data de vencimento entram em `fields`
 * pelas chaves `TITLE_KEY` e `DUE_KEY`, e a ordem da lista e a ordem do formulario.
 * `repeat` e `notifyDaysBefore` sao fixos por tipo e nao aparecem no formulario, salvo o tipo
 * que declara `REPEAT_KEY`, onde a repeticao e escolhida por item. `listed` falso tira o tipo
 * dos chips de Registros, e a edicao dele continua usando o mesmo formulario.
 */
data class ItemKindSpec(
  val kind: String,
  val label: String,
  val icon: ImageVector,
  val fields: List<FieldSpec>,
  val repeat: ItemRepeat = ItemRepeat.NONE,
  val notifyDaysBefore: Int? = null,
  val listed: Boolean = true,
) {
  val dated: Boolean
    get() = fields.any { it.key == DUE_KEY }
}

private val perWeekField =
  FieldSpec(
    PER_WEEK_KEY,
    "Meta por semana",
    FieldType.Choice(
      options = (1..7).map { it.toString() },
      labels = (1..6).associate { it.toString() to if (it == 1) "1 vez por semana" else "$it vezes por semana" } + ("7" to "Todo dia"),
    ),
  )

val ItemKinds: List<ItemKindSpec> =
  listOf(
    ItemKindSpec(
      kind = "document",
      label = "Documentos",
      icon = Icons.Filled.Description,
      fields =
        listOf(
          FieldSpec(TITLE_KEY, "Documento", FieldType.Text, required = true),
          FieldSpec("number", "Número", FieldType.Text),
          FieldSpec("issuer", "Órgão emissor", FieldType.Text),
          FieldSpec(DUE_KEY, "Validade", FieldType.Date),
        ),
      notifyDaysBefore = 30,
    ),
    ItemKindSpec(
      kind = "health_record",
      label = "Consultas, exames e vacinas",
      icon = Icons.Filled.Description,
      fields =
        listOf(
          FieldSpec(TITLE_KEY, "Registro", FieldType.Text, required = true),
          FieldSpec(
            "record_type",
            "Tipo",
            FieldType.Choice(
              options = listOf("appointment", "exam", "vaccine"),
              labels = mapOf("appointment" to "Consulta", "exam" to "Exame", "vaccine" to "Vacina"),
            ),
            required = true,
          ),
          FieldSpec("provider", "Profissional ou local", FieldType.Text),
          FieldSpec("performed_on", "Realizado em", FieldType.Date),
          FieldSpec(DUE_KEY, "Próxima data ou validade", FieldType.Date),
          FieldSpec("notes", "Observações", FieldType.LongText),
        ),
      notifyDaysBefore = 7,
    ),
    ItemKindSpec(
      kind = "birthday",
      label = "Aniversários",
      icon = Icons.Filled.Cake,
      fields =
        listOf(
          FieldSpec(TITLE_KEY, "Nome", FieldType.Text, required = true),
          FieldSpec(DUE_KEY, "Data de aniversário", FieldType.Date, required = true),
          FieldSpec(BIRTH_YEAR_KEY, "Ano de nascimento", FieldType.Number),
        ),
      repeat = ItemRepeat.YEARLY,
      notifyDaysBefore = 7,
    ),
    ItemKindSpec(
      kind = "budget",
      label = "Orçamentos",
      icon = Icons.Filled.AccountBalanceWallet,
      fields =
        listOf(
          FieldSpec(TITLE_KEY, "Nome do orçamento", FieldType.Text, required = true),
          // Slugs copiados de categories.ts do servidor, sem salary e transferencia, que nao sao gasto.
          FieldSpec(
            "category",
            "Categoria",
            FieldType.Choice(
              options =
                listOf("groceries", "delivery", "transport", "housing", "health", "leisure", "subscriptions", "other"),
              labels =
                mapOf(
                  "groceries" to "Mercado",
                  "delivery" to "Delivery",
                  "transport" to "Transporte",
                  "housing" to "Moradia",
                  "health" to "Saúde",
                  "leisure" to "Lazer",
                  "subscriptions" to "Assinaturas",
                  "other" to "Outros",
                ),
            ),
            required = true,
          ),
          FieldSpec("limit", "Limite mensal", FieldType.Money, required = true),
        ),
    ),
    ItemKindSpec(
      kind = "savings_goal",
      label = "Metas",
      icon = Icons.Filled.Savings,
      fields =
        listOf(
          FieldSpec(TITLE_KEY, "Meta", FieldType.Text, required = true),
          FieldSpec("target", "Valor alvo", FieldType.Money, required = true),
          FieldSpec("saved", "Já guardado", FieldType.Money),
          FieldSpec(DUE_KEY, "Prazo", FieldType.Date),
        ),
      notifyDaysBefore = 7,
    ),
    ItemKindSpec(
      kind = "debt",
      label = "Dívidas",
      icon = Icons.Filled.People,
      fields =
        listOf(
          FieldSpec(TITLE_KEY, "Pessoa", FieldType.Text, required = true),
          FieldSpec("amount", "Valor", FieldType.Money, required = true),
          FieldSpec(
            "direction",
            "Direção",
            FieldType.Choice(
              options = listOf("owe_me", "i_owe"),
              labels = mapOf("owe_me" to "Me deve", "i_owe" to "Eu devo"),
            ),
            required = true,
          ),
          FieldSpec(DUE_KEY, "Combinado para", FieldType.Date),
        ),
      notifyDaysBefore = 3,
    ),
    // Sem aviso antecipado: a tarefa avisa so no dia, uma vez, quando vence.
    ItemKindSpec(
      kind = TASK_KIND,
      label = "Tarefas",
      icon = Icons.Filled.TaskAlt,
      fields =
        listOf(
          FieldSpec(TITLE_KEY, "Tarefa", FieldType.Text, required = true),
          FieldSpec(DUE_KEY, "Data", FieldType.Date),
          FieldSpec(
            PRIORITY_KEY,
            "Prioridade",
            FieldType.Choice(
              options = listOf("high", "normal", "low"),
              labels = mapOf("high" to "Alta", "normal" to "Normal", "low" to "Baixa"),
            ),
          ),
          FieldSpec(
            REPEAT_KEY,
            "Repete",
            FieldType.Choice(
              options = listOf("none", "daily", "weekly", "monthly"),
              labels =
                mapOf("none" to "Não repete", "daily" to "Todo dia", "weekly" to "Toda semana", "monthly" to "Todo mês"),
            ),
          ),
          FieldSpec(PROJECT_KEY, "Projeto", FieldType.Project),
        ),
      listed = false,
    ),
    // Sem DUE_KEY: habito nao e datado, entao nao entra na agenda.
    ItemKindSpec(
      kind = HABIT_KIND,
      label = "Hábitos",
      icon = Icons.Filled.Repeat,
      fields = listOf(FieldSpec(TITLE_KEY, "Hábito", FieldType.Text, required = true), perWeekField),
      listed = false,
    ),
    ItemKindSpec(
      kind = ROUTINE_KIND,
      label = "Rotinas",
      icon = Icons.Filled.Checklist,
      fields =
        listOf(
          FieldSpec(TITLE_KEY, "Rotina", FieldType.Text, required = true),
          FieldSpec(STEPS_KEY, "Passos, um por linha, na ordem", FieldType.Lines(MAX_STEPS), required = true),
          perWeekField,
        ),
      listed = false,
    ),
  )

val RegistrosKinds: List<ItemKindSpec> = ItemKinds.filter { it.listed }
