package com.barberflow.app.contrato

import android.content.Context
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.messaging.CofreDoWindows
import com.barberflow.app.messaging.MessagingSettings
import com.barberflow.app.messaging.OperationalQuotaResult
import com.barberflow.app.messaging.SecretBox
import com.barberflow.app.messaging.SendResult
import com.sun.jna.platform.win32.Crypt32Util
import com.sun.jna.platform.win32.WinCrypt
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout

/** Os freios com o `MessagingSettings` do app guardando em arquivo, numa JVM comum. */
class FreiosNoComputadorTest {
    @get:Rule val pasta = TemporaryFolder()
    @get:Rule val limite: Timeout = Timeout.seconds(60)
    private val relogio = ContratoDosFreios.Relogio()
    private lateinit var dados: File
    private lateinit var contexto: Context
    private lateinit var db: AppDatabase

    @Before fun abrir() {
        dados = pasta.newFolder("dados")
        contexto = Context(dados)
        db = AppDatabase.open(File(pasta.root, "barber-flow.db"))
        runBlocking { ContratoDoMotor.cadastrarBarbearia(db) }
    }

    @After fun fechar() {
        db.close()
        contexto.close()
    }

    private fun ajustes() = MessagingSettings(contexto, { relogio.agora })

    /** Fecha o programa e abre de novo sobre a mesma pasta. */
    private fun reabrir(): MessagingSettings {
        contexto.close()
        contexto = Context(dados)
        return ajustes()
    }

    private fun arquivoDosFreios() = File(dados, "messaging_safety.json")

    /** O temporário da gravação atômica vira uma pasta: toda gravação falha, o arquivo anterior fica como estava. */
    private fun quebrarDisco() = assertTrue(File(dados, "messaging_safety.json.novo").mkdir())

    private fun consertarDisco() = assertTrue(File(dados, "messaging_safety.json.novo").delete())

    private fun MessagingSettings.reivindicar(conversa: String = "c1") =
        claimOperationalReplyOutcomeIfActive(conversa, relogio.agora)

    private fun contrato(bloco: suspend () -> Unit) = runBlocking { withTimeout(30_000) { bloco() } }

    @Test fun `desligado ou pausado nao responde`() =
        contrato { ContratoDosFreios.desligadoOuPausadoNaoResponde(db, ajustes(), relogio) }

    @Test fun `decima terceira resposta no minuto nao sai`() =
        contrato { ContratoDosFreios.treteiraNoMinutoNaoResponde(db, ajustes(), relogio) }

    @Test fun `limite global pausa e solta na hora`() =
        contrato { ContratoDosFreios.limiteGlobalPausaESoltaNaHora(db, ajustes(), relogio) }

    @Test fun `limite por minuto abre de novo depois de um minuto`() {
        val ajustes = ajustes().also(ContratoDosFreios::ligar)
        repeat(12) { assertEquals(OperationalQuotaResult.ALLOWED, ajustes.reivindicar()) }
        relogio.agora += 59_999
        assertEquals(OperationalQuotaResult.CONVERSATION_MINUTE_LIMIT, ajustes.reivindicar())
        assertEquals(OperationalQuotaResult.ALLOWED, ajustes.reivindicar("c2"))
        relogio.agora += 1
        assertEquals(OperationalQuotaResult.ALLOWED, ajustes.reivindicar())
    }

    @Test fun `limite de 45 por hora por conversa`() {
        val ajustes = ajustes().also(ContratoDosFreios::ligar)
        val inicio = relogio.agora
        repeat(45) {
            relogio.agora = inicio + it * 70_000L
            assertEquals("resposta ${it + 1}", OperationalQuotaResult.ALLOWED, ajustes.reivindicar())
        }
        relogio.agora = inicio + 3_599_999
        assertEquals(OperationalQuotaResult.CONVERSATION_HOURLY_LIMIT, ajustes.reivindicar())
        assertEquals(OperationalQuotaResult.ALLOWED, ajustes.reivindicar("c2"))
        assertFalse("só a conversa para, não o robô", ajustes.paused)
        relogio.agora = inicio + 3_600_000
        assertEquals(OperationalQuotaResult.ALLOWED, ajustes.reivindicar())
    }

    @Test fun `cota do minuto e da hora nao zera ao reiniciar`() {
        var ajustes = ajustes().also(ContratoDosFreios::ligar)
        repeat(12) { ajustes.reivindicar() }
        ajustes = reabrir()
        ajustes.setListenerConnected(true)
        assertTrue(ajustes.operationalEnabled)
        assertFalse(ajustes.paused)
        assertEquals(OperationalQuotaResult.CONVERSATION_MINUTE_LIMIT, ajustes.reivindicar())
    }

