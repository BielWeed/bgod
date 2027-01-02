package com.barberflow.app.data

import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.barberflow.app.contatos.MARCADO_EVENT_PREFIX
import com.barberflow.app.contatos.OUTRA_EVENT_PREFIX
import com.barberflow.app.contatos.SOLTA_EVENT_PREFIX
import java.io.File
import kotlinx.coroutines.Dispatchers

/**
 * Parte do [AppDatabase] que muda por aparelho (no celular: `AberturaDoBanco` do app, com as migrações antigas).
 *
 * O computador nasce já na versão atual do esquema, então não há migração aqui. Quando o app subir a versão, o computador
 * RECUSA abrir um banco antigo (nada de apagar e recriar) até ganhar a migração correspondente.
 */
open class AberturaDoBanco {
    /** Abre (ou cria) o banco em [arquivo]. Quem abre fecha. */
    fun open(arquivo: File): AppDatabase = Room.databaseBuilder<AppDatabase>(arquivo.absolutePath)
        .setDriver(GravaNoDisco(BundledSQLiteDriver()))
        .setQueryCoroutineContext(Dispatchers.IO)
        .addCallback(GuardaHoraDoBloqueio)
        .build()
}

/** Cria o gatilho na abertura, depois de o Room ter as tabelas prontas. Gatilho não entra no esquema que o Room confere. */
private object GuardaHoraDoBloqueio : RoomDatabase.Callback() {
    override fun onOpen(connection: SQLiteConnection) {
        connection.execSQL(GATILHO_DA_HORA_DO_BLOQUEIO)
    }
}

private fun intervalo(prefixo: String) = "(eventKey >= '$prefixo' AND eventKey < '${prefixo.dropLast(1)};')"

/**
 * Só no computador: o app não grava QUANDO uma conversa foi bloqueada, e a cópia levada ao celular precisa da hora para
 * disputar com um desbloqueio feito lá (ver `CopiaDeSeguranca`). Bloquear é um UPDATE; restaurar uma cópia INSERE e não
 * dispara. A hora segue a regra do app para as escolhas do dono (`gravarEscolhaDoDono`): nunca atrás da última já guardada.
 * `DELETE` e depois `INSERT`, sem `OR REPLACE`: o `OR ABORT` do comando que dispara manda no gatilho, e bloquear pela
 * segunda vez falharia. Mudou o texto, mude o nome: `IF NOT EXISTS` mantém o que já está no banco.
 */
private val GATILHO_DA_HORA_DO_BLOQUEIO = """
    CREATE TRIGGER IF NOT EXISTS pc_hora_do_bloqueio
    AFTER UPDATE OF blocked ON messaging_bindings
    WHEN OLD.blocked = 0 AND NEW.blocked = 1 AND NEW.lastSeenAt > 0
    BEGIN
        DELETE FROM inbound_events WHERE eventKey = '$MARCADO_EVENT_PREFIX' || NEW.conversationId;
        INSERT INTO inbound_events (eventKey, receivedAt) VALUES ('$MARCADO_EVENT_PREFIX' || NEW.conversationId, MAX(
            CAST((julianday('now') - 2440587.5) * 86400000 AS INTEGER),
            IFNULL((SELECT MAX(receivedAt) FROM inbound_events WHERE ${intervalo(SOLTA_EVENT_PREFIX)}
                OR ${intervalo(MARCADO_EVENT_PREFIX)} OR ${intervalo(OUTRA_EVENT_PREFIX)}), 0) + 1));
    END
""".trimIndent()

/**
 * O computador da loja pode desligar no meio (queda de luz, tomada). O Room abre cada conexão com `synchronous = NORMAL`, que nesse
 * caso pode voltar no tempo: o cliente já leu "Horário confirmado" e o horário some. Aqui toda conexão fica em FULL: só segue
 * depois de o disco confirmar.
 */
private class GravaNoDisco(private val driver: SQLiteDriver) : SQLiteDriver {
    override fun open(fileName: String): SQLiteConnection {
        val conexao = driver.open(fileName)
        return object : SQLiteConnection by conexao {
            override fun prepare(sql: String): SQLiteStatement =
                conexao.prepare(if (PEDE_NORMAL.matches(sql)) "PRAGMA synchronous = FULL" else sql)
        }
    }

    private companion object {
        val PEDE_NORMAL = Regex("""\s*PRAGMA\s+synchronous\s*=\s*NORMAL\s*;?\s*""", RegexOption.IGNORE_CASE)
    }
}
