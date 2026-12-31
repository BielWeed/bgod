// O que as telas pedem ao robô. Nesta etapa a janela abre SEM robô: o estado é "desligado" e nada aqui o liga.
package com.barberflow.app.messaging

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.screens.clientesNowEpochMs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal const val ROBO_NAO_LIGA_AQUI = "O robô ainda não liga por esta janela do computador. Ele continua desligado."

/** A ficha do cliente, com o robô desligado (no celular ela manda ligar no topo de Clientes). */
internal const val ROBO_DESLIGADO_NA_FICHA =
    "Ele ainda não liga por esta janela do computador. Enquanto estiver desligado, ninguém recebe resposta."

/**
 * O robô desligado, com as contagens de verdade do banco (as mesmas contas do celular). Os pré-requisitos vão todos como
 * atendidos e `paused = true` para a tela dizer "desligado" em vez de mandar fazer um passo a passo que o computador não tem.
 */
internal suspend fun estadoDoRoboDesligado(db: AppDatabase, agora: Long = clientesNowEpochMs()): RobotStatus {
    val (contagem, conferida) = try {
        val linhas = db.clientesDao().robotStatusAttentionRows(OperationalMessageProcessor.LOOP_BREAKER_LIMIT)
        evaluateStatusAttentionRows(linhas, agora).counts to true
    } catch (_: Exception) {
        // Só desiste se quem pediu desistiu: um banco fechado também chega aqui como "cancelado" e é falha de leitura.
        currentCoroutineContext().ensureActive()
        ConversationStatusCounts() to false
    }
    return RobotStatus(
        licensed = true,
        notificationPermission = true,
        listenerConnected = false,
        operationalConsent = true,
        paused = true,
        pausedConversations = contagem.needsYou,
        blockedConversations = contagem.blocked,
        contagemConferida = conferida,
    )
}

@Composable
fun rememberRobotStatus(db: AppDatabase): State<RobotStatus?> {
    val estado = remember(db) { mutableStateOf<RobotStatus?>(null) }
    LaunchedEffect(db) {
        while (true) {
            estado.value = estadoDoRoboDesligado(db, clientesNowEpochMs())
            withContext(Dispatchers.Main.immediate) { delay(1500) }
        }
    }
    return estado
}

internal data class ResultadoRobo(val mensagem: String, val aviso: Boolean)

@Suppress("UNUSED_PARAMETER", "RedundantSuspendModifier")
internal suspend fun ligarRobo(context: Context): ResultadoRobo = ResultadoRobo(ROBO_NAO_LIGA_AQUI, aviso = true)

@Suppress("UNUSED_PARAMETER")
internal fun desligarRobo(context: Context): ResultadoRobo = ResultadoRobo("O robô já está desligado neste computador.", aviso = true)

/** Os avisos do robô no celular. Sem robô ligado não há aviso aberto nem limite de repetição para zerar. */
internal class BarberRequestAlerts(@Suppress("UNUSED_PARAMETER") context: Context) {
    @Suppress("UNUSED_PARAMETER")
    fun ownerReturned(conversationId: String) = Unit

    companion object {
        const val CHANNEL_NAME = "Cliente pediu o barbeiro"
    }
}

/** O botão "Ligar avisos" só aparece com o robô ligado, o que não acontece aqui. */
@Composable
internal fun rememberEnableAlerts(): () -> Unit = remember { {} }
