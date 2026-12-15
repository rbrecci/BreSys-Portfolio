package com.saker.bresys.core.data

/**
 * Destino remoto enquanto o projeto no Supabase nao existe.
 *
 * Nao e um sumidouro: ele recusa o envio e nao devolve id nenhum, entao nenhuma
 * entrada sai da fila. Quando o remoto real entrar, a fila acumulada sobe inteira
 * em vez de ter sido descartada em silencio.
 */
class NoopRemoteSink : RemoteSink {
  override val isConfigured: Boolean = false

  override suspend fun push(entries: List<SyncEntry>): PushOutcome =
    PushOutcome(
      stoppedBy =
        IllegalStateException(
          "Nenhum remoto configurado: as ${entries.size} entradas continuam na fila.",
        ),
    )
}
