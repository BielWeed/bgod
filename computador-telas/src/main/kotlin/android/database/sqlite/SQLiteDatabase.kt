// A conexão só de leitura que o `LocalDataTransfer` abre para copiar o banco parado num instante: uma conexão própria, do
// mesmo SQLite que o Room usa aqui.
package android.database.sqlite

import android.database.Cursor
import android.database.DatabaseErrorHandler
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import java.io.Closeable

class SQLiteDatabase private constructor(private val conexao: SQLiteConnection) : Closeable {
    val version: Int
        get() = rawQuery("PRAGMA user_version", null).use {
            it.moveToFirst()
            it.getLong(0).toInt()
        }

    fun rawQuery(sql: String, argumentos: Array<String>?): Cursor {
        val comando = conexao.prepare(sql)
        argumentos?.forEachIndexed { i, valor -> comando.bindText(i + 1, valor) }
        return CursorDoComando(comando)
    }

    fun execSQL(sql: String) {
        conexao.prepare(sql).use { it.step() }
    }

    fun beginTransactionReadOnly() = execSQL("BEGIN")

    fun endTransaction() = execSQL("COMMIT")

    override fun close() = conexao.close()

    private class CursorDoComando(private val comando: SQLiteStatement) : Cursor {
        override val columnNames: Array<String> = Array(comando.getColumnCount()) { comando.getColumnName(it) }

        override fun moveToNext(): Boolean = comando.step()

        override fun moveToFirst(): Boolean {
            comando.reset()
            return comando.step()
        }

        // Códigos do SQLite: 1 inteiro, 2 real, 3 texto, 4 blob, 5 nulo.
        override fun getType(columnIndex: Int): Int = when (val tipo = comando.getColumnType(columnIndex)) {
            5 -> Cursor.FIELD_TYPE_NULL
            else -> tipo
        }

        override fun getLong(columnIndex: Int): Long = comando.getLong(columnIndex)

        override fun getDouble(columnIndex: Int): Double = comando.getDouble(columnIndex)

        override fun getString(columnIndex: Int): String? =
            if (comando.isNull(columnIndex)) null else comando.getText(columnIndex)

        override fun close() = comando.close()
    }

    companion object {
        const val OPEN_READONLY = 1

        fun openDatabase(caminho: String, fabrica: Any?, opcoes: Int, aoCorromper: DatabaseErrorHandler?): SQLiteDatabase {
            val conexao = BundledSQLiteDriver().open(caminho, opcoes)
            // Com o banco ocupado por um instante, espera em vez de falhar a cópia.
            conexao.prepare("PRAGMA busy_timeout = 5000").use { it.step() }
            return SQLiteDatabase(conexao)
        }
    }
}
