// A cópia depois de o dono ligar a conversa daqui ao cliente que veio do celular. Só dados inventados.
import com.barberflow.app.LocalDataTransfer
import com.barberflow.app.data.AppointmentEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ServiceEntity
import com.google.gson.JsonParser
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import ligacao.LigarCliente
import ligacao.Preparo
import ligacao.identidadeDoAviso
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import telas.CopiaDeSeguranca

private const val NOME = "Maria Silva"
private val DO_CELULAR = "wa:" + "a".repeat(64)
private val AQUI = identidadeDoAviso(NOME)
private val AGORA = AGORA_DOS_DESENHOS.toInstant().toEpochMilli()

private fun semearELigar(bancada: Bancada) = runBlocking {
    val dao = bancada.db.dao()
    dao.saveService(ServiceEntity("corte", "Corte", 30, 3500))
    dao.saveProfessional(ProfessionalEntity("joao", "João"))
    dao.saveClient(ClientEntity("antiga", NOME, "34999990000"))
    dao.saveClient(ClientEntity("novo", NOME, "", source = "whatsapp"))
    dao.saveMessagingBinding(MessagingBindingEntity(DO_CELULAR, NOME, "antiga", paused = false, lastSeenAt = AGORA - 86_400_000))
    dao.saveMessagingBinding(MessagingBindingEntity(AQUI, NOME, "novo", paused = false, lastSeenAt = AGORA - 60_000))
    dao.insertAppointment(AppointmentEntity("h1", "novo", "joao", "corte", AGORA + 86_400_000, AGORA + 88_200_000, "CONFIRMED", 3500))
    val ligacao = LigarCliente(bancada.db, bancada.context, { AGORA })
    val preparo = ligacao.preparar(AQUI, "antiga")
    assertTrue(preparo is Preparo.Pronto, "$preparo")
    assertNull(ligacao.ligar(preparo as Preparo.Pronto))
}

private fun copiaDeSeguranca(bancada: Bancada) = CopiaDeSeguranca(bancada.db, bancada.context, SEM_ROBO)

private fun conversasDe(bancada: Bancada) =
    runBlocking { bancada.db.clientesDao().allMessagingBindings() }.map { it.conversationId to it.clientId }

private fun donosDosHorarios(bancada: Bancada) = runBlocking { bancada.db.dao().appointments().first() }.map { it.clientId }

private fun marcasDe(bancada: Bancada) = runBlocking { bancada.db.dao().chavesDeEventos("trocada:", "trocada;") }

private fun comLigacaoFeita(teste: (Bancada, File) -> Unit) {
    val usuario = Files.createTempDirectory("barberflow-usuario-").toFile()
    try {
        Bancada(comExemplo = false).use { bancada ->
            semearELigar(bancada)
            teste(bancada, File(usuario, "copia.json"))
        }
    } finally {
        usuario.deleteRecursively()
    }
}

private fun conferirComoNoCelular(arquivo: File) {
    val conversas = JsonParser.parseString(arquivo.readText()).asJsonObject
        .getAsJsonObject("tables").getAsJsonArray("messaging_bindings").map { it.asJsonObject }
    assertEquals(listOf(DO_CELULAR), conversas.map { it.get("conversationId").asString })
    assertEquals("antiga", conversas.single().get("clientId").asString)
    assertFalse(arquivo.readText().contains("trocada:"), "a cópia levada ao celular não leva a marca")
    Bancada(comExemplo = false).use { celular ->
        runBlocking { LocalDataTransfer(celular.db, context = celular.context).restoreJson(arquivo.readText(), celular.context) }
        assertEquals(listOf<Pair<String, String?>>(DO_CELULAR to "antiga"), conversasDe(celular))
        assertEquals(listOf("antiga"), donosDosHorarios(celular))
    }
}

class LigarClienteNaCopiaTest {
    @get:Rule val prazo: Timeout = Timeout.seconds(180)

    @Test
    fun `a cópia devolve a conversa do celular ao cliente, sem a marca, e o banco em uso não muda`() = comLigacaoFeita { bancada, arquivo ->
        val tabelas = listOf("clients", "messaging_bindings", "appointments", "inbound_events")
        val antes = retrato(bancada.db, tabelas)

        val feita = runBlocking { copiaDeSeguranca(bancada).fazerCopia(arquivo) }

        assertTrue(feita.deuCerto, feita.mensagem)
        assertEquals(antes, retrato(bancada.db, tabelas))
        conferirComoNoCelular(arquivo)
    }

    @Test
    fun `a cópia do dia também sai pronta para o celular`() = comLigacaoFeita { bancada, _ ->
        val doDia = runBlocking { copiaDeSeguranca(bancada).copiaDoDia() }!!
        conferirComoNoCelular(doDia)
    }

    @Test
    fun `restaurar no computador não deixa duas conversas, e a cópia de antes devolve a ligação`() = comLigacaoFeita { bancada, arquivo ->
        val copia = copiaDeSeguranca(bancada)
        assertTrue(runBlocking { copia.fazerCopia(arquivo) }.deuCerto)

        val voltou = runBlocking { copia.restaurar(arquivo) }

        assertTrue(voltou.deuCerto, voltou.mensagem)
        assertEquals(listOf<Pair<String, String?>>(DO_CELULAR to "antiga"), conversasDe(bancada))
        assertEquals(listOf("antiga"), donosDosHorarios(bancada))

        // A cópia guardada antes de restaurar é o retrato deste computador: com a ligação e com a marca.
        val desfeito = runBlocking { copia.restaurar(requireNotNull(voltou.copiaDeAntes)) }

        assertTrue(desfeito.deuCerto, desfeito.mensagem)
        assertEquals(listOf<Pair<String, String?>>(AQUI to "antiga"), conversasDe(bancada))
        assertEquals(1, marcasDe(bancada).size)
    }
}
