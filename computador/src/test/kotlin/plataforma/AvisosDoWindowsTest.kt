package plataforma

import ligacao.javaDoTeste
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

/** A ponte de mentira dos modos de conferência: o primeiro argumento diz o que ela faz, o último é o modo pedido. */
object PonteDosAvisosFalsa {
    @JvmStatic fun main(args: Array<String>) {
        val teste = args.last() == "--testar-avisos"
        when (args.first()) {
            "responde" -> println(if (teste) """{"t":"teste_avisos","resultado":"ok"}""" else """{"t":"permissao","resultado":"permitido"}""")
            "nega" -> println(
                if (teste) """{"t":"teste_avisos","resultado":"sem_permissao"}""" else """{"t":"permissao","resultado":"sem_permissao"}""",
            )
            "trava" -> Thread.sleep(60_000)
        }
    }
}

class AvisosDoWindowsTest {
    @get:Rule val teto = Timeout.seconds(90)

    private fun ponte(faz: String, prazoMs: Long = 30_000) =
        PonteDosAvisos(javaDoTeste("plataforma.PonteDosAvisosFalsa", faz), prazoDoTesteMs = prazoMs, prazoDaConsultaMs = prazoMs)

    @Test fun soALinhaDeOkContaComoFuncionando() {
        fun de(vararg linhas: String) = respostaDosAvisos(linhas.toList())
        assertEquals(RespostaDosAvisos.FUNCIONANDO, de("""{"t":"teste_avisos","resultado":"ok"}"""))
        assertEquals(RespostaDosAvisos.FUNCIONANDO, de("lixo", """{"t":"permissao","resultado":"permitido"}"""))
        assertEquals(RespostaDosAvisos.SEM_PERMISSAO, de("""{"t":"teste_avisos","resultado":"sem_permissao"}"""))
        assertEquals(RespostaDosAvisos.SEM_PERMISSAO, de("""{"t":"permissao","resultado":"sem_permissao"}"""))
        assertEquals(RespostaDosAvisos.NAO_CHEGOU, de("""{"t":"teste_avisos","resultado":"nao_leu"}"""))
        assertEquals(RespostaDosAvisos.NAO_CHEGOU, de("""{"t":"teste_avisos","resultado":"nao_mandou"}"""))
        assertEquals(RespostaDosAvisos.NAO_DEU, de())
        assertEquals(RespostaDosAvisos.NAO_DEU, de("""{"t":"pronto","app":"--testar-avisos"}"""))
        assertEquals(RespostaDosAvisos.NAO_DEU, de("""{"t":"teste_avisos","resultado":"outra coisa"}"""))
    }

    @Test fun aPonteEChamadaNoModoCertoEAResposta() {
        assertEquals(RespostaDosAvisos.FUNCIONANDO, ponte("responde").testar())
        assertTrue(ponte("responde").permitido())
        assertEquals(RespostaDosAvisos.SEM_PERMISSAO, ponte("nega").testar())
        assertFalse(ponte("nega").permitido())
    }

    @Test fun ponteMudaTravadaOuAusenteNaoEFuncionando() {
        assertEquals(RespostaDosAvisos.NAO_DEU, ponte("muda").testar())
        val antes = System.currentTimeMillis()
        assertEquals(RespostaDosAvisos.NAO_DEU, ponte("trava", prazoMs = 3_000).testar())
        assertTrue("não respeitou o prazo", System.currentTimeMillis() - antes < 30_000)
        assertEquals(RespostaDosAvisos.NAO_DEU, PonteDosAvisos(null).testar())
        assertFalse(PonteDosAvisos(null).permitido())
    }

    @Test fun oBotaoAbreAPaginaDeNotificacoesDaPrivacidade() {
        val pedidos = mutableListOf<String>()
        assertTrue(PonteDosAvisos(null, abrir = { pedidos.add(it) }).abrirAjustes())
        assertEquals(listOf("ms-settings:privacy-notifications"), pedidos)
    }
}
