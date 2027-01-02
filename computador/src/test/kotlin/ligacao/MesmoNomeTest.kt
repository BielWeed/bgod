package ligacao

import android.content.Context
import com.barberflow.app.contatos.OrigemCliente
import com.barberflow.app.contatos.encodeOrigem
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.MessagingBindingEntity
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout

/** O cadastro que o robô cria para quem escreve no computador: sem telefone. */
private fun novo(id: String, nome: String, confirmado: Boolean = false) =
    ClientEntity(id, nome, "", source = "whatsapp", nameConfirmed = confirmado)

private fun cadastrado(id: String, nome: String) = ClientEntity(id, nome, "34999990000")

/** Conversa que nasceu no computador: o identificador sai do nome do aviso. */
private fun daqui(nome: String, cliente: String?, bloqueada: Boolean = false) = MessagingBindingEntity(
    conversationId = identidadeDoAviso(nome),
    displayLabel = nome,
    clientId = cliente,
    paused = bloqueada,
    lastSeenAt = 1_000,
    blocked = bloqueada,
)

/** Conversa que veio na cópia do celular: o identificador é o de lá. */
private fun doOutroAparelho(n: Int, nome: String, cliente: String?) = MessagingBindingEntity(
    conversationId = "wa:" + "%064x".format(n),
    displayLabel = nome,
    clientId = cliente,
    paused = false,
    lastSeenAt = 1_000,
)

private const val NOME = "Maria Silva"

/** Quando o computador avisa que um contato novo pode ser um cliente já cadastrado. */
class MesmoNomeTest {
    @get:Rule val pasta = TemporaryFolder()
    @get:Rule val limite: Timeout = Timeout.seconds(120)

    private val aviso = listOf(identidadeDoAviso(NOME))

    /** O caso que motivou: o cliente veio do celular (com a conversa de lá) e escreveu no computador. */
    private fun oCaso(
        antigo: ClientEntity = cadastrado("antigo", NOME),
        doContato: ClientEntity = novo("novo", NOME),
    ) = contatosComNomeDeCliente(
        listOf(antigo, doContato),
        listOf(doOutroAparelho(1, antigo.name, antigo.id), daqui(NOME, doContato.id)),
    )

    @Test fun `um unico cadastrado com o mesmo nome e sobrenome gera o aviso`() {
        assertEquals(aviso, oCaso())
    }

    @Test fun `maiuscula, acento e espaco nao separam o mesmo nome`() {
        assertEquals(aviso, oCaso(antigo = cadastrado("antigo", "  MARÍA \u00A0 sílva ")))
    }

    @Test fun `o cliente do celular cadastrado pelo proprio robo de la tambem conta`() {
        assertEquals(aviso, oCaso(antigo = ClientEntity("antigo", NOME, "", source = "whatsapp")))
    }

    @Test fun `o aviso continua depois que a pessoa diz o nome ao robo`() {
        assertEquals(aviso, oCaso(doContato = novo("novo", "Maria", confirmado = true)))
    }

    @Test fun `o nome do WhatsApp de um contato trazido tambem vale`() {
        val origem = encodeOrigem(OrigemCliente.Contatos(nomeNoWhatsApp = NOME))
        assertEquals(aviso, oCaso(antigo = ClientEntity("antigo", "Dona Maria da feira", "34999990000", source = origem)))
    }

    @Test fun `dois cadastrados com o mesmo nome nao geram aviso`() {
        val clientes = listOf(cadastrado("a", NOME), cadastrado("b", "maria silva"), novo("novo", NOME))
        assertEquals(emptyList<String>(), contatosComNomeDeCliente(clientes, listOf(daqui(NOME, "novo"))))
    }

    @Test fun `sobrenome diferente nao gera aviso`() {
        assertEquals(emptyList<String>(), oCaso(antigo = cadastrado("antigo", "Maria Souza")))
        // Controle: a mesma montagem com o nome certo avisa.
        assertEquals(aviso, oCaso())
    }

    @Test fun `uma palavra so, nome tecnico, telefone ou fora dos contatos nao geram aviso`() {
        for (nome in listOf("Maria", "Maria 💈", "wa:abc def", "+55 34 99999-0000", "~Maria Silva", "Conversa")) {
            val clientes = listOf(cadastrado("antigo", nome), novo("novo", nome))
            assertEquals(nome, emptyList<String>(), contatosComNomeDeCliente(clientes, listOf(daqui(nome, "novo"))))
        }
        assertEquals(aviso, oCaso())
    }

