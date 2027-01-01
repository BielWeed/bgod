// Abre a janela com o banco de exemplo numa pasta temporária NOVA. Não há opção para apontar outra pasta: esta prova nunca
// abre dado de verdade. O robô não é iniciado.
package prova

import android.content.Context
import androidx.activity.compose.PilhaDeVoltar
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.VectorPainter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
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

/** O quadrado verde com a tesoura, o mesmo do alto do menu. */
private class IconeDaJanela(private val tesoura: VectorPainter) : Painter() {
    override val intrinsicSize = Size(64f, 64f)

    override fun DrawScope.onDraw() {
        drawRoundRect(Color(0xFF00695C), cornerRadius = CornerRadius(size.minDimension / 5))
        val lado = size.minDimension * 0.6f
        translate((size.width - lado) / 2, (size.height - lado) / 2) {
            with(tesoura) { draw(Size(lado, lado), colorFilter = ColorFilter.tint(Color.White)) }
        }
    }
}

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
            val tesoura = rememberVectorPainter(Icons.Outlined.ContentCut)
            val icone = remember(tesoura) { IconeDaJanela(tesoura) }
            JanelaDoBarberFlow(
                db, context, pilha,
                // A prova não liga o robô: não há o que parar.
                robo = ParaORobo {},
                estado = rememberWindowState(size = DpSize(1280.dp, 800.dp)),
                titulo = "Barber Flow (banco de exemplo)",
                aoFechar = ::exitApplication,
                icone = icone,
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
