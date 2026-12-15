package com.saker.bresys.core.remote

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.syncStatusDataStore by preferencesDataStore(name = "sync_status")

/**
 * Quando o ultimo ciclo de sincronizacao chegou ao fim sem ser interrompido.
 *
 * Existe por causa do principio 4 do projeto: a MIUI mata trabalho em segundo plano, e
 * uma fila zerada na tela nao distingue "subiu tudo" de "nunca rodou". Sem este carimbo
 * a tela de diagnostico mentiria por omissao.
 *
 * Nao e interface nem tem duble: nada de logica mora aqui, e inventar abstracao para um
 * par de leitura e escrita seria custo sem segundo caso.
 */
class SyncStatus(context: Context) {

  private val context = context.applicationContext

  fun observeLastSuccess(): Flow<Instant?> =
    context.syncStatusDataStore.data.map { prefs ->
      prefs[LAST_SUCCESS_AT]?.let(Instant::ofEpochMilli)
    }

  /** Por que o ultimo ciclo parou, ou nulo se o ultimo ciclo terminou inteiro. */
  fun observeLastFailure(): Flow<String?> =
    context.syncStatusDataStore.data.map { prefs -> prefs[LAST_FAILURE] }

  suspend fun recordSuccess(at: Instant) {
    context.syncStatusDataStore.edit { prefs ->
      prefs[LAST_SUCCESS_AT] = at.toEpochMilli()
      prefs.remove(LAST_FAILURE)
    }
  }

  suspend fun clearFailure() {
    context.syncStatusDataStore.edit { prefs -> prefs.remove(LAST_FAILURE) }
  }

  suspend fun recordFailure(message: String) {
    context.syncStatusDataStore.edit { prefs -> prefs[LAST_FAILURE] = message }
  }

  private companion object {
    val LAST_SUCCESS_AT = longPreferencesKey("last_success_at")
    val LAST_FAILURE = stringPreferencesKey("last_failure")
  }
}
