package ligacao

import android.content.Context
import com.barberflow.app.contatos.contactNameKey
import com.barberflow.app.contatos.gravarMarcaComHora
import com.barberflow.app.contatos.marcadoEventKey
import com.barberflow.app.contatos.preBlockId
import com.barberflow.app.contatos.soltaEventKey
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ConversationSessionEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.data.WorkingHoursEntity
import com.barberflow.app.messaging.ConversationBindings
import com.barberflow.app.messaging.MessagingSettings
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout

/** Um identificador como o que o celular grava: não sai do nome que o computador vê. */
private fun doCelular(n: Int) = "wa:" + "%064x".format(n)

private fun conversa(id: String, rotulo: String, bloqueada: Boolean = false, pausada: Boolean = bloqueada, pausadaEm: Long = 0, vista: Long = 1_000) =
    MessagingBindingEntity(
        conversationId = id,
        displayLabel = rotulo,
        clientId = null,
        paused = pausada,
        lastSeenAt = vista,
        blocked = bloqueada,
        pausedAt = pausadaEm,
    )

/** Bloqueio e "com você" que vieram de outro aparelho, com o identificador de lá. */
class SeguradaPeloNomeTest {
    @get:Rule val pasta = TemporaryFolder()
    @get:Rule val limite: Timeout = Timeout.seconds(120)

    private fun comBanco(teste: suspend (AppDatabase) -> Unit) {
        val db = AppDatabase.open(File(pasta.newFolder(), "barber-flow.db"))
        try {
            runBlocking { teste(db) }
        } finally {
            db.close()
        }
    }

    private suspend fun segurada(db: AppDatabase, nome: String) = seguradaPorOutroIdentificador(db, nome, agora = 10_000_000L)

    @Test fun `bloqueada no celular continua segurada pelo nome`() = comBanco { db ->
        db.dao().saveMessagingBinding(conversa(doCelular(1), "Maria Silva", bloqueada = true))
        assertTrue(segurada(db, "Maria Silva"))
        assertTrue("maiúsculas e marca invisível", segurada(db, "maria silva\u200E"))
        assertFalse(segurada(db, "Maria Souza"))
    }

    @Test fun `número sem nome e apelido com til também seguram`() = comBanco { db ->
        db.dao().saveMessagingBinding(conversa(doCelular(1), "+55 34 99999-0000", bloqueada = true))
        db.dao().saveMessagingBinding(conversa(doCelular(2), "~Zé", bloqueada = true))
        assertTrue(segurada(db, "+55 (34) 99999-0000"))
        assertTrue(segurada(db, "34 9999-90000"))
        assertFalse(segurada(db, "+55 34 99999-1111"))
        assertTrue(segurada(db, "Zé"))
    }

    @Test fun `aviso sem nome não é respondido quando há alguém segurado`() = comBanco { db ->
        assertFalse(segurada(db, " "))
        db.dao().saveMessagingBinding(conversa(doCelular(1), "Maria Silva", bloqueada = true))
        assertTrue(segurada(db, " "))
        assertTrue(segurada(db, "\u200E"))
    }

    @Test fun `conversa com o dono segura, e a pausa de uma hora vence`() = comBanco { db ->
        db.dao().saveMessagingBinding(conversa(doCelular(1), "Ana", pausada = true))
        db.dao().saveMessagingBinding(conversa(doCelular(2), "Bia", pausada = true, pausadaEm = 10_000_000L - 60_000))
        db.dao().saveMessagingBinding(conversa(doCelular(3), "Caio", pausada = true, pausadaEm = 10_000_000L - 2 * 3_600_000))
        db.dao().saveMessagingBinding(conversa(doCelular(4), "Duda"))
        assertTrue(segurada(db, "Ana"))
        assertTrue(segurada(db, "Bia"))
        assertFalse(segurada(db, "Caio"))
        assertFalse(segurada(db, "Duda"))
    }

