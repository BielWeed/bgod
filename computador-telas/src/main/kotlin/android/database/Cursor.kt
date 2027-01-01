// O `Cursor` do Android, só com o que o `LocalDataTransfer` usa. Quem o implementa é `aparelho/BancoComoNoAndroid.kt`.
package android.database

import java.io.Closeable

interface Cursor : Closeable {
    val columnNames: Array<String>

    fun moveToNext(): Boolean

    fun moveToFirst(): Boolean

    fun getType(columnIndex: Int): Int

    fun getLong(columnIndex: Int): Long

    fun getDouble(columnIndex: Int): Double

    fun getString(columnIndex: Int): String?

    companion object {
        const val FIELD_TYPE_NULL = 0
        const val FIELD_TYPE_INTEGER = 1
        const val FIELD_TYPE_FLOAT = 2
        const val FIELD_TYPE_STRING = 3
        const val FIELD_TYPE_BLOB = 4
    }
}

fun interface DatabaseErrorHandler {
    fun onCorruption(banco: Any?)
}
