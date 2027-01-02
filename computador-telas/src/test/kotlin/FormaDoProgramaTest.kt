// A forma (travado, teste ou venda) sai SÓ da montagem. Nada que se passe ao abrir o programa a muda.
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import org.junit.Test
import principal.AINDA_NAO_LIBERADO
import principal.Forma
import principal.OpcoesDoBarber
import principal.formaDoPrograma
import principal.formaDoTexto
import principal.marcaDaEscolha
import principal.opcoesDoBarber
import principal.tituloDaJanela

class FormaDoProgramaTest {
    @Test
    fun `montado sem escolher a forma o programa e o travado`() {
        assertEquals(Forma.TRAVADO, formaDoPrograma())
    }

    @Test
    fun `so as duas palavras exatas destravam, o resto e travado`() {
        assertEquals(Forma.TESTE, formaDoTexto("teste\n"))
        assertEquals(Forma.VENDA, formaDoTexto("venda"))
        for (outro in listOf(null, "", "travado", "VENDA", "Teste", "venda teste", "true")) {
            assertEquals(Forma.TRAVADO, formaDoTexto(outro), "'$outro'")
        }
    }

    @Test
    fun `a forma decide a recusa e a ponte sai sem contato, que quem poe e o robo`() {
        val ponte = File("ponte.exe")
        assertEquals(AINDA_NAO_LIBERADO, OpcoesDoBarber(File("x"), ponte).recusa)
        assertNull(OpcoesDoBarber(File("x"), ponte, Forma.TESTE).recusa)
        assertNull(OpcoesDoBarber(File("x"), ponte, Forma.VENDA).recusa)
        for (forma in Forma.entries) {
            assertEquals(listOf(ponte.path, "WhatsApp"), OpcoesDoBarber(File("x"), ponte, forma).comandoDaPonte)
            assertNull(OpcoesDoBarber(File("x"), null, forma).comandoDaPonte)
        }
    }

    @Test
    fun `nenhum argumento, variavel ou propriedade escolhe a forma`() {
        val casa = Files.createTempDirectory("barberflow-forma-").toFile()
        try {
            // Tudo o que o programa possa perguntar de fora responde "venda".
            val propriedade = { nome: String -> if (nome == "compose.application.resources.dir") casa.path else "venda" }
            val ambiente = { nome: String -> if (nome == "LOCALAPPDATA") casa.path else "venda" }
            assertEquals(Forma.TRAVADO, opcoesDoBarber(emptyArray(), propriedade, ambiente)!!.forma)
            for (args in listOf(
                arrayOf("--permitir-whatsapp-real"),
                arrayOf("--contato-de-teste", "Fulano"),
                arrayOf("--permitir-whatsapp-real", "--contato-de-teste", "Fulano"),
                arrayOf("venda"),
                arrayOf("--forma", "venda"),
            )) {
                for (forma in Forma.entries) {
                    assertNull(opcoesDoBarber(args, propriedade, ambiente, forma), args.joinToString(" "))
                }
            }
        } finally {
            casa.deleteRecursively()
        }
    }

    @Test
    fun `a marca muda com a forma, a versao e a instalacao, e repete quando nada mudou`() {
        val base = marcaDaEscolha(Forma.VENDA, "1.0.0", 1_000)
        assertEquals(base, marcaDaEscolha(Forma.VENDA, "1.0.0", 1_000))
        assertNotEquals(base, marcaDaEscolha(Forma.TESTE, "1.0.0", 1_000))
        assertNotEquals(base, marcaDaEscolha(Forma.VENDA, "1.0.1", 1_000))
        assertNotEquals(base, marcaDaEscolha(Forma.VENDA, "1.0.0", 2_000))
        // Sem saber quando foi instalado, nunca vale o de antes.
        assertNotEquals(marcaDaEscolha(Forma.VENDA, "1.0.0", null), marcaDaEscolha(Forma.VENDA, "1.0.0", null))
    }

    @Test
    fun `a entrada tira a marca da versao e de quando a ponte foi instalada`() {
        val casa = Files.createTempDirectory("barberflow-marca-").toFile()
        try {
            val ponte = File(casa, "ponte.exe").apply { writeText("de mentira") }
            val propriedade = { nome: String ->
                when (nome) {
                    "compose.application.resources.dir" -> casa.path
                    "jpackage.app-version" -> "1.0.0"
                    else -> null
                }
            }
            val ambiente = { _: String -> casa.path }
            val vistos = mutableListOf<File>()
            val opcoes = opcoesDoBarber(emptyArray(), propriedade, ambiente, Forma.VENDA) { vistos.add(it); 1_000L }!!
            assertEquals(listOf(ponte), vistos)
            assertEquals(marcaDaEscolha(Forma.VENDA, "1.0.0", 1_000), opcoes.marca)
        } finally {
            casa.deleteRecursively()
        }
    }

    @Test
    fun `a janela da versao de teste diz no titulo que e de teste`() {
        assertEquals("Barber Flow (VERSÃO DE TESTE)", tituloDaJanela(Forma.TESTE))
        assertEquals("Barber Flow", tituloDaJanela(Forma.VENDA))
        assertEquals("Barber Flow", tituloDaJanela(Forma.TRAVADO))
    }
}
