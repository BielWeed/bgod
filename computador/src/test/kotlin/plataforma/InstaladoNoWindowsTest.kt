package plataforma

import ativacao.pastaDaAtivacao
import ativacao.pastaDaMarcaDoRelogio
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** O que o programa instalado pede ao Windows, com um Windows de mentira: nada aqui toca no registro de verdade. */
class InstaladoNoWindowsTest {
    @get:Rule val pasta = TemporaryFolder()

    private class RegistroDeMentira(var comando: String? = null, var marca: ByteArray? = null) : InicioDoWindows {
        var recusa = false
        var gravacoes = 0
        override fun comando(nome: String) = comando.also { check(nome == NOME_NO_INICIO) }
        override fun gravar(nome: String, comando: String) {
            check(nome == NOME_NO_INICIO)
            if (recusa) error("acesso negado")
            gravacoes++
            this.comando = comando
        }
        override fun apagar(nome: String) {
            check(nome == NOME_NO_INICIO)
            if (recusa) error("acesso negado")
            comando = null
        }
        override fun marcaDoGerenciador(nome: String) = marca
    }

    private val programa = File("C:\\Users\\Ana Maria\\AppData\\Local\\Programs\\Barber Flow\\Barber Flow.exe")
    private val esperado = "\"${programa.path}\""

    @Test fun `vem desligado`() {
        assertEquals(AoLigar.DESLIGADO, AbrirComOWindows(RegistroDeMentira(), programa).estado())
    }

    @Test fun `ligar grava o caminho entre aspas, porque tem espaco, e desligar apaga`() {
        val registro = RegistroDeMentira()
        val opcao = AbrirComOWindows(registro, programa)
        assertEquals(AoLigar.LIGADO, opcao.ligar())
        assertEquals(esperado, registro.comando)
        assertEquals(AoLigar.DESLIGADO, opcao.desligar())
        assertNull(registro.comando)
    }

    @Test fun `ligar duas vezes nao muda nada`() {
        val registro = RegistroDeMentira()
        val opcao = AbrirComOWindows(registro, programa)
        opcao.ligar()
        assertEquals(AoLigar.LIGADO, opcao.ligar())
        assertEquals(esperado, registro.comando)
    }

    @Test fun `sem programa instalado nao grava nada`() {
        val registro = RegistroDeMentira()
        val opcao = AbrirComOWindows(registro, null)
        assertFalse(opcao.disponivel)
        assertEquals(AoLigar.DESLIGADO, opcao.ligar())
        assertNull(registro.comando)
        assertEquals(0, registro.gravacoes)
    }

    @Test fun `comando que aponta para outro lugar nao conta como ligado e ligar corrige`() {
        val registro = RegistroDeMentira(comando = "\"C:\\Antigo\\Barber Flow.exe\"")
        val opcao = AbrirComOWindows(registro, programa)
        assertEquals(AoLigar.DESLIGADO, opcao.estado())
        assertEquals(AoLigar.LIGADO, opcao.ligar())
        assertEquals(esperado, registro.comando)
    }

    @Test fun `maiuscula diferente no caminho continua ligado`() {
        val registro = RegistroDeMentira(comando = esperado.uppercase())
        assertEquals(AoLigar.LIGADO, AbrirComOWindows(registro, programa).estado())
    }

    @Test fun `desligado no Gerenciador de Tarefas aparece assim mesmo depois de ligar`() {
        // O Windows guarda 12 bytes; primeiro byte impar = desligado pela pessoa.
        val registro = RegistroDeMentira(comando = esperado, marca = byteArrayOf(3, 0, 0, 0, 1, 2, 3, 4, 5, 6, 7, 8))
        val opcao = AbrirComOWindows(registro, programa)
        assertEquals(AoLigar.DESLIGADO_PELO_WINDOWS, opcao.estado())
        assertEquals(AoLigar.DESLIGADO_PELO_WINDOWS, opcao.ligar())
        registro.marca = byteArrayOf(2, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)
        assertEquals(AoLigar.LIGADO, opcao.estado())
        registro.marca = byteArrayOf()
        assertEquals(AoLigar.LIGADO, opcao.estado())
    }

    @Test fun `registro que recusa nao derruba o programa nem mente`() {
        val registro = RegistroDeMentira().apply { recusa = true }
        val opcao = AbrirComOWindows(registro, programa)
        assertEquals(AoLigar.DESLIGADO, opcao.ligar())
        registro.recusa = false
        opcao.ligar()
        registro.recusa = true
        assertEquals("continua ligado: nao apagou", AoLigar.LIGADO, opcao.desligar())
    }

