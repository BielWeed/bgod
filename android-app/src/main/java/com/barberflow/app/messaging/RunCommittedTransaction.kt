package com.barberflow.app.messaging

import androidx.room.withTransaction
import com.barberflow.app.data.AppDatabase
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Executa [block] sob [context] sem deixar [VirtualMachineError] atravessar a fronteira de
 * [withContext], evitando que o StackTraceRecovery do kotlinx.coroutines clone o erro (e aloque
 * heap durante um OutOfMemoryError).
 */
@Suppress("UNCHECKED_CAST")
internal suspend fun <T> withContextExactVm(
    context: CoroutineContext,
    block: suspend () -> T,
): T {
    var vmError: VirtualMachineError? = null
    val result = try {
        withContext(context) {
            try {
                block()
            } catch (vm: VirtualMachineError) {
                vmError = vm
                null
            }
        }
    } catch (cancelled: CancellationException) {
        val fatal = vmError
        if (fatal != null) throw fatal
        throw cancelled
    }
    val fatal = vmError
    if (fatal != null) throw fatal
    return result as T
}

/**
 * Garante que efeitos pós-commit rodem sob [NonCancellable] mesmo se a corrotina for cancelada ao
 * sair de [withTransaction] (depois do commit SQLite), sem envolver a própria transação em
 * [NonCancellable] (preservando timeouts de I/O).
 *
 * Como `ready = true` só roda na última linha síncrona de `block` (sem ponto de suspensão antes de
 * `setTransactionSuccessful`/`endTransaction`) e a recuperação captura apenas
 * [CancellationException], rollback ou falha SQLite no commit nunca disparam [postCommit]. Essa
 * garantia contra rollback só vale fora de transação externa (`TransactionElement` ausente); em
 * uso aninhado, os chamadores devem apenas coletar em lista local ou usar no-op. Se houve
 * cancelamento pós-commit, [postCommit] conclui (eventual falha não-[VirtualMachineError] vira
 * suprimida na raiz da cadeia de clones para não mascarar o cancelamento) e a exceção original é
 * relançada ao chamador. [VirtualMachineError] atravessa [withContextExactVm] preservando a mesma
 * instância sem alocação pelo `StackTraceRecovery`.
 */
internal suspend fun <T> AppDatabase.runCommittedTransaction(
    needsPostCommit: (T) -> Boolean,
    postCommit: suspend (T) -> Unit,
    block: suspend () -> T,
): T {
    var ready = false
    var committedValue: T? = null
    var primaryCancellation: CancellationException? = null
    val result = try {
        withTransaction {
            val value = block()
            committedValue = value
            ready = true
            value
        }
    } catch (cancelled: CancellationException) {
        primaryCancellation = cancelled
        if (!ready) throw cancelled
        @Suppress("UNCHECKED_CAST")
        committedValue as T
    }
    if (ready && needsPostCommit(result)) {
        if (primaryCancellation != null) {
            try {
                withContextExactVm(NonCancellable) {
                    try {
                        postCommit(result)
                    } catch (vm: VirtualMachineError) {
                        throw vm
                    } catch (postError: Throwable) {
                        addSuppressedToSameClassRoot(primaryCancellation, postError)
                    }
                }
            } catch (_: CancellationException) {
                // Preserva primaryCancellation como exceção principal ao sair de NonCancellable.
            }
        } else {
            withContextExactVm(NonCancellable) {
                postCommit(result)
            }
        }
    }
    if (primaryCancellation != null) throw primaryCancellation
    return result
}
