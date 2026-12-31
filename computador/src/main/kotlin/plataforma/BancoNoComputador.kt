package com.barberflow.app.data

import androidx.room.Room
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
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
        .build()
}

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
