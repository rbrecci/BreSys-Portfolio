package com.saker.bresys.core.remote

enum class RestoreTable(val wire: String) {
  REMINDERS("reminders"), EVENTS("events"), REMINDER_LOGS("reminder_logs"), ITEMS("items"),
  RULES("rules");
}

sealed interface RestorePageResult {
  data class Page(val rows: List<RestoreRow>, val lastRemoteId: String?) : RestorePageResult
  data object Unauthorized : RestorePageResult
  data class Rejected(val status: Int, val message: String) : RestorePageResult
  data class Unavailable(val cause: Throwable) : RestorePageResult
}

interface RemoteSource {
  val isConfigured: Boolean

  suspend fun readPage(table: RestoreTable, afterId: String?, ownerId: String): RestorePageResult
}
