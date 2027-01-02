// O que as telas pedem ao robô. A janela de exemplo abre SEM robô: o estado é "desligado" e nada aqui o liga. A de verdade
// entrega o robô dela ([usarRobo]), e daí Hoje e Clientes leem o estado real e desligam por ele. Ligar é só pela Instalação.
package com.barberflow.app.messaging

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.screens.clientesNowEpochMs
import androidx.compose.ui.platform.LocalContext
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import ligacao.MotivoDoProblema
import ligacao.RoboDaJanela

internal const val ROBO_NAO_LIGA_AQUI = "O robô ainda não liga por esta janela do computador. Ele continua desligado."

/** A ficha do cliente, com o robô desligado (no celular ela manda ligar no topo de Clientes). */
internal const val ROBO_DESLIGADO_NA_FICHA =
    "Ele ainda não liga por esta janela do computador. Enquanto estiver desligado, ninguém recebe resposta."

internal const val ROBO_LIGA_PELA_INSTALACAO = "Para ligar o robô, abra Instalação no menu."

/** A mesma ficha, na janela de verdade. */
internal const val ROBO_DESLIGADO_LIGUE_NA_INSTALACAO =
    "Ligue em Instalação, no menu. Enquanto estiver desligado, ninguém recebe resposta."

/** O robô de cada pasta de dados aberta por uma janela. */
private val robos = ConcurrentHashMap<Context, RoboDaJanela>()

internal fun usarRobo(context: Context, robo: RoboDaJanela): AutoCloseable {
    robos[context] = robo
    return AutoCloseable { robos.remove(context, robo) }
}

/** O robô desta janela, para quem precisa pará-lo ([RoboDaJanela.pararEEsperar]); nulo na janela de exemplo. */
internal fun roboDaJanela(context: Context): RoboDaJanela? = robos[context]

/** As contagens do banco com o estado do robô desta janela; sem robô, é o desligado. */
internal suspend fun estadoDoRoboNaJanela(db: AppDatabase, context: Context, agora: Long = clientesNowEpochMs()): RobotStatus {
    val semRobo = estadoDoRoboDesligado(db, agora)
    val estado = robos[context]?.estado?.value ?: return semRobo
    val pausado = estado.parada?.motivo == MotivoDoProblema.PAUSOU_SOZINHO ||
        estado.parada?.motivo == MotivoDoProblema.LIMITE_DA_HORA
    // Pedido e não respondendo (ligando, ponte caída) é "desconectado": as telas não dizem ligado e deixam desligar.
    return semRobo.copy(paused = !estado.pedido || pausado, listenerConnected = estado.respondendo)
}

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
    val context = LocalContext.current
    val estado = remember(db) { mutableStateOf<RobotStatus?>(null) }
    LaunchedEffect(db, context) {
        while (true) {
            estado.value = estadoDoRoboNaJanela(db, context, clientesNowEpochMs())
            withContext(Dispatchers.Main.immediate) { delay(1500) }
        }
    }
    return estado
}

internal data class ResultadoRobo(val mensagem: String, val aviso: Boolean)

@Suppress("RedundantSuspendModifier")
internal suspend fun ligarRobo(context: Context): ResultadoRobo =
    ResultadoRobo(if (robos[context] == null) ROBO_NAO_LIGA_AQUI else ROBO_LIGA_PELA_INSTALACAO, aviso = true)

internal fun desligarRobo(context: Context): ResultadoRobo {
    val robo = robos[context] ?: return ResultadoRobo("O robô já está desligado neste computador.", aviso = true)
    robo.pedirParaDesligar()
    return ResultadoRobo("Automação pausada.", aviso = false)
}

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
