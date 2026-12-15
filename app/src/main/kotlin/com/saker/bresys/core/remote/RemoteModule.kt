package com.saker.bresys.core.remote

import android.content.Context
import com.saker.bresys.BuildConfig
import com.saker.bresys.core.data.RemoteSink
import java.time.Clock

/**
 * Montagem da camada remota. Igual aos outros modulos: `Context` normalizado, campos
 * `by lazy`, e nenhuma construcao solta espalhada pelo app.
 *
 * E aqui, e so aqui, que o `BuildConfig` e lido. O resto do codigo recebe
 * `SupabaseCredentials` pronto, o que mantem tudo testavel sem Android.
 */
class RemoteModule(context: Context, private val clock: Clock) {

  private val appContext: Context = context.applicationContext

  val credentials: SupabaseCredentials by lazy {
    SupabaseCredentials(
      url = BuildConfig.SUPABASE_URL.trimEnd('/'),
      anonKey = BuildConfig.SUPABASE_ANON_KEY,
      email = BuildConfig.BRESYS_EMAIL,
      password = BuildConfig.BRESYS_PASSWORD,
    )
  }

  private val api: OkHttpSupabaseApi by lazy { OkHttpSupabaseApi(credentials) }

  val session: SupabaseSession by lazy {
    SupabaseSession(credentials, api, DataStoreSessionStore(appContext), clock)
  }

  val status: SyncStatus by lazy { SyncStatus(appContext) }

  val sink: RemoteSink by lazy { SupabaseRemoteSink(session, api) }

  val reader: SupabaseRemoteReader by lazy { SupabaseRemoteReader(session, api) }

  val source: RemoteSource by lazy { SupabaseRemoteSource(session, reader) }
}
