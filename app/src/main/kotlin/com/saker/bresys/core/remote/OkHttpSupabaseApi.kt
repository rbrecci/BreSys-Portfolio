package com.saker.bresys.core.remote

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Transporte HTTP do Supabase, servindo o `/auth/v1` e o `/rest/v1` na mesma classe.
 *
 * Os dois andam juntos de proposito: compartilham endereco base, o cabecalho `apikey` e
 * o mesmo cliente, e separa-los duplicaria a construcao do OkHttp para ganhar nada.
 *
 * Tudo aqui roda em `Dispatchers.IO` porque a chamada do OkHttp e bloqueante. O chamador
 * e o `SyncWorker`, que vive em `Dispatchers.Default`, e segurar uma thread de computacao
 * esperando rede e o jeito classico de travar o pool inteiro.
 */
class OkHttpSupabaseApi(
  private val credentials: SupabaseCredentials,
  private val client: OkHttpClient = defaultClient(),
) : PostgrestClient, AuthApi {

  override suspend fun signIn(email: String, password: String): AuthResult {
    val body = json.encodeToString(SignInRequest(email, password))
    return token("password", body)
  }

  override suspend fun refresh(refreshToken: String): AuthResult {
    val body = json.encodeToString(RefreshRequest(refreshToken))
    return token("refresh_token", body)
  }

  override suspend fun upsert(table: String, body: String, accessToken: String): RemoteResult {
    val request =
      Request.Builder()
        .url("${credentials.url}/rest/v1/$table")
        .addHeader("apikey", credentials.anonKey)
        .addHeader("Authorization", "Bearer $accessToken")
        // merge-duplicates resolve pelo conflito de chave primaria, que e o id UUID que o
        // aparelho gerou. E isso que torna a subida idempotente quando o lote e reenviado.
        .addHeader("Prefer", "resolution=merge-duplicates,return=minimal")
        .post(body.toRequestBody(JSON_MEDIA_TYPE))
        .build()
    return execute(request)
  }

  override suspend fun delete(table: String, id: String, accessToken: String): RemoteResult {
    val request =
      Request.Builder()
        .url("${credentials.url}/rest/v1/$table?id=eq.$id")
        .addHeader("apikey", credentials.anonKey)
        .addHeader("Authorization", "Bearer $accessToken")
        .addHeader("Prefer", "return=minimal")
        .delete()
        .build()
    return execute(request)
  }

  override suspend fun patchTransactionCategory(
    id: String,
    userId: String,
    body: String,
    accessToken: String,
  ): RemoteResult {
    if (!UUID_PATTERN.matches(id) || !UUID_PATTERN.matches(userId)) {
      return RemoteResult.Rejected(400, "Identificador de transação ou dono inválido")
    }
    val payload = try {
      json.parseToJsonElement(body) as? JsonObject
    } catch (_: IllegalArgumentException) {
      null
    }
    val categoryId = payload?.get("category_id") as? JsonPrimitive
    val source = payload?.get("category_source") as? JsonPrimitive
    val essential = payload?.get("essential") as? JsonPrimitive
    if (payload?.keys != setOf("category_id", "category_source", "essential") ||
      categoryId == null || !categoryId.isString || !UUID_PATTERN.matches(categoryId.content) ||
      source == null || !source.isString || source.content != "manual" ||
      essential == null || essential.isString || essential.booleanOrNull == null
    ) {
      return RemoteResult.Rejected(400, "Categoria manual fora do contrato")
    }
    val request = Request.Builder()
      .url("${credentials.url}/rest/v1/transactions?id=eq.$id&user_id=eq.$userId&pending=is.false&select=id")
      .addHeader("apikey", credentials.anonKey)
      .addHeader("Authorization", "Bearer $accessToken")
      .addHeader("Prefer", "return=representation")
      .patch(body.toRequestBody(JSON_MEDIA_TYPE))
      .build()
    return withContext(Dispatchers.IO) {
      try {
        client.newCall(request).execute().use { response ->
          val text = response.body?.string()
          if (!response.isSuccessful) return@use remoteResultFor(response.code, text)
          val rows = try {
            json.parseToJsonElement(text.orEmpty()) as? JsonArray
          } catch (_: IllegalArgumentException) {
            null
          }
          val returnedId = (rows?.singleOrNull() as? JsonObject)?.get("id") as? JsonPrimitive
          when {
            rows?.isEmpty() == true -> RemoteResult.Rejected(409, "Transação indisponível para categorização")
            returnedId != null && returnedId.isString && returnedId.content == id -> RemoteResult.Accepted
            else -> RemoteResult.Unavailable(IOException("Resposta inesperada ao atualizar categoria"))
          }
        }
      } catch (e: IOException) {
        RemoteResult.Unavailable(e)
      }
    }
  }

  override suspend fun select(table: String, query: String, accessToken: String): SelectResult {
    val request =
      Request.Builder()
        .url("${credentials.url}/rest/v1/$table?$query")
        .addHeader("apikey", credentials.anonKey)
        .addHeader("Authorization", "Bearer $accessToken")
        .get()
        .build()
    return executeSelect(request)
  }

  private suspend fun token(grantType: String, body: String): AuthResult =
    withContext(Dispatchers.IO) {
      val request =
        Request.Builder()
          .url("${credentials.url}/auth/v1/token?grant_type=$grantType")
          .addHeader("apikey", credentials.anonKey)
          .post(body.toRequestBody(JSON_MEDIA_TYPE))
          .build()
      try {
        client.newCall(request).execute().use { response ->
          val text = response.body?.string()
          when {
            response.isSuccessful && text != null -> granted(text)
            // Recusa de credencial e resposta do servidor, e a `SupabaseSession` conta com
            // essa diferenca para decidir entre tentar a senha e preservar a sessao.
            response.code in 400..499 -> AuthResult.Rejected(response.code, text)
            else -> AuthResult.Unavailable(IOException("HTTP ${response.code}"))
          }
        }
      } catch (e: IOException) {
        AuthResult.Unavailable(e)
      }
    }

  private fun granted(text: String): AuthResult =
    try {
      val parsed = json.decodeFromString<TokenResponse>(text)
      AuthResult.Granted(
        accessToken = parsed.accessToken,
        refreshToken = parsed.refreshToken,
        expiresInSeconds = parsed.expiresIn,
        userId = parsed.user.id,
      )
    } catch (e: Exception) {
      // Corpo de sucesso que nao da para ler e indisponibilidade, nao recusa: a credencial
      // pode estar perfeita e o contrato e que mudou.
      AuthResult.Unavailable(e)
    }

  private suspend fun execute(request: Request): RemoteResult =
    withContext(Dispatchers.IO) {
      try {
        client.newCall(request).execute().use { response ->
          remoteResultFor(response.code, response.body?.string())
        }
      } catch (e: IOException) {
        RemoteResult.Unavailable(e)
      }
    }

  private suspend fun executeSelect(request: Request): SelectResult =
    withContext(Dispatchers.IO) {
      try {
        client.newCall(request).execute().use { response ->
          val body = response.body?.string()
          when {
            response.isSuccessful -> SelectResult.Success(body.orEmpty())
            response.code == 403 && body.orEmpty().contains("42501") ->
              SelectResult.Rejected(response.code, body)
            response.code == 401 || response.code == 403 -> SelectResult.Unauthorized
            response.code in 400..499 -> SelectResult.Rejected(response.code, body)
            else -> SelectResult.Unavailable(IOException("HTTP ${response.code}: ${body.orEmpty().take(200)}"))
          }
        }
      } catch (e: IOException) {
        SelectResult.Unavailable(e)
      }
    }

  @Serializable private data class SignInRequest(val email: String, val password: String)

  @Serializable
  private data class RefreshRequest(@SerialName("refresh_token") val refreshToken: String)

  @Serializable
  private data class TokenResponse(
    @SerialName("access_token") val accessToken: String,
    @SerialName("refresh_token") val refreshToken: String,
    @SerialName("expires_in") val expiresIn: Long,
    val user: UserResponse,
  )

  @Serializable private data class UserResponse(val id: String)

  private companion object {
    val JSON_MEDIA_TYPE = "application/json".toMediaType()
    val UUID_PATTERN = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")

    // A resposta do /auth traz muito mais campo do que o app usa, e o contrato cresce sem
    // aviso, entao ignorar desconhecido aqui e requisito e nao conveniencia.
    val json = Json { ignoreUnknownKeys = true }

    /** O padrao do OkHttp e 10 segundos, que e pouco para 4G ruim com lote grande. */
    fun defaultClient(): OkHttpClient =
      OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()
  }
}
