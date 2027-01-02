// As duas peças do `androidx.sqlite.db` (que só existe no Android) usadas pelo `LocalDataTransfer`.
package androidx.sqlite.db

import android.database.Cursor

class SimpleSQLiteQuery(val sql: String, val argumentos: Array<Any>)

interface SupportSQLiteDatabase {
    val isWriteAheadLoggingEnabled: Boolean
    val path: String?
    val version: Int

    fun query(sql: String): Cursor

    fun query(consulta: SimpleSQLiteQuery): Cursor

    fun execSQL(sql: String)

    fun inTransaction(): Boolean

    fun beginTransaction()

    fun beginTransactionNonExclusive()

    fun setTransactionSuccessful()

    fun endTransaction()
}
