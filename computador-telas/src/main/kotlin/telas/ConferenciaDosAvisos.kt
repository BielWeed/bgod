// O teste dos avisos que a tela Instalação pede: um por vez e, sem permissão, olhando de novo sozinho por um tempo.
package telas

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import plataforma.AvisosDoWindows
import plataforma.RespostaDosAvisos

internal enum class SituacaoDosAvisos { NAO_TESTADOS, TESTANDO, FUNCIONANDO, FALTA_PERMISSAO, NAO_CHEGOU, NAO_DEU }

internal class ConferenciaDosAvisos(
    private val windows: AvisosDoWindows,
    private val escopo: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val intervaloMs: Long = 3_000,
    /** Quantas vezes olha de novo sozinho: 40 de 3 em 3 segundos são dois minutos. */
    private val vezes: Int = 40,
) {
    private val atual = MutableStateFlow(SituacaoDosAvisos.NAO_TESTADOS)
    val situacao: StateFlow<SituacaoDosAvisos> = atual

    private var rodando: Job? = null

    /** Um teste por vez: clicar durante o teste não manda outro aviso. Clicar enquanto espera a permissão recomeça. */
    @Synchronized
    fun testar() {
        if (atual.value == SituacaoDosAvisos.TESTANDO) return
        rodando?.cancel()
        atual.value = SituacaoDosAvisos.TESTANDO
        rodando = escopo.launch {
            var resposta = perguntar()
            var vez = 0
            while (resposta == SituacaoDosAvisos.FALTA_PERMISSAO && vez < vezes) {
                delay(intervaloMs)
                vez++
                val pode = runCatching { windows.permitido() }.getOrDefault(false)
                // Um clique novo durante a consulta: quem segue é o teste dele.
                ensureActive()
                if (pode) {
                    atual.value = SituacaoDosAvisos.TESTANDO
                    resposta = perguntar()
                }
            }
        }
    }

    private fun perguntar(): SituacaoDosAvisos {
        val situacao = when (runCatching { windows.testar() }.getOrDefault(RespostaDosAvisos.NAO_DEU)) {
            RespostaDosAvisos.FUNCIONANDO -> SituacaoDosAvisos.FUNCIONANDO
            RespostaDosAvisos.SEM_PERMISSAO -> SituacaoDosAvisos.FALTA_PERMISSAO
            RespostaDosAvisos.NAO_CHEGOU -> SituacaoDosAvisos.NAO_CHEGOU
            RespostaDosAvisos.NAO_DEU -> SituacaoDosAvisos.NAO_DEU
        }
        atual.value = situacao
        return situacao
    }

    fun abrirAjustes(): Boolean = windows.abrirAjustes()
}