    @Test fun `a pasta da barbearia fica fora da pasta do programa`() {
        val dados = pastaDaBarbearia({ if (it == "LOCALAPPDATA") "C:\\Users\\Ana\\AppData\\Local" else null }, "C:\\Users\\Ana")
        assertEquals(File("C:\\Users\\Ana\\AppData\\Local", "BarberFlow"), dados)
        val semVariavel = pastaDaBarbearia({ "" }, "C:\\Users\\Ana")
        assertEquals(File(File(File("C:\\Users\\Ana", "AppData"), "Local"), "BarberFlow"), semVariavel)
    }

    @Test fun `a ponte e a que veio junto do programa, e so se existir`() {
        val recursos = pasta.newFolder("resources")
        val propriedade = { nome: String -> if (nome == "compose.application.resources.dir") recursos.path else null }
        assertNull("pasta sem a ponte", ponteInstalada(propriedade))
        val ponte = File(recursos, "ponte.exe").apply { writeText("x") }
        assertEquals(ponte, ponteInstalada(propriedade))
        assertNull("fora do programa instalado", ponteInstalada { null })
    }

    @Test fun `o programa instalado e o que o lancador informa`() {
        assertEquals(programa, programaInstalado { if (it == "jpackage.app-path") programa.path else null })
        assertNull(programaInstalado { null })
        assertNull(programaInstalado { "" })
    }

    @Test fun `so diz que falta o WhatsApp quando o Windows respondeu que nao ha`() {
        fun situacao(codigo: Int, quantos: Int) = temPacote(codigo, quantos)
        assertEquals(true, situacao(ERRO_PRECISA_DE_ESPACO, 1))
        assertEquals(true, situacao(0, 1))
        assertEquals(false, situacao(0, 0))
        assertNull("o Windows falhou: nao se sabe", situacao(5, 0))
    }

    @Test fun `abre a Store no WhatsApp e cai no site quando a Store nao abre`() {
        val pedidos = mutableListOf<String>()
        assertTrue(abrirPaginaDoWhatsApp { pedidos += it; true })
        assertEquals(listOf("ms-windows-store://pdp/?ProductId=9NKSQGP7F2NH"), pedidos)
        pedidos.clear()
        assertTrue(abrirPaginaDoWhatsApp { pedidos += it; it.startsWith("https://") })
        assertEquals(listOf(WHATSAPP_NA_STORE, "https://apps.microsoft.com/detail/9nksqgp7f2nh"), pedidos)
        assertFalse(abrirPaginaDoWhatsApp { false })
    }

    /** O desinstalador e o programa precisam concordar no nome da pasta e do valor de inicio. */
    @Test fun `o instalador usa os mesmos nomes que o programa`() {
        val iss = File("../instalador-windows/BarberFlow.iss").readText(Charsets.UTF_8)
        assertTrue(iss.contains("#define PastaDosDados \"{localappdata}\\$NOME_DA_PASTA\""))
        assertTrue(iss.contains("#define NomeNoInicio \"$NOME_NO_INICIO\""))
        assertTrue(iss.contains("#define ProdutoDoWhatsApp \"$WHATSAPP_PRODUTO\""))
        assertTrue(iss.contains("#define PacoteDoWhatsApp \"$WHATSAPP_PACOTE\""))
        assertTrue(iss.contains("#define EventoDeFechar \"$EVENTO_DE_FECHAR\""))
    }

    /** A cópia de segurança vem de outra frente: antes da junção o arquivo não está aqui e este teste é pulado. */
    @Test fun `o desinstalador poupa a pasta onde o programa guarda as copias`() {
        val iss = File("../instalador-windows/BarberFlow.iss").readText(Charsets.UTF_8)
        val poupada = Regex("#define PastaDasCopias \"([^\"]+)\"").find(iss)!!.groupValues[1]
        assertEquals("copias", poupada)
        val salva = Regex("#define NomeDaCopia \"([^\"]+)\"").find(iss)!!.groupValues[1]
        assertEquals("barber-flow-dados", salva)
        val codigo = File("../computador-telas/src/main/kotlin/telas/CopiaDeSeguranca.kt")
        assumeTrue("sem a cópia de segurança neste ramo", codigo.exists())
        assertTrue(codigo.readText(Charsets.UTF_8).contains("PASTA_DAS_COPIAS = \"$poupada\""))
        assertTrue(codigo.readText(Charsets.UTF_8).contains("NOME_DA_COPIA = \"$salva"))
        // O texto do desinstalador diz onde elas ficam: dentro de "dados", a pasta que a entrada de verdade usa.
        val entrada = File("../computador-telas/src/main/kotlin/principal/AbrirBarber.kt").readText(Charsets.UTF_8)
        assertTrue(Regex("\"(BarberFlow/)?dados\"").containsMatchIn(entrada))
    }

