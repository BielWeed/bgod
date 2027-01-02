// A entrada de verdade depois da junção: a pasta e a ponte são as do programa instalado, e a janela (a única que faz a cópia do
// dia) só existe com a trava da pasta.
import ativacao.AtivacaoNoComputador
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import ligacao.Energia
import ligacao.TravaDaPasta
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import plataforma.pastaDaBarbearia
import plataforma.ponteInstalada
import principal.BARBER_JA_ABERTO
import principal.OpcoesDoBarber
import principal.abrirBarber
import principal.opcoesDoBarber

private fun naPasta(teste: (File) -> Unit) {
    val casa = Files.createTempDirectory("barberflow-juncao-entrada-").toFile()
    try {
        teste(casa)
    } finally {
        casa.deleteRecursively()
    }
}

class JuncaoEntradaTest {
    @get:Rule val teto = Timeout.seconds(120)

    @Test
    fun `a entrada real usa a pasta da barbearia e a ponte que veio instalada`() = naPasta { casa ->
        val recursos = File(casa, "resources").apply { mkdirs() }
        File(recursos, "ponte.exe").writeText("de mentira")
        val outra = File(casa, "outra-ponte.exe").apply { writeText("de mentira") }
        val propriedade = { nome: String ->
            when (nome) {
                "compose.application.resources.dir" -> recursos.path
                // Não é caminho da entrada instalada: ninguém troca a ponte por fora.
                "barberflow.ponte" -> outra.path
                else -> null
            }
        }
        val ambiente = { nome: String -> if (nome == "LOCALAPPDATA") casa.path else null }

        val opcoes = opcoesDoBarber(emptyArray(), propriedade, ambiente)!!

        assertEquals(File(pastaDaBarbearia(ambiente, ""), "dados"), opcoes.pasta)
        assertEquals(ponteInstalada(propriedade), opcoes.ponte)
        assertEquals(File(recursos, "ponte.exe"), opcoes.ponte)
        assertNull(opcoesDoBarber(emptyArray(), { null }, ambiente)!!.ponte, "fora do programa instalado não há ponte")
    }

    @Test
    fun `a copia do dia nao roda sem a trava da pasta - com ela ocupada nenhuma janela abre`() = naPasta { casa ->
        val avisos = mutableListOf<String>()
        var janelas = 0
        val daMaquina = AtivacaoNoComputador(File(casa, "ativacao"), identificador = { "3f2504e0-4f89-11d3-9a0c-0305e82c3301" })
        val semEnergia = object : Energia {
            override fun manter() = false
            override fun soltar() = Unit
        }
        fun abrir(naJanela: () -> Unit) = abrirBarber(
            OpcoesDoBarber(casa, ponte = null), avisos::add, daMaquina, energia = semEnergia, pegarTrava = { null },
        ) { _, _, _, _ ->
            janelas++
            naJanela()
        }

        TravaDaPasta.pegar(casa)!!.use {
            assertEquals(2, abrir {})
        }
        assertEquals(0, janelas)
        assertEquals(listOf(BARBER_JA_ABERTO), avisos)
        assertFalse(File(casa, "barber-flow.db").exists(), "abriu o banco sem a trava")
        assertFalse(File(casa, "copias").exists())

        // E enquanto a janela existe, a trava é dela: uma segunda instância não chega a fazer cópia.
        assertEquals(0, abrir { assertNull(TravaDaPasta.pegar(casa)) })
        assertEquals(1, janelas)
    }
}