    @Test fun `pedido de barbeiro sem resposta, pausado por limite, nao vence em uma hora`() = comBanco { db ->
        val haDuasHoras = 10_000_000L - 2 * 3_600_000
        db.dao().saveMessagingBinding(conversa(doCelular(1), "Eli", pausada = true, pausadaEm = haDuasHoras).copy(invalidStreak = 3))
        db.dao().saveConversation(
            ConversationSessionEntity(doCelular(1), "eli", "HUMAN", null, null, null, null, false, 0, "chave"),
        )
        assertTrue(segurada(db, "Eli"))
    }

    @Test fun `a conversa daqui e o bloqueio antes de escrever ficam com o motor`() = comBanco { db ->
        db.dao().saveMessagingBinding(conversa(identidadeDoAviso("Edu"), "Edu", bloqueada = true))
        db.dao().saveMessagingBinding(conversa(doCelular(1), "Fabi", bloqueada = true, vista = 0))
        assertFalse(segurada(db, "Edu"))
        assertFalse(segurada(db, "Fabi"))
    }

    @Test fun `o desbloqueio de só uma das duas bloqueadas é reconhecido, dos dois lados`() = comBanco { db ->
        val daqui = identidadeDoAviso("Maria Silva")
        val bindings = ConversationBindings(db)
        db.dao().saveMessagingBinding(conversa(doCelular(1), "Maria Silva", bloqueada = true))
        db.dao().saveMessagingBinding(conversa(daqui, "Maria Silva", bloqueada = true))
        assertNull("nenhuma foi solta", desbloqueioPelaMetade(db, "Maria Silva"))

        assertTrue(bindings.unblock(daqui))
        val primeira = desbloqueioPelaMetade(db, "Maria Silva")
        assertNotNull("solta a daqui, a do celular segue bloqueada", primeira)

        assertTrue(bindings.block(daqui))
        assertTrue(bindings.unblock(daqui))
        assertNotEquals("outro desbloqueio, outro aviso", primeira, desbloqueioPelaMetade(db, "Maria Silva"))

        assertTrue(bindings.unblock(doCelular(1)))
        assertNull("soltas as duas", desbloqueioPelaMetade(db, "Maria Silva"))

        db.dao().saveMessagingBinding(conversa(doCelular(2), "Bia Souza", bloqueada = true))
        db.dao().saveMessagingBinding(conversa(identidadeDoAviso("Bia Souza"), "Bia Souza", bloqueada = true))
        assertTrue(bindings.unblock(doCelular(2)))
        assertNotNull("solta só a do celular, a daqui segue bloqueada", desbloqueioPelaMetade(db, "Bia Souza"))
    }

    @Test fun `bloqueio feito de propósito depois do desbloqueio não pede para desfazer`() = comBanco { db ->
        val daqui = identidadeDoAviso("João Silva")
        val bindings = ConversationBindings(db)
        db.dao().saveMessagingBinding(conversa(doCelular(1), "João Silva", bloqueada = true))
        assertTrue(bindings.unblock(doCelular(1)))
        db.dao().saveMessagingBinding(conversa(daqui, "João Silva"))
        assertTrue(bindings.block(daqui))
        val bloqueio = requireNotNull(db.dao().inboundEventAt(marcadoEventKey(daqui)))
        val solta = requireNotNull(db.dao().inboundEventAt(soltaEventKey(doCelular(1))))
        assertTrue("o gatilho grava a hora depois da do desbloqueio", bloqueio > solta)
        assertNull(desbloqueioPelaMetade(db, "João Silva"))
    }

