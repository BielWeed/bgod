// O `db.openHelper` que o `LocalDataTransfer` do app usa (no computador o Room não tem). Fica no pacote dele para ser achado
// sem import.
package com.barberflow.app

import android.database.Cursor
import androidx.room.RoomDatabase
import androidx.room.contextoDaTransacaoNoFio
import androidx.room.useReaderConnection
import androidx.room.useWriterConnection
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File
import kotlinx.coroutines.runBlocking

internal val RoomDatabase.openHelper: AjudaDoBanco get() = AjudaDoBanco(this)

/** O arquivo principal do banco, perguntado ao próprio SQLite. */
internal fun arquivoDoBanco(db: RoomDatabase): File = File(BancoAberto(db).path)

internal class AjudaDoBanco(private val db: RoomDatabase) {
    val databaseName: String get() = arquivoDoBanco(db).name
    val readableDatabase: SupportSQLiteDatabase get() = BancoAberto(db)
    val writableDatabase: SupportSQLiteDatabase get() = BancoAberto(db)
}

/**
 * Chamado de dentro de um `withTransaction`, entra NA transação porque leva o contexto dela ([contextoDaTransacaoNoFio]). É
 * o que faz o apagar da restauração voltar atrás junto com o resto.
 */
private class BancoAberto(private val db: RoomDatabase) : SupportSQLiteDatabase {
    override val isWriteAheadLoggingEnabled: Boolean get() = true

    private fun <T> noBanco(acao: suspend () -> T): T = runBlocking(contextoDaTransacaoNoFio(db)) { acao() }

    override val path: String get() = query("PRAGMA database_list").use {
        check(it.moveToFirst())
        requireNotNull(it.getString(2))
    }

    override val version: Int get() = query("PRAGMA user_version").use {
        it.moveToFirst()
        it.getLong(0).toInt()
    }

    override fun query(sql: String): Cursor = noBanco {
        db.useReaderConnection { conexao ->
            conexao.usePrepared(sql) { comando ->
                val nomes = Array(comando.getColumnCount()) { comando.getColumnName(it) }
                val linhas = ArrayList<Array<String?>>()
                while (comando.step()) {
                    linhas.add(Array(nomes.size) { if (comando.isNull(it)) null else comando.getText(it) })
                }
                CursorNaMemoria(nomes, linhas)
            }
        }
    }

    override fun query(consulta: SimpleSQLiteQuery): Cursor = semCaminho()

    override fun execSQL(sql: String) {
        noBanco { db.useWriterConnection { conexao -> conexao.usePrepared(sql) { it.step() } } }
    }

    override fun inTransaction(): Boolean = noBanco { db.useWriterConnection { it.inTransaction() } }

    // A cópia daqui usa a conexão própria (WAL). O caminho do Android sem WAL não existe no computador: falha em vez de
    // copiar sem a foto de um instante só.
    override fun beginTransaction() = semCaminho()

    override fun beginTransactionNonExclusive() = semCaminho()

    override fun setTransactionSuccessful() = semCaminho()

    override fun endTransaction() = semCaminho()

    private fun semCaminho(): Nothing = throw UnsupportedOperationException("o banco do computador precisa estar em WAL")
}

/** Só para as perguntas curtas ao SQLite (`PRAGMA`). */
private class CursorNaMemoria(override val columnNames: Array<String>, private val linhas: List<Array<String?>>) : Cursor {
    private var atual = -1

    override fun moveToNext(): Boolean {
        if (atual < linhas.size) atual++
        return atual < linhas.size
    }

    override fun moveToFirst(): Boolean {
        atual = 0
        return linhas.isNotEmpty()
    }

    override fun getType(columnIndex: Int): Int =
        if (linhas[atual][columnIndex] == null) Cursor.FIELD_TYPE_NULL else Cursor.FIELD_TYPE_STRING

    override fun getLong(columnIndex: Int): Long = linhas[atual][columnIndex]?.toLong() ?: 0L

    override fun getDouble(columnIndex: Int): Double = linhas[atual][columnIndex]?.toDouble() ?: 0.0

    override fun getString(columnIndex: Int): String? = linhas[atual][columnIndex]

    override fun close() = Unit
}
