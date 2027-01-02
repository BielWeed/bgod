// Se este computador deixa o Barber ler os avisos do Windows, sem ler aviso de ninguém: quem faz é a ponte, em modos
// separados do robô (ver o começo de ponte-windows/Ponte.cs).
package plataforma

import java.util.concurrent.TimeUnit
import org.json.JSONObject

internal enum class RespostaDosAvisos { FUNCIONANDO, SEM_PERMISSAO, NAO_CHEGOU, NAO_DEU }

internal const val AJUSTES_DOS_AVISOS = "ms-settings:privacy-notifications"

internal interface AvisosDoWindows {
    /** Manda um aviso do próprio Barber e confere que o leu. Sem permissão, antes pede ao Windows. */
    fun testar(): RespostaDosAvisos

    /** Só pergunta: não manda aviso e não pede nada. */
    fun permitido(): Boolean

    /** Abre a página das Configurações onde a pessoa liga a permissão. Falso quando nem o pedido saiu. */
    fun abrirAjustes(): Boolean
}

/** A resposta da ponte nos modos de conferência. Só "ok" e "permitido" contam; o que não se entende é [RespostaDosAvisos.NAO_DEU]. */
internal fun respostaDosAvisos(linhas: List<String>): RespostaDosAvisos {
    for (linha in linhas.asReversed()) {
        val dito = runCatching { JSONObject(linha) }.getOrNull() ?: continue
        val resposta = when (dito.optString("t") + " " + dito.optString("resultado")) {
            "teste_avisos ok", "permissao permitido" -> RespostaDosAvisos.FUNCIONANDO
            "teste_avisos sem_permissao", "permissao sem_permissao" -> RespostaDosAvisos.SEM_PERMISSAO
            "teste_avisos nao_leu", "teste_avisos nao_mandou" -> RespostaDosAvisos.NAO_CHEGOU
            else -> null
        }
        if (resposta != null) return resposta
    }
    return RespostaDosAvisos.NAO_DEU
}

internal class PonteDosAvisos(
    /** Como se chama a `ponte.exe`; nulo fora do programa instalado. */
    private val ponte: List<String>?,
    /** Cabe o pedido ao Windows (até um minuto) e a leitura do aviso. */
    private val prazoDoTesteMs: Long = 90_000,
    private val prazoDaConsultaMs: Long = 15_000,
    private val abrir: (String) -> Boolean = ::abrirNoWindows,
) : AvisosDoWindows {
    override fun testar(): RespostaDosAvisos = perguntar("--testar-avisos", prazoDoTesteMs)

    override fun permitido(): Boolean = perguntar("--conferir-permissao", prazoDaConsultaMs) == RespostaDosAvisos.FUNCIONANDO

    override fun abrirAjustes(): Boolean = abrir(AJUSTES_DOS_AVISOS)

    /** Poucas linhas, lidas depois de a ponte sair. A que não sai no prazo é fechada. */
    private fun perguntar(modo: String, prazoMs: Long): RespostaDosAvisos = try {
        val comando = ponte
        if (comando == null) {
            RespostaDosAvisos.NAO_DEU
        } else {
            val processo = ProcessBuilder(comando + modo).redirectError(ProcessBuilder.Redirect.DISCARD).start()
            try {
                processo.outputStream.close()
                if (processo.waitFor(prazoMs, TimeUnit.MILLISECONDS)) {
                    respostaDosAvisos(processo.inputStream.bufferedReader(Charsets.UTF_8).readLines())
                } else {
                    RespostaDosAvisos.NAO_DEU
                }
            } finally {
                if (processo.isAlive) processo.destroyForcibly()
            }
        }
    } catch (interrompida: InterruptedException) {
        throw interrompida
    } catch (_: Exception) {
        RespostaDosAvisos.NAO_DEU
    }
}
