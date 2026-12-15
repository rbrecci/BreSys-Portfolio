package com.saker.bresys

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

@Serializable data object Today : NavKey

@Serializable data object Timeline : NavKey

@Serializable data object Projects : NavKey

@Serializable data object Finance : NavKey

@Serializable data object Insights : NavKey

@Serializable data class ProjectDetail(val slug: String) : NavKey

@Serializable data object WaterSettings : NavKey

@Serializable data object Body : NavKey

@Serializable data object Reminders : NavKey

/** `reminderId` nulo abre o formulario de um lembrete novo. */
@Serializable data class ReminderEdit(val reminderId: String? = null) : NavKey

@Serializable data class ReminderHealth(val reminderId: String) : NavKey

/**
 * `autoStart` carrega a intencao de quem abriu: o tile e o atalho querem a tela ja
 * escutando, e o botao da tela Hoje quer o microfone esperando toque. Sem isso a
 * chave nao teria como distinguir os dois caminhos de entrada.
 */
@Serializable data class VoiceCapture(val autoStart: Boolean = false) : NavKey

@Serializable data object GrammarLab : NavKey

@Serializable data object Diagnostics : NavKey

@Serializable data object DataExport : NavKey

@Serializable data object Tasks : NavKey

@Serializable data object Habits : NavKey

@Serializable data object Focus : NavKey

@Serializable data object Items : NavKey

@Serializable data object Areas : NavKey

@Serializable data object Search : NavKey

/** `itemId` nulo abre o formulario de um item novo do tipo. */
@Serializable data class ItemEdit(val kind: String, val itemId: String? = null) : NavKey