    @Test fun `pausa global continua depois de reiniciar e solta na hora certa`() {
        var ajustes = ajustes().also(ContratoDosFreios::ligar)
        val inicio = relogio.agora
        repeat(25) { conversa -> repeat(12) { ajustes.reivindicar("c$conversa") } }
        assertEquals(OperationalQuotaResult.GLOBAL_HOURLY_LIMIT, ajustes.reivindicar("nova"))
        relogio.agora = inicio + 60_000
        ajustes = reabrir()
        ajustes.setListenerConnected(true)
        assertTrue(ajustes.paused)
        assertNull("pausado não reivindica", ajustes.reivindicar("nova"))
        relogio.agora = inicio + 3_600_000 - 1
        assertTrue(ajustes.paused)
        relogio.agora = inicio + 3_600_000
        assertFalse(ajustes.paused)
        assertEquals(OperationalQuotaResult.ALLOWED, ajustes.reivindicar("nova"))
    }

    @Test fun `muitas reivindicacoes ao mesmo tempo nao passam do limite`() {
        val primeiro = ajustes().also(ContratoDosFreios::ligar)
        val segundo = ajustes()
        val permitidas = AtomicInteger()
        val largada = CountDownLatch(1)
        val corridas = List(40) { i ->
            thread {
                largada.await()
                val qual = if (i % 2 == 0) primeiro else segundo
                if (qual.reivindicar() == OperationalQuotaResult.ALLOWED) permitidas.incrementAndGet()
            }
        }
        largada.countDown()
        corridas.forEach { it.join() }
        assertEquals(12, permitidas.get())
    }

    @Test fun `tres falhas seguidas pausam e o robo nao volta sozinho`() {
        var ajustes = ajustes().also(ContratoDosFreios::ligar)
        repeat(3) { ajustes.recordOperationalResult(SendResult.Failed("x")) }
        assertTrue(ajustes.paused)
        relogio.agora += 24 * 3_600_000L
        ajustes = reabrir()
        assertTrue(ajustes.paused)
        assertTrue(ajustes.stoppedForSafety())
    }

    @Test fun `falha de disco ao contar nao deixa passar resposta`() = contrato {
        val ajustes = ajustes().also(ContratoDosFreios::ligar)
        val conversa = ContratoDosFreios.Conversa(db, ajustes, relogio)
        assertTrue(conversa.diz("oi"))
        val antes = arquivoDosFreios().readText()
        quebrarDisco()
        assertThrows(IllegalStateException::class.java) { ajustes.reivindicar() }
        runCatching { conversa.diz("Maria Silva") }
        assertEquals("nada pode sair sem a conta gravada", 1, conversa.enviadas.size)
        assertEquals("o arquivo anterior fica inteiro", antes, arquivoDosFreios().readText())
        consertarDisco()
    }

    @Test fun `falha de disco ao religar nao deixa o robo ligado depois de reiniciar`() {
        val ajustes = ajustes()
        ajustes.operationalEnabled = true
        quebrarDisco()
        assertThrows(IllegalStateException::class.java) { ajustes.paused = false }
        consertarDisco()
        assertTrue(reabrir().paused)
    }

    private fun abreCorrompido(conteudo: String) {
        ajustes().also(ContratoDosFreios::ligar)
        contexto.close()
        arquivoDosFreios().writeText(conteudo)
        contexto = Context(dados)
        val depois = ajustes()
        depois.setListenerConnected(true)
        assertTrue("corrompido abre pausado", depois.paused)
        assertFalse(depois.operationalEnabled)
        assertNull(depois.reivindicar())
        val copias = dados.listFiles()!!.filter { it.name.startsWith("messaging_safety.json.corrompido-") }
        assertEquals("guarda uma cópia do que veio estragado", listOf(conteudo), copias.map { it.readText() })
        assertTrue("continua pausado na abertura seguinte", reabrir().paused)
    }

    @Test fun `arquivo com lixo abre pausado e guarda copia`() = abreCorrompido("{isto não é o arquivo")

    @Test fun `arquivo vazio abre pausado e guarda copia`() = abreCorrompido("")

    @Test fun `arquivo cortado no meio abre pausado e guarda copia`() =
        abreCorrompido("""{"versao":1,"valores":{"paused":["b","false"],"operational":["b","tr""")

    @Test fun `arquivo com valor de tipo desconhecido abre pausado`() =
        abreCorrompido("""{"versao":1,"valores":{"paused":["b","talvez"]}}""")