    /**
     * Os tetos reais somados. O prazo do instalador cobre o caso comum (a gravação e o banco), não o pior (restauração e
     * robô): aí ele PEDE para esperar, e nunca encerra o programa à força.
     */
    @Test fun `o prazo do instalador cobre o comum e, no pior caso, ele pede para esperar sem encerrar o programa`() {
        fun numero(arquivo: String, padrao: String) =
            Regex(padrao).find(File(arquivo).readText(Charsets.UTF_8))!!.groupValues[1]
                .split('*').map { it.trim().replace("_", "").toLong() }.reduce(Long::times)
        val fechamento = "../computador-telas/src/main/kotlin/telas/Fechamento.kt"
        val gravacao = numero(fechamento, "ESPERA_MAXIMA_AO_FECHAR_MS = ([0-9_]+)L")
        val restauracao = numero(fechamento, "ESPERA_MAXIMA_DA_RESTAURACAO_MS = ([0-9_ *]+)L")
        val roboNaJanela = numero(fechamento, "ESPERA_MAXIMA_PARA_ENCERRAR_MS = ([0-9_]+)L")
        // Depois da janela a entrada espera o robô outra vez (parar de atender e acabar) e só então o banco.
        val roboNaSaida = 2 * numero("src/main/kotlin/ligacao/MotorDoRobo.kt", "pararMs: Long = ([0-9_]+)")
        val banco = gravacao
        val comum = gravacao + banco
        // A gravação, a restauração, a gravação que a pediu, o robô nas duas vezes e o banco.
        val pior = gravacao + restauracao + gravacao + roboNaJanela + roboNaSaida + banco
        val doInstalador = numero("../instalador-windows/BarberFlow.iss", "#define PrazoParaFecharMs ([0-9]+)")
        assertTrue("instalador $doInstalador ms, caso comum $comum ms", doInstalador >= comum + 3_000)
        assertTrue("o pior caso ($pior ms) passa do instalador ($doInstalador ms): é o caso de pedir", pior > doInstalador)

        val iss = File("../instalador-windows/BarberFlow.iss").readText(Charsets.UTF_8)
        val oFechamento = iss.substringAfter("function FecharOPrograma(").substringBefore("function HaProgramaAberto")
        assertTrue("passado o prazo o instalador pergunta e deixa repetir", oFechamento.contains("MB_RETRYCANCEL"))
        assertEquals("o único encerramento à força é o da ponte", 1, Regex("taskkill\\.exe").findAll(iss).count())
        assertTrue(iss.substringAfter("procedure EncerrarAPonte;").substringBefore("function FecharOPrograma(").contains("taskkill.exe"))
    }

    /** Desinstalar ou atualizar não leva a ativação (fora da pasta dos dados) nem as cópias (poupadas dentro dela). */
    @Test fun `o instalador nao apaga a ativacao, a marca do relogio nem as copias`() {
        val casa = "C:\\Users\\Ana"
        val local = "$casa\\AppData\\Local"
        val dados = pastaDaBarbearia({ if (it == "LOCALAPPDATA") local else null }, casa)
        val fora = listOf(pastaDaAtivacao(local, casa), pastaDaMarcaDoRelogio("$casa\\AppData\\Roaming", casa))
        for (pasta in fora) {
            assertFalse("$pasta ficaria dentro de $dados", pasta == dados || pasta.path.startsWith(dados.path + File.separator))
        }
        val iss = File("../instalador-windows/BarberFlow.iss").readText(Charsets.UTF_8)
        // Fora de comentário o instalador nem escreve o nome dessas pastas: não há como apagá-las.
        val codigo = iss.lines().map { it.trim() }.filterNot { it.startsWith(";") || it.startsWith("{ ") }.joinToString("\n")
        for (pasta in fora) assertFalse(pasta.name, codigo.contains(pasta.name))
        assertTrue(codigo.contains("CompareText(Achado.Name, '{#PastaDasCopias}') = 0"))
    }

    /** O título do aviso se chama "Title" no Windows 11 e "TitleText" no Windows 10: sem os dois o robô não responde no 10. */
    @Test fun `a ponte procura o titulo do aviso pelos nomes do Windows 10 e do 11`() {
        val ponte = File("../ponte-windows/Ponte.cs").readText(Charsets.UTF_8)
        assertEquals("o título só se lê num lugar", 1, Regex("Texto\\([a-zA-Z.]+, \"Title\"\\)").findAll(ponte).count())
        assertTrue(ponte.contains("Texto(n, \"TitleText\")"))
    }

    /** Windows antigo ou de 32 bits: o instalador recusa dizendo o que precisa, não só "versão não suportada". */
    @Test fun `o instalador recusa o que nao roda com uma frase que diz o que precisa`() {
        val iss = File("../instalador-windows/BarberFlow.iss").readText(Charsets.UTF_8)
        assertTrue(iss.contains("\nMinVersion=10.0.18362"))
        assertTrue(iss.contains("\nArchitecturesAllowed=x64compatible"))
        val frase = iss.lines().single { it.startsWith("pt.WindowsVersionNotSupported=") }
        for (parte in listOf("Windows 10 de 64 bits", "1903", "Windows 11", "Nada foi instalado")) assertTrue(parte, frase.contains(parte))
    }
}
