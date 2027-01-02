// Mesmo pacote e nome do `withTransaction` do room-ktx, que só existe no Android: o motor compila sem mudar uma linha.
package androidx.room

import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private class TransacaoAberta(val banco: RoomDatabase) : CoroutineContext.Element {
    @Volatile var condenada = false
    override val key: CoroutineContext.Key<TransacaoAberta> get() = Chave
    companion object Chave : CoroutineContext.Key<TransacaoAberta>
}

/** O contexto da transação que está rodando neste fio. */
private val doFio = ThreadLocal<CoroutineContext?>()

/**
 * Para quem fala com o banco sem ser `suspend` (o `execSQL` que o app do celular usa): o contexto da transação aberta neste
 * fio em [banco], sem o Job nem o despachante; vazio fora de uma. Um `runBlocking` com ele entra NA transação. Sem ele o Room
 * troca de fio, não se reconhece e espera para sempre a única conexão de escrita, que é a da própria transação.
 */
internal fun contextoDaTransacaoNoFio(banco: RoomDatabase): CoroutineContext {
    val contexto = doFio.get() ?: return EmptyCoroutineContext
    if (contexto[TransacaoAberta]?.banco !== banco) return EmptyCoroutineContext
    return contexto.minusKey(Job).minusKey(ContinuationInterceptor)
}

/**
 * Uma escrita por vez; tudo grava ou nada grava; chamada de dentro de outra entra na mesma transação.
 *
 * Duas diferenças do Room multiplataforma que aqui são desfeitas para ficar igual ao Android:
 * - Aninhada que falha CONDENA a transação de fora (o Room multiplataforma desfaria só a parte de dentro, com SAVEPOINT).
 * - O cancelamento de quem chamou chega ao bloco (o `useWriterConnection` roda sob o Job do banco). Depois que o bloco
 *   terminou, o cancelamento não desfaz mais nada: grava e só então relança, como no Android (`runCommittedTransaction`
 *   conta com isso para rodar o pós-commit só do que foi gravado).
 */
suspend fun <R> RoomDatabase.withTransaction(block: suspend () -> R): R {
    val externa = currentCoroutineContext()[TransacaoAberta]
    if (externa != null && externa.banco === this) {
        var deuCerto = false
        try {
            return block().also { deuCerto = true }
        } finally {
            if (!deuCerto) externa.condenada = true
        }
    }
    val chamador = currentCoroutineContext()[Job]
    val resultado = useWriterConnection { conexao ->
        conexao.immediateTransaction {
            val aberta = TransacaoAberta(this@withTransaction)
            var terminou = false
            var valor: R? = null
            try {
                withContext(if (chamador == null) aberta else chamador + aberta) {
                    withContext(doFio.asContextElement(currentCoroutineContext())) {
                        valor = block()
                        terminou = true
                    }
                }
            } catch (cancelada: CancellationException) {
                if (!terminou) throw cancelada
            }
            @Suppress("UNCHECKED_CAST")
            val pronto = valor as R
            if (aberta.condenada) rollback(pronto)
            pronto
        }
    }
    chamador?.ensureActive()
    return resultado
}
