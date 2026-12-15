package com.saker.bresys.core.remote

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.time.Instant
import kotlinx.coroutines.flow.first

/**
 * Sessao autenticada guardada entre execucoes.
 *
 * O `userId` vem da resposta de autenticacao e e guardado aqui em vez de ser extraido
 * do JWT na hora de usar: e o mesmo valor que o `sub` do token carrega, e a RLS compara
 * com `auth.uid()`, mas ler da resposta evita o app ter um decodificador de JWT para
 * alcancar um campo so.
 */
data class StoredSession(
  val accessToken: String,
  val refreshToken: String,
  val expiresAt: Instant,
  val userId: String,
)

interface SessionStore {
  suspend fun read(): StoredSession?

  suspend fun write(session: StoredSession)

  suspend fun clear()
}

private val Context.sessionDataStore by preferencesDataStore(name = "supabase_session")

/**
 * Implementacao em DataStore, que e o primeiro uso da dependencia no projeto.
 *
 * Nao e armazenamento cifrado de proposito. O refresh token guardado aqui e derivado da
 * credencial que ja viaja legivel dentro do APK (decisao D33), entao cifrar o arquivo
 * protegeria a copia mais fraca de um segredo que ja esta exposto na mais forte. Quando
 * a credencial sair do APK, este e o lugar a revisitar.
 */
class DataStoreSessionStore(context: Context) : SessionStore {

  private val context = context.applicationContext

  override suspend fun read(): StoredSession? {
    val prefs = context.sessionDataStore.data.first()
    val access = prefs[ACCESS_TOKEN] ?: return null
    val refresh = prefs[REFRESH_TOKEN] ?: return null
    val expiresAt = prefs[EXPIRES_AT] ?: return null
    val userId = prefs[USER_ID] ?: return null
    return StoredSession(access, refresh, Instant.ofEpochMilli(expiresAt), userId)
  }

  override suspend fun write(session: StoredSession) {
    context.sessionDataStore.edit { prefs ->
      prefs[ACCESS_TOKEN] = session.accessToken
      prefs[REFRESH_TOKEN] = session.refreshToken
      prefs[EXPIRES_AT] = session.expiresAt.toEpochMilli()
      prefs[USER_ID] = session.userId
    }
  }

  override suspend fun clear() {
    context.sessionDataStore.edit { it.clear() }
  }

  private companion object {
    val ACCESS_TOKEN = stringPreferencesKey("access_token")
    val REFRESH_TOKEN = stringPreferencesKey("refresh_token")
    val EXPIRES_AT = longPreferencesKey("expires_at")
    val USER_ID = stringPreferencesKey("user_id")
  }
}