    @Test fun `o bloqueio daqui que voltou numa cópia guarda a hora no marcador do nome`() = comBanco { db ->
        val marca = marcadoEventKey(preBlockId("pc-nome:" + contactNameKey("Rui Prado")))
        db.dao().saveMessagingBinding(conversa(doCelular(1), "Rui Prado", bloqueada = true))
        assertTrue(ConversationBindings(db).unblock(doCelular(1), now = 1_000))
        // Restaurar INSERE a conversa (sem gatilho, sem `marcado:` dela): a hora do bloqueio fica no marcador.
        db.dao().saveMessagingBinding(conversa(identidadeDoAviso("Rui Prado"), "Rui Prado", bloqueada = true))
        gravarMarcaComHora(db.dao(), marca, 2_000)
        assertNull("bloqueada depois do desbloqueio", desbloqueioPelaMetade(db, "Rui Prado"))
        gravarMarcaComHora(db.dao(), marca, 500)
        assertNotNull("bloqueada antes do desbloqueio", desbloqueioPelaMetade(db, "Rui Prado"))
    }

    @Test fun `homônimo nunca desbloqueado, marcador e outro nome não contam`() = comBanco { db ->
        db.dao().saveMessagingBinding(conversa(doCelular(1), "Maria Silva", bloqueada = true))
        db.dao().saveMessagingBinding(conversa(doCelular(2), "Maria Silva"))
        assertNull("ninguém foi desbloqueado", desbloqueioPelaMetade(db, "Maria Silva"))

        db.dao().saveMessagingBinding(conversa(doCelular(3), "Bia", bloqueada = true))
        assertTrue(ConversationBindings(db).unblock(doCelular(3)))
        db.dao().saveMessagingBinding(conversa(doCelular(4), "Bia", bloqueada = true, vista = 0))
        assertNull("bloqueio antes de escrever não é conversa", desbloqueioPelaMetade(db, "Bia"))
        assertNull(desbloqueioPelaMetade(db, "Outra Pessoa"))
    }

    @Test fun `o robô não responde quem foi bloqueado no celular`() {
        val dados = pasta.newFolder("dados")
        val contexto = Context(dados)
        val ajustes = MessagingSettings(contexto)
        ajustes.operationalEnabled = true
        ajustes.paused = false
        val db = AppDatabase.open(File(dados, "barber-flow.db"))
        val escopo = CoroutineScope(Dispatchers.Default)
        val servidor = ServidorDaPonte()
        runBlocking {
            db.dao().saveSettings(BotSettingsEntity(paused = true, timezone = "America/Sao_Paulo"))
            db.dao().saveService(ServiceEntity("corte", "Corte", 30, 3500))
            db.dao().saveProfessional(ProfessionalEntity("joao", "João"))
            for (dia in 1..7) db.dao().saveWorkingHours(WorkingHoursEntity("dia$dia", "joao", dia, 0, 24 * 60 - 1))
            db.dao().saveMessagingBinding(conversa(doCelular(1), "Maria Silva", bloqueada = true))
        }
        val robo = escopo.async {
            Robo(
                db, ajustes, contexto.getSharedPreferences("ligacao", 0), servidor.comando() + "Teste", { },
                Tempos(juntarMs = 200, aparecerMs = 20_000, resultadoMs = 20_000, reiniciosMs = listOf(50), folgaDoApertoMs = 0),
            ).rodar()
        }
        try {
            val ponte = servidor.aceitar()
            ponte.manda("t" to "pronto", "app" to "Teste")
            fun escreve(id: Int, de: String) {
                ponte.manda(
                    "t" to "msg", "id" to id, "win" to 100L + id, "quando" to System.currentTimeMillis(), "de" to de, "texto" to "oi",
                    "antiga" to false,
                )
                ponte.manda("t" to "apareceu", "id" to id)
            }
            escreve(1, "Maria Silva")
            assertEquals("ignorar", ponte.espera(1, "resp", "ignorar").getString("t"))
            // O controle: o robô está de pé e responde quem não está bloqueado.
            escreve(2, "Outra Pessoa")
            assertEquals("resp", ponte.espera(2, "resp", "ignorar").getString("t"))
            runBlocking { assertNull("nem entrou no motor", db.dao().messagingBinding(identidadeDoAviso("Maria Silva"))) }
        } finally {
            runBlocking { robo.cancelAndJoin() }
            escopo.cancel()
            servidor.close()
            db.close()
            contexto.close()
        }
    }
}
