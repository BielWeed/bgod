// Abre a janela com o banco de exemplo numa pasta temporária NOVA. Não há opção para apontar outra pasta: esta prova nunca
// abre dado de verdade. O robô não é iniciado.
package prova

import android.content.Context
import androidx.activity.compose.PilhaDeVoltar
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import ativacao.AtivacaoNoComputador
import com.barberflow.app.data.AppDatabase
import java.io.File
import java.nio.file.Files
import java.time.ZonedDateTime
import kotlin.system.exitProcess
import kotlinx.coroutines.runBlocking
import telas.ESPERA_MAXIMA_AO_FECHAR_MS
import telas.JanelaDoBarberFlow
import telas.ParaORobo
import telas.fecharComLimite
import telas.iconeDaJanela

// Quando a janela passar a abrir a pasta de dados de verdade entram JUNTOS: ler o estado real do robô (hoje fixo em
// "desligado", aparelho/Robo.kt) e pegar a trava da pasta (ligacao/TravaDoComputador). Aqui a pasta é sempre nova e temporária.
fun main() {
    val pasta = Files.createTempDirectory("barberflow-exemplo-").toFile()
    val context = Context(pasta)
    val db = AppDatabase.open(File(pasta, "barber-flow.db"))
    try {
        runBlocking { semearBancoDeExemplo(db, ZonedDateTime.now()) }
        val pilha = PilhaDeVoltar()
        // O código do computador é o de verdade; o que for ativado aqui fica na pasta temporária e some ao fechar.
        val ativacao = AtivacaoNoComputador(File(pasta, "ativacao"))
        application(exitProcessOnExit = false) {
            JanelaDoBarberFlow(
                db, context, pilha,
                // A prova não liga o robô: não há o que parar.
                robo = ParaORobo { true },
                estado = rememberWindowState(size = DpSize(1280.dp, 800.dp)),
                titulo = "Barber Flow (banco de exemplo)",
                aoFechar = ::exitApplication,
                icone = iconeDaJanela(),
                ativacao = ativacao,
            )
        }
    } finally {
        // Gravação que ficou presa não pode deixar o programa rodando sem janela.
        val fechou = fecharComLimite(ESPERA_MAXIMA_AO_FECHAR_MS) {
            db.close()
            context.close()
        }
        pasta.deleteRecursively()
        if (!fechou) exitProcess(1)
    }
}
