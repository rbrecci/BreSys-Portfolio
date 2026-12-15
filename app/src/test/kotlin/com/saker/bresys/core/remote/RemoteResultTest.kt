package com.saker.bresys.core.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A traducao de status em decisao e a regra mais importante do transporte, porque e ela
 * que decide se a entrada volta para a fila, se morre em conflito ou se derruba o ciclo.
 * Por isso ela e funcao pura e testada aqui, em vez de viver espalhada em `when` dentro
 * do cliente HTTP.
 */
class RemoteResultTest {

  @Test
  fun `dois e meia e aceite`() {
    assertTrue(remoteResultFor(200, null) is RemoteResult.Accepted)
    assertTrue(remoteResultFor(201, null) is RemoteResult.Accepted)
    assertTrue(remoteResultFor(204, null) is RemoteResult.Accepted)
  }

  @Test
  fun `quatrocentos e um e sessao, nao conteudo`() {
    // Token vencido nao e culpa da entrada, entao nao pode virar conflito: marcar
    // conflito aqui jogaria dado bom fora.
    assertTrue(remoteResultFor(401, "JWT expired") is RemoteResult.Unauthorized)
  }

  @Test
  fun `quatrocentos e tres sem codigo de politica continua sendo sessao`() {
    assertTrue(remoteResultFor(403, "forbidden") is RemoteResult.Unauthorized)
  }

  @Test
  fun `quatrocentos e tres de politica de linha e recusa de conteudo`() {
    // A politica de reminder_logs olha o event_id da propria linha, entao o 42501 diz
    // exatamente qual linha esta errada. Tratar como sessao encerrava o ciclo inteiro e
    // uma linha com referencia solta travava todas as outras.
    val corpo = """{"code":"42501","message":"new row violates row-level security policy"}"""
    val resultado = remoteResultFor(403, corpo)

    assertTrue(resultado is RemoteResult.Rejected)
    assertEquals(403, (resultado as RemoteResult.Rejected).status)
    assertEquals(corpo, resultado.body)
  }

  @Test
  fun `o resto do quatrocentos e recusa de conteudo, com o corpo preservado`() {
    // O corpo vai para last_error e e a unica pista do que estava errado na linha.
    val resultado = remoteResultFor(400, """{"code":"23503","message":"violates foreign key"}""")

    assertTrue(resultado is RemoteResult.Rejected)
    resultado as RemoteResult.Rejected
    assertEquals(400, resultado.status)
    assertTrue(resultado.body!!.contains("23503"))
  }

  @Test
  fun `conflito de chave tambem e recusa de conteudo`() {
    assertTrue(remoteResultFor(409, "duplicate key") is RemoteResult.Rejected)
    assertTrue(remoteResultFor(422, "unprocessable") is RemoteResult.Rejected)
  }

  @Test
  fun `cinco e indisponibilidade, nao recusa`() {
    // Servidor com problema nao diz nada sobre a entrada. Marcar conflito aqui perderia
    // dado por causa de uma manutencao do Supabase.
    assertTrue(remoteResultFor(500, "internal") is RemoteResult.Unavailable)
    assertTrue(remoteResultFor(503, "unavailable") is RemoteResult.Unavailable)
  }

  @Test
  fun `a indisponibilidade carrega o status na mensagem`() {
    val resultado = remoteResultFor(503, "unavailable") as RemoteResult.Unavailable

    assertTrue(resultado.cause.message!!.contains("503"))
  }
}