    @Test fun `resolvido, recusado na tela Clientes ou sem cadastro novo nao avisa`() {
        val antigo = cadastrado("antigo", NOME)
        val clientes = listOf(antigo, novo("novo", NOME))
        fun quem(conversa: MessagingBindingEntity, lista: List<ClientEntity> = clientes) =
            contatosComNomeDeCliente(lista, listOf(conversa))
        // "É um cliente que já tenho": a conversa passou para o cadastro antigo.
        assertEquals(emptyList<String>(), quem(daqui(NOME, "antigo")))
        // "Separar" e "Bloquear".
        assertEquals(emptyList<String>(), quem(daqui(NOME, null)))
        assertEquals(emptyList<String>(), quem(daqui(NOME, "novo", bloqueada = true)))
        // O dono completou o cadastro novo com o telefone: é um cliente dele.
        assertEquals(emptyList<String>(), quem(daqui(NOME, "novo"), listOf(antigo, novo("novo", NOME).copy(phone = "34988887777"))))
        assertEquals(aviso, quem(daqui(NOME, "novo")))
    }

    @Test fun `quem veio do celular nao e contato novo`() {
        // Cadastro do robô do celular, com a conversa de lá: não é um contato novo, mesmo havendo um homônimo cadastrado.
        val clientes = listOf(cadastrado("antigo", NOME), novo("novo", NOME))
        val conversas = listOf(doOutroAparelho(1, NOME, "novo"), daqui(NOME, "novo"))
        assertEquals(emptyList<String>(), contatosComNomeDeCliente(clientes, conversas))
    }

    @Test fun `cadastrado que ja tem outra conversa deste computador nao gera aviso`() {
        val clientes = listOf(cadastrado("antigo", NOME), novo("novo", NOME))
        val conversas = listOf(daqui("Maria do salão", "antigo"), daqui(NOME, "novo"))
        assertEquals(emptyList<String>(), contatosComNomeDeCliente(clientes, conversas))
    }

    @Test fun `cadastrado que a lista de escolha nao oferece nao gera aviso`() {
        // Provisório do celular que nunca disse o nome: "É um cliente que já tenho" não o mostra.
        assertEquals(emptyList<String>(), oCaso(antigo = novo("antigo", NOME)))
    }

    @Test fun `o nome trocado depois muda o aviso junto`() {
        assertEquals(emptyList<String>(), oCaso(antigo = cadastrado("antigo", "Maria Aparecida")))
        assertEquals(aviso, oCaso(antigo = cadastrado("antigo", NOME)))
    }

    private suspend fun gravar(db: AppDatabase, nome: String, sufixo: String) {
        db.dao().saveClient(cadastrado("antigo$sufixo", nome))
        db.dao().saveClient(novo("novo$sufixo", nome))
        db.dao().saveMessagingBinding(daqui(nome, "novo$sufixo"))
    }

    private suspend fun AvisoDeMesmoNome.esperar(condicao: (List<String>) -> Boolean) = withTimeout(10_000) { pendentes.first { condicao(it) } }

    @Test fun `Ja conferi tira so aquela conversa e continua tirado ao reabrir o programa`() {
        val dados = pasta.newFolder("dados")
        val db = AppDatabase.open(File(dados, "barber-flow.db"))
        try {
            runBlocking {
                var contexto = Context(dados)
                gravar(db, NOME, "1")
                val primeiro = AvisoDeMesmoNome(db, contexto)
                assertEquals(aviso, primeiro.esperar { it.isNotEmpty() })
                assertTrue(primeiro.dispensar(aviso))
                assertEquals(emptyList<String>(), primeiro.esperar { it.isEmpty() })
                contexto.close()

                contexto = Context(dados)
                val reaberto = AvisoDeMesmoNome(db, contexto)
                assertEquals(emptyList<String>(), reaberto.pendentes.first())
                // Outra pessoa nova continua sendo avisada.
                gravar(db, "Joana Prado", "2")
                assertEquals(listOf(identidadeDoAviso("Joana Prado")), reaberto.esperar { it.isNotEmpty() })
                contexto.close()
            }
        } finally {
            db.close()
        }
    }
}
