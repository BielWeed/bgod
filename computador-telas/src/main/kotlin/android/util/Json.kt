// O leitor e o escritor de JSON do Android, só com o que o `LocalDataTransfer` usa, por cima do Gson (de onde os do Android
// nasceram). Assim o computador lê e grava a cópia com o MESMO arquivo do app, sem mudar uma linha dele.
package android.util

import com.google.gson.Strictness
import java.io.Closeable
import java.io.IOException
import java.io.Reader
import java.io.Writer

class MalformedJsonException(message: String) : IOException(message)

enum class JsonToken { BEGIN_ARRAY, END_ARRAY, BEGIN_OBJECT, END_OBJECT, NAME, STRING, NUMBER, BOOLEAN, NULL, END_DOCUMENT }

class JsonReader(entrada: Reader) : Closeable {
    // Estrito, como o do Android sem `setLenient`.
    private val gson = com.google.gson.stream.JsonReader(entrada).apply { strictness = Strictness.STRICT }

    private inline fun <T> comoNoAndroid(acao: () -> T): T = try {
        acao()
    } catch (erro: com.google.gson.stream.MalformedJsonException) {
        throw MalformedJsonException(erro.message.orEmpty()).apply { initCause(erro) }
    }

    fun peek(): JsonToken = comoNoAndroid { JsonToken.valueOf(gson.peek().name) }
    fun hasNext(): Boolean = comoNoAndroid { gson.hasNext() }
    fun nextName(): String = comoNoAndroid { gson.nextName() }
    fun nextString(): String = comoNoAndroid { gson.nextString() }
    fun nextBoolean(): Boolean = comoNoAndroid { gson.nextBoolean() }
    fun nextNull() = comoNoAndroid { gson.nextNull() }
    fun skipValue() = comoNoAndroid { gson.skipValue() }
    fun beginObject() = comoNoAndroid { gson.beginObject() }
    fun endObject() = comoNoAndroid { gson.endObject() }
    fun beginArray() = comoNoAndroid { gson.beginArray() }
    fun endArray() = comoNoAndroid { gson.endArray() }
    override fun close() = gson.close()
}

class JsonWriter(saida: Writer) : Closeable {
    private val gson = com.google.gson.stream.JsonWriter(saida)

    fun beginObject(): JsonWriter = apply { gson.beginObject() }
    fun endObject(): JsonWriter = apply { gson.endObject() }
    fun beginArray(): JsonWriter = apply { gson.beginArray() }
    fun endArray(): JsonWriter = apply { gson.endArray() }
    fun name(nome: String): JsonWriter = apply { gson.name(nome) }
    fun value(valor: String?): JsonWriter = apply { gson.value(valor) }
    fun value(valor: Boolean): JsonWriter = apply { gson.value(valor) }
    fun value(valor: Long): JsonWriter = apply { gson.value(valor) }
    fun value(valor: Double): JsonWriter = apply { gson.value(valor) }
    fun nullValue(): JsonWriter = apply { gson.nullValue() }
    fun flush() = gson.flush()
    override fun close() = gson.close()
}