    /** Não conseguir LER não é o mesmo que estar estragado: não se grava estado novo por cima. */
    @Test fun `arquivo que nao se consegue ler nao e substituido`() {
        assertTrue(arquivoDosFreios().mkdir())
        assertTrue(runCatching { ajustes() }.isFailure)
        assertTrue(arquivoDosFreios().isDirectory)
    }

    private fun sohNoWindows() = assumeTrue(System.getProperty("os.name").startsWith("Windows"))

    /**
     * A lista de avisos fica cifrada. A linha de situação (`diagnostic`) repete o texto do aviso em claro, no celular
     * também: é a ÚNICA chave que pode ter o nome. Outra chave com o nome derruba este teste.
     */
    @Test fun `aviso ao dono fica cifrado no disco e e lido depois de reiniciar`() {
        sohNoWindows()
        var ajustes = ajustes()
        assertTrue(ajustes.recordUnsentConfirmationWarningIfNew("Joaquina Prado", listOf("saida-1")))
        val preferencias = contexto.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        assertTrue(preferencias.getString("op_dismissed_confirmations", null)!!.startsWith("enc1:"))
        val comONome = preferencias.all.filterValues { it.toString().contains("Joaquina") }.keys
        assertEquals(setOf("diagnostic"), comONome)
        ajustes = reabrir()
        assertTrue(ajustes.dismissedConfirmationWarnings.single().message.contains("Joaquina Prado"))
        assertTrue(ajustes.isConfirmationWarningRecorded("saida-1"))
        assertFalse(ajustes.recordUnsentConfirmationWarningIfNew("Joaquina Prado", listOf("saida-1")))
    }

    /**
     * O bloco da DPAPI diz, nos bytes 24 a 39, qual chave mestra o abre: a da conta ou a do computador. As duas cifragens
     * de controle provam que estes bytes separam uma coisa da outra.
     */
    @Test fun `o cofre e da conta do Windows, nao do computador inteiro`() {
        sohNoWindows()
        fun chaveMestra(bloco: ByteArray) = bloco.copyOfRange(24, 40).toList()
        fun controle(extra: Int) = chaveMestra(
            Crypt32Util.cryptProtectData(byteArrayOf(1, 2, 3), null, WinCrypt.CRYPTPROTECT_UI_FORBIDDEN or extra, "", null),
        )
        val daConta = controle(0)
        val doComputador = controle(WinCrypt.CRYPTPROTECT_LOCAL_MACHINE)
        assertFalse("o controle não distingue nada", daConta == doComputador)
        val cifrado = CofreDoWindows("teste").encrypt("aviso")!!
        val bloco = java.util.Base64.getDecoder().decode(cifrado.removePrefix("enc1:"))
        assertEquals(daConta, chaveMestra(bloco))
    }

    @Test fun `aviso adulterado no disco nao e lido`() {
        sohNoWindows()
        val ajustes = ajustes()
        assertTrue(ajustes.recordDismissedConfirmationWarning("Aviso da Joaquina"))
        val preferencias = contexto.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        val cifrado = preferencias.getString("op_dismissed_confirmations", null)!!
        val bytes = java.util.Base64.getDecoder().decode(cifrado.removePrefix("enc1:"))
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 1).toByte()
        preferencias.edit()
            .putString("op_dismissed_confirmations", "enc1:" + java.util.Base64.getEncoder().encodeToString(bytes))
            .commit()
        assertTrue(ajustes.dismissedConfirmationWarnings.isEmpty())
    }

    @Test fun `cifra que falha nao grava o aviso em texto claro`() {
        val semCifra = object : SecretBox {
            override fun encrypt(plaintext: String): String? = null
            override fun decrypt(ciphertext: String): String = error("sem cifra")
        }
        val ajustes = MessagingSettings(contexto, { relogio.agora }, semCifra)
        assertFalse(ajustes.recordUnsentConfirmationWarningIfNew("Joaquina Prado", listOf("saida-1")))
        assertFalse(ajustes.isConfirmationWarningRecorded("saida-1"))
        assertFalse(arquivoDosFreios().exists() && arquivoDosFreios().readText().contains("Joaquina"))
    }

    @Test fun `apagar os dados do robo deixa tudo pausado`() {
        val ajustes = ajustes().also(ContratoDosFreios::ligar)
        ajustes.clearLocalData()
        val depois = reabrir()
        assertTrue(depois.paused)
        assertFalse(depois.operationalEnabled)
        assertNotNull(depois.lastDiagnostic)
    }
}
