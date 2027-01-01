// Com a janela minimizada ninguém vê a tela: quando o robô desiste ou se pausa, o Windows avisa e a barra de tarefas pisca.
package telas

import java.awt.Color
import java.awt.SystemTray
import java.awt.Taskbar
import java.awt.TrayIcon
import java.awt.Window
import java.awt.image.BufferedImage
import ligacao.MotivoDoProblema

/** Sem nome nem texto de cliente: aparece por cima do que estiver na tela. */
internal const val O_ROBO_PAROU = "O robô parou de responder neste computador. Abra o Barber e veja a Instalação."

/** Ponte de pé que não fica pronta não desiste nunca: passado isto sem ver o WhatsApp, também é parada. */
internal const val SEM_VER_DEMAIS_MS = 5 * 60_000L

/**
 * Quando chamar: o robô parou de tentar, se pausou, ou está há [SEM_VER_DEMAIS_MS] sem ver o WhatsApp. Uma vez por
 * ocorrência: até o problema sumir não se repete. [agora] é um relógio em milissegundos que só anda para a frente.
 */
internal class ChamadoDaParada(private val agora: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private var chamado = false
    private var semVerDesde: Long? = null

    /** A frase a mostrar agora, ou nulo. */
    fun ver(estado: EstadoDaInstalacao): String? {
        val problema = estado.problema
        if (problema == null) {
            chamado = false
            semVerDesde = null
            return null
        }
        // Sem ver o WhatsApp e ainda tentando sozinho costuma voltar em segundos: só é parada quando demora.
        val parou = if (problema.desistiu || problema.motivo != MotivoDoProblema.SEM_VER_O_WHATSAPP) {
            semVerDesde = null
            true
        } else {
            val desde = semVerDesde ?: agora().also { semVerDesde = it }
            agora() - desde > SEM_VER_DEMAIS_MS
        }
        if (!parou || chamado) return null
        chamado = true
        return O_ROBO_PAROU
    }
}

/** O aviso do Windows (a bandeja do próprio Java) e o piscar na barra de tarefas. O que o computador não tiver é pulado. */
internal class ChamadoDoWindows(private val janela: Window) : AutoCloseable {
    private var icone: TrayIcon? = null

    fun chamar(frase: String) {
        runCatching {
            val barra = Taskbar.getTaskbar()
            if (barra.isSupported(Taskbar.Feature.USER_ATTENTION_WINDOW)) barra.requestWindowUserAttention(janela)
        }
        runCatching {
            if (SystemTray.isSupported()) {
                val daBandeja = icone ?: TrayIcon(quadradoDoBarber(), "Barber Flow").also {
                    it.isImageAutoSize = true
                    SystemTray.getSystemTray().add(it)
                    icone = it
                }
                daBandeja.displayMessage("Barber Flow", frase, TrayIcon.MessageType.WARNING)
            }
        }
    }

    override fun close() {
        icone?.let { runCatching { SystemTray.getSystemTray().remove(it) } }
        icone = null
    }

    private fun quadradoDoBarber() = BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB).also {
        val desenho = it.createGraphics()
        desenho.color = Color(0x00695C)
        desenho.fillRect(0, 0, 16, 16)
        desenho.dispose()
    }
}
