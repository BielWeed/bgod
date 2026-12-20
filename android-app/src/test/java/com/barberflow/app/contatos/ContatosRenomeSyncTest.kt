package com.barberflow.app.contatos

import android.Manifest
import android.app.Application
import android.content.Context
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.clientesconversas.ClientesAcoes
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ConversationSessionEntity
import com.barberflow.app.data.MessagingBindingEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Aprender o nome novo do contato ao abrir Clientes. Elenco inventado do desenho (mudancas.md): nada aqui é gente de
 * verdade. Os contatos vêm de uma fonte de mentira (só o que o teste mandou) e o banco é o Room de verdade, em memória.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ContatosRenomeSyncTest {
    private lateinit var db: AppDatabase
    private lateinit var acoes: ClientesAcoes

    @Before fun setUp() {
        ContatosProviderFalso.zerar()
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java).build()
        acoes = ClientesAcoes(db)
    }

    @After fun tearDown() = db.close()

    private val dao get() = db.dao()
    private val clientes get() = db.clientesDao()

    /** Fonte de mentira: devolve a leitura combinada e conta quantas vezes foi chamada. */
    private class FonteFalsa(var leitura: LeituraContatos) : ContatosFonte {
        var chamadas = 0
        override suspend fun ler(): LeituraContatos {
            chamadas++
            return leitura
        }
    }

    private fun lidos(vararg contatos: ContatoCelular, truncado: Boolean = false) = LeituraContatos.Lidos(contatos.toList(), truncado)

    private fun contato(chave: String, nome: String, vararg numeros: String) =
        ContatoCelular(chave.hashCode().toLong(), chave, nome, numeros.map { NumeroContato(it, null, Phone.TYPE_MOBILE, null) })

    private fun sincronizar(leitura: LeituraContatos, temPermissao: Boolean = true): ResultadoRenomeSync = runBlocking {
        ContatosRenomeSync(db, FonteFalsa(leitura), { temPermissao }).sincronizar()
    }

    private fun trazido(id: String, nome: String, telefone: String, nomeNoWhatsApp: String?, apelido: String? = null) =
        ClientEntity(id, nome, telefone, encodeOrigem(OrigemCliente.Contatos(nomeNoWhatsApp, apelido)))

    private fun origemDe(clientId: String): OrigemCliente.Contatos =
        decodeOrigem(runBlocking { dao.client(clientId) }!!.source) as OrigemCliente.Contatos

    private fun marcador(id: String, rotulo: String, clientId: String? = null) = MessagingBindingEntity(
        conversationId = id, displayLabel = rotulo, clientId = clientId, paused = true, lastSeenAt = 0L, blocked = true, pausedAt = 0L,
    )

    private fun conversa(id: String, rotulo: String, clientId: String?, bloqueada: Boolean = false) = MessagingBindingEntity(
        conversationId = id, displayLabel = rotulo, clientId = clientId, paused = false, lastSeenAt = 5_000L, blocked = bloqueada,
    )

    private fun concluido(resultado: ResultadoRenomeSync) = resultado as ResultadoRenomeSync.Concluido

    private fun todasAsLinhas(): Pair<List<ClientEntity>, List<MessagingBindingEntity>> = runBlocking {
        val bindings = clientes.contactPreBlocks() + listOf("wa:conversa-real", "wa:" + "9".repeat(64)).mapNotNull { dao.messagingBinding(it) }
        val ids = listOf("c-carlos", "c-diego", "c-gustavo", "c-paulo", "c-mae", "c-rafael", "c-manual", "c-robo", "c-escreveu")
        ids.mapNotNull { dao.client(it) } to bindings.distinctBy { it.conversationId }.sortedBy { it.conversationId }
    }

    // ------------------------------------------------------------------ o caso feliz

    @Test
    fun `renamed contact updates pending name and keeps old as alias`() = runBlocking {
        dao.saveClient(trazido("c-carlos", "Carlos", "(34) 99877-1203", nomeNoWhatsApp = "Carlos Mendes"))

        val r = concluido(sincronizar(lidos(contato("k-carlos", "Carlos Mendes Filho", "+55 34 99877-1203"))))

        assertEquals(1, r.clientesAtualizados)
        assertEquals(0, r.marcadoresAtualizados)
        val origem = origemDe("c-carlos")
        assertEquals("Carlos Mendes Filho", origem.nomeNoWhatsApp)
        assertEquals("Carlos Mendes", origem.apelido)
        // O nome e o telefone que o dono vê no cliente não mudam: só o que o robô aprende.
        val carlos = requireNotNull(dao.client("c-carlos"))
        assertEquals("Carlos", carlos.name)
        assertEquals("(34) 99877-1203", carlos.phone)
    }

    @Test
    fun `renamed blocked contact keeps blocking under new name`() = runBlocking {
        dao.saveClient(trazido("c-diego", "Diego", "(34) 99811-2020", nomeNoWhatsApp = "Diego Costa"))
        assertTrue(acoes.preBloquearCliente("c-diego", "Diego Costa"))
        val idDoMarcador = preBlockId("cliente:c-diego")

        val r = concluido(sincronizar(lidos(contato("k-diego", "Diego Costa Jr", "(34) 99811-2020"))))

        assertEquals(1, r.marcadoresAtualizados)
        val marcador = requireNotNull(dao.messagingBinding(idDoMarcador))
        assertEquals("Diego Costa Jr", marcador.displayLabel)
        assertTrue(marcador.blocked)
        assertEquals(0L, marcador.lastSeenAt)
        assertTrue(isContactPreBlock(marcador))
        assertEquals("c-diego", marcador.clientId)
        // O robô acha o bloqueio pelo nome que o WhatsApp mostra agora (a mesma chave que ele usa).
        assertEquals(contactNameKey("Diego Costa Jr"), contactNameKey(marcador.displayLabel))
        // E a lista de contatos continua mostrando "bloqueado" para este contato.
        val reconhecido = reconhecerContatos(
            listOf(contato("k-diego", "Diego Costa Jr", "(34) 99811-2020")),
            listOf(requireNotNull(dao.client("c-diego"))),
            listOf(marcador),
        ).single()
        assertEquals(idDoMarcador, reconhecido.marcadorId)
        // O cliente também aprendeu o nome novo e guardou o antigo como apelido.
        assertEquals("Diego Costa Jr", origemDe("c-diego").nomeNoWhatsApp)
        assertEquals("Diego Costa", origemDe("c-diego").apelido)
    }

    @Test
    fun `blocked contact without client is found by its lookup key and keeps its id`() = runBlocking {
        val id = preBlockId("k-gelo")
        dao.saveMessagingBinding(marcador(id, "Distribuidora Gelo"))

        val r = concluido(sincronizar(lidos(contato("k-gelo", "Gelo Distribuidora", "(34) 3232-1100"))))

        assertEquals(1, r.marcadoresAtualizados)
        val marcador = requireNotNull(dao.messagingBinding(id))
        assertEquals("Gelo Distribuidora", marcador.displayLabel)
        assertNull(marcador.clientId)
        assertTrue(isContactPreBlock(marcador))
        assertEquals(1, clientes.contactPreBlocks().size)
    }

    @Test
    fun `marker seeded by an old lookup key is recreated under the new key and stays the only one`() = runBlocking {
        dao.saveClient(trazido("c-rafael", "Rafael", "(34) 99444-5566", nomeNoWhatsApp = "Rafael Antigo"))
        val idAntigo = preBlockId("k-velha")
        dao.saveMessagingBinding(marcador(idAntigo, "Rafael Antigo", "c-rafael"))

        sincronizar(lidos(contato("k-nova", "Rafael Novo", "(34) 99444-5566")))

        assertNull(dao.messagingBinding(idAntigo))
        val novo = requireNotNull(dao.messagingBinding(preBlockId("k-nova")))
        assertEquals("Rafael Novo", novo.displayLabel)
        assertEquals("c-rafael", novo.clientId)
        assertTrue(isContactPreBlock(novo))
        assertEquals(listOf(preBlockId("k-nova")), clientes.contactPreBlocks().map { it.conversationId })
    }

    // ------------------------------------------------------------------ permissão

    @Test
    fun `without permission does nothing`() = runBlocking {
        dao.saveClient(trazido("c-carlos", "Carlos", "(34) 99877-1203", nomeNoWhatsApp = "Carlos Mendes"))
        dao.saveMessagingBinding(marcador(preBlockId("k-gelo"), "Distribuidora Gelo"))
        val antes = todasAsLinhas()
        val fonte = FonteFalsa(lidos(contato("k-carlos", "Carlos Novo", "+55 34 99877-1203"), contato("k-gelo", "Gelo Novo", "(34) 3232-1100")))

        // O celular não deu a permissão: nem lê os contatos.
        val semPermissao = ContatosRenomeSync(db, fonte, { false }).sincronizar()
        assertEquals(ResultadoRenomeSync.SemPermissao, semPermissao)
        assertEquals(0, fonte.chamadas)
        assertEquals(antes, todasAsLinhas())

        // O celular negou na hora de ler (permissão tirada no meio).
        fonte.leitura = LeituraContatos.SemPermissao
        assertEquals(ResultadoRenomeSync.SemPermissao, ContatosRenomeSync(db, fonte, { true }).sincronizar())
        assertEquals(antes, todasAsLinhas())

        // Os contatos não responderam.
        fonte.leitura = LeituraContatos.Falhou
        assertEquals(ResultadoRenomeSync.Falhou, ContatosRenomeSync(db, fonte, { true }).sincronizar())
        assertEquals(antes, todasAsLinhas())
    }

    @Test
    fun `nothing to learn does not even read the contacts`() = runBlocking {
        // Cliente cadastrado à mão, cliente que já escreveu e cliente sem nome pendente: não há nome a aprender.
        dao.saveClient(ClientEntity("c-manual", "Marcos Silva", "(34) 99555-1010", null))
        dao.saveClient(ClientEntity("c-escreveu", "Gustavo Reis", "(34) 99321-4455", encodeOrigem(OrigemCliente.Contatos())))
        dao.saveClient(trazido("c-paulo", "Paulo", "", nomeNoWhatsApp = "Paulo Freitas"))
        val fonte = FonteFalsa(lidos(contato("k-1", "Outro Nome", "(34) 99555-1010")))

        assertEquals(ResultadoRenomeSync.Concluido(0, 0), ContatosRenomeSync(db, fonte, { true }).sincronizar())
        assertEquals(0, fonte.chamadas)

        // Basta um marcador de bloqueio para valer a leitura.
        dao.saveMessagingBinding(marcador(preBlockId("k-gelo"), "Distribuidora Gelo"))
        ContatosRenomeSync(db, fonte, { true }).sincronizar()
        assertEquals(1, fonte.chamadas)
    }

    @Test
    fun `entry point checks the real permission and never asks for it`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Robolectric.setupContentProvider(ContatosProviderFalso::class.java, ContactsContract.AUTHORITY)
        ContatosProviderFalso.linhas = listOf(
            mapOf(
                Phone.CONTACT_ID to 1L, Phone.LOOKUP_KEY to "k-carlos", Phone.DISPLAY_NAME_PRIMARY to "Carlos Mendes Filho",
                Phone.NUMBER to "(34) 99877-1203", Phone.NORMALIZED_NUMBER to "+5534998771203", Phone.TYPE to Phone.TYPE_MOBILE, Phone.LABEL to null,
            ),
        )
        dao.saveClient(trazido("c-carlos", "Carlos", "(34) 99877-1203", nomeNoWhatsApp = "Carlos Mendes"))

        // Sem a permissão: nenhuma consulta aos contatos e nada muda.
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)
        assertEquals(ResultadoRenomeSync.SemPermissao, sincronizarNomesDosContatos(app, db))
        assertEquals(0, ContatosProviderFalso.consultas.size)
        assertEquals("Carlos Mendes", origemDe("c-carlos").nomeNoWhatsApp)

        // Com a permissão (que o dono já deu antes, em outra tela): uma consulta só de leitura, fora da thread principal.
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        val r = concluido(sincronizarNomesDosContatos(app, db))
        assertEquals(1, r.clientesAtualizados)
        assertEquals("Carlos Mendes Filho", origemDe("c-carlos").nomeNoWhatsApp)
        assertEquals(1, ContatosProviderFalso.consultas.size)
        assertFalse(ContatosProviderFalso.consultas.single().naThreadPrincipal)
        assertEquals(0, ContatosProviderFalso.escritas.get())
    }

    // ------------------------------------------------------------------ quem nunca é tocado

    @Test
    fun `client that already wrote is never touched`() = runBlocking {
        // Já escreveu: o nome pendente foi limpo (source = "contatos") ou o cliente tem conversa de verdade.
        dao.saveClient(ClientEntity("c-escreveu", "Gustavo Reis", "(34) 99321-4455", encodeOrigem(OrigemCliente.Contatos())))
        dao.saveClient(trazido("c-gustavo", "Gustavo", "(34) 99123-0000", nomeNoWhatsApp = "Gustavo Velho"))
        dao.saveMessagingBinding(conversa("wa:conversa-real", "Gustavo Velho", "c-gustavo"))
        val antes = todasAsLinhas()

        val r = concluido(
            sincronizar(
                lidos(
                    contato("k-gustavo", "Gustavo Novo", "(34) 99321-4455"),
                    contato("k-gustavo2", "Gustavo Outro", "(34) 99123-0000"),
                ),
            ),
        )

        assertEquals(0, r.clientesAtualizados)
        assertEquals(antes, todasAsLinhas())
        assertEquals(OrigemCliente.Contatos(), origemDe("c-escreveu"))
        assertEquals("Gustavo Velho", origemDe("c-gustavo").nomeNoWhatsApp)
    }

    @Test
    fun `manual and robot clients are never touched even when a renamed contact has their phone`() = runBlocking {
        dao.saveClient(ClientEntity("c-manual", "Marcos Silva", "(34) 99555-1010", null))
        dao.saveClient(ClientEntity("c-robo", "Renato Dias", "(34) 99555-2020", "whatsapp", nameConfirmed = false))
        val antes = todasAsLinhas()

        val r = concluido(sincronizar(lidos(contato("k-1", "Marcos Novo", "(34) 99555-1010"), contato("k-2", "Renato Novo", "(34) 99555-2020"))))

        assertEquals(0, r.clientesAtualizados)
        assertEquals(antes, todasAsLinhas())
        assertNull(dao.client("c-manual")!!.source)
        assertEquals("whatsapp", dao.client("c-robo")!!.source)
    }

    @Test
    fun `a real blocked conversation is never treated as a marker`() = runBlocking {
        // Bloqueada de verdade (lastSeenAt > 0) com o nome que o contato tinha: o robô a atualiza sozinho, a sincronização não mexe.
        dao.saveMessagingBinding(conversa("wa:conversa-real", "Distribuidora Gelo", null, bloqueada = true))
        val antes = todasAsLinhas()

        val r = concluido(sincronizar(lidos(contato("k-gelo", "Gelo Distribuidora", "(34) 3232-1100"))))

        assertEquals(0, r.marcadoresAtualizados)
        assertEquals(antes, todasAsLinhas())
        assertEquals("Distribuidora Gelo", dao.messagingBinding("wa:conversa-real")!!.displayLabel)
    }

    @Test
    fun `client with a marker but no conversation still learns the name`() = runBlocking {
        // O marcador também liga ao cliente (bindingsOfClientAll o conta), mas não é conversa: não impede aprender.
        dao.saveClient(trazido("c-diego", "Diego", "(34) 99811-2020", nomeNoWhatsApp = "Diego Costa"))
        dao.saveMessagingBinding(marcador(preBlockId("cliente:c-diego"), "Diego Costa", "c-diego"))

        val r = concluido(sincronizar(lidos(contato("k-diego", "Diego C. Costa", "(34) 99811-2020"))))

        assertEquals(1, r.clientesAtualizados)
        assertEquals("Diego C. Costa", origemDe("c-diego").nomeNoWhatsApp)
    }

    // ------------------------------------------------------------------ dúvida nunca renomeia

    @Test
    fun `two contacts with the client phone is a doubt and nothing changes`() = runBlocking {
        dao.saveClient(trazido("c-mae", "Mãe", "(34) 3232-1100", nomeNoWhatsApp = "Mãe"))
        dao.saveMessagingBinding(marcador(preBlockId("cliente:c-mae"), "Mãe", "c-mae"))
        val antes = todasAsLinhas()

        val r = concluido(sincronizar(lidos(contato("k-a", "Dona Lúcia", "(34) 3232-1100"), contato("k-b", "Seu Hélio", "+55 34 3232-1100"))))

        assertEquals(0, r.clientesAtualizados)
        assertEquals(0, r.marcadoresAtualizados)
        assertEquals(antes, todasAsLinhas())
    }

    @Test
    fun `the old name still in the contacts means nobody was renamed`() = runBlocking {
        // A Mãe continua nos contatos; o Pai tem o mesmo telefone fixo de casa. Não é renomeio: é outra pessoa.
        dao.saveClient(trazido("c-mae", "Mãe", "(34) 3232-1100", nomeNoWhatsApp = "Mãe"))
        dao.saveMessagingBinding(marcador(preBlockId("cliente:c-mae"), "Mãe", "c-mae"))
        val antes = todasAsLinhas()

        sincronizar(lidos(contato("k-mae", "Mãe", "(34) 99888-0000"), contato("k-pai", "Pai", "(34) 3232-1100")))

        assertEquals(antes, todasAsLinhas())
    }

    @Test
    fun `a number without area code never renames a client with area code`() = runBlocking {
        dao.saveClient(trazido("c-paulo", "Paulo", "(11) 99877-1203", nomeNoWhatsApp = "Paulo Freitas"))
        dao.saveMessagingBinding(marcador(preBlockId("cliente:c-paulo"), "Paulo Freitas", "c-paulo"))
        val antes = todasAsLinhas()

        // O contato guardou o número sem DDD: o app o acha parecido, mas trocar o nome de alguém por isso é arriscado demais.
        sincronizar(lidos(contato("k-outro", "Dona Maria", "99877-1203")))

        assertEquals(antes, todasAsLinhas())
    }

    @Test
    fun `a client phone without area code never finds a contact`() = runBlocking {
        dao.saveClient(trazido("c-paulo", "Paulo", "99877-1203", nomeNoWhatsApp = "Paulo Freitas"))
        val antes = todasAsLinhas()

        sincronizar(lidos(contato("k-paulo", "Paulo F.", "(34) 99877-1203")))

        assertEquals(antes, todasAsLinhas())
    }

    @Test
    fun `a marker whose label is not a name the client knows is left alone`() = runBlocking {
        // O marcador (de uma chave velha) está ligado ao Carlos, mas o rótulo dele não é nenhum nome que o Carlos conheça:
        // o telefone sozinho não basta para trocar o nome de um bloqueio. O cliente, esse sim, aprende o nome.
        dao.saveClient(trazido("c-carlos", "Carlos", "(34) 99877-1203", nomeNoWhatsApp = "Carlos Mendes"))
        val id = preBlockId("k-velha")
        dao.saveMessagingBinding(marcador(id, "Outro Nome", "c-carlos"))

        val r = concluido(sincronizar(lidos(contato("k-nova", "Carlos Novo", "(34) 99877-1203"))))

        assertEquals(1, r.clientesAtualizados)
        assertEquals(0, r.marcadoresAtualizados)
        assertEquals("Outro Nome", dao.messagingBinding(id)!!.displayLabel)
        assertEquals(listOf(id), clientes.contactPreBlocks().map { it.conversationId })
    }

    @Test
    fun `client without phone has no contact to find`() = runBlocking {
        dao.saveClient(trazido("c-paulo", "Paulo", "", nomeNoWhatsApp = "Paulo Freitas"))
        val antes = todasAsLinhas()

        sincronizar(lidos(contato("k-paulo", "Paulo F.", "(34) 99877-1203")))

        assertEquals(antes, todasAsLinhas())
    }

    @Test
    fun `a new name shared with another contact never becomes a pending name`() = runBlocking {
        // Nome repetido: nenhuma ligação automática (o robô perguntaria quem é, e o dono usa "É um cliente que já tenho").
        dao.saveClient(trazido("c-carlos", "Carlos", "(34) 99877-1203", nomeNoWhatsApp = "Carlos Mendes"))
        val antes = todasAsLinhas()

        sincronizar(lidos(contato("k-1", "Rafael", "(34) 99877-1203"), contato("k-2", "Rafael", "(34) 99000-0001")))

        assertEquals(antes, todasAsLinhas())
    }

    @Test
    fun `a new name that cannot identify anyone is not learned`() = runBlocking {
        dao.saveClient(trazido("c-carlos", "Carlos", "(34) 99877-1203", nomeNoWhatsApp = "Carlos Mendes"))
        dao.saveClient(trazido("c-diego", "Diego", "(34) 99811-2020", nomeNoWhatsApp = "Diego Costa"))
        dao.saveClient(trazido("c-paulo", "Paulo", "(34) 99444-5566", nomeNoWhatsApp = "Paulo Freitas"))
        dao.saveMessagingBinding(marcador(preBlockId("cliente:c-diego"), "Diego Costa", "c-diego"))
        val antes = todasAsLinhas()

        // O dono apagou o nome (o contato passa a se chamar pelo número), ou o nome começa com "~".
        sincronizar(
            lidos(
                contato("k-carlos", "+55 34 99877-1203", "(34) 99877-1203"),
                contato("k-diego", "(34) 99811-2020", "(34) 99811-2020"),
                contato("k-paulo", "~Paulo", "(34) 99444-5566"),
            ),
        )

        assertEquals(antes, todasAsLinhas())
    }

    @Test
    fun `a cut list never renames by phone because the old name may be in the part not read`() = runBlocking {
        dao.saveClient(trazido("c-carlos", "Carlos", "(34) 99877-1203", nomeNoWhatsApp = "Carlos Mendes"))
        dao.saveClient(trazido("c-diego", "Diego", "(34) 99811-2020", nomeNoWhatsApp = "Diego Costa"))
        dao.saveMessagingBinding(marcador(preBlockId("cliente:c-diego"), "Diego Costa", "c-diego"))
        dao.saveMessagingBinding(marcador(preBlockId("k-gelo"), "Distribuidora Gelo"))
        val antes = todasAsLinhas()

        val r = concluido(
            sincronizar(
                lidos(
                    contato("k-carlos", "Carlos Novo", "(34) 99877-1203"),
                    contato("k-diego", "Diego Novo", "(34) 99811-2020"),
                    contato("k-gelo", "Gelo Distribuidora", "(34) 3232-1100"),
                    truncado = true,
                ),
            ),
        )

        // Pelo telefone não: o contato antigo pode estar no pedaço que não foi lido. Pela chave do contato sim: é a mesma pessoa.
        assertEquals(0, r.clientesAtualizados)
        assertEquals(1, r.marcadoresAtualizados)
        assertEquals("Carlos Mendes", origemDe("c-carlos").nomeNoWhatsApp)
        assertEquals("Diego Costa", dao.messagingBinding(preBlockId("cliente:c-diego"))!!.displayLabel)
        assertEquals("Gelo Distribuidora", dao.messagingBinding(preBlockId("k-gelo"))!!.displayLabel)
        assertEquals(antes.first, todasAsLinhas().first)
    }

    @Test
    fun `a blocked contact renamed to a name another contact has stays blocked under the new name`() = runBlocking {
        // Aqui o lado seguro é bloquear: o mesmo nome visível de outra pessoa também cai (regra (d) do plano).
        val id = preBlockId("k-gelo")
        dao.saveMessagingBinding(marcador(id, "Distribuidora Gelo"))

        sincronizar(lidos(contato("k-gelo", "Rafael", "(34) 3232-1100"), contato("k-rafael", "Rafael", "(34) 99000-0001")))

        assertEquals("Rafael", dao.messagingBinding(id)!!.displayLabel)
        assertTrue(dao.messagingBinding(id)!!.blocked)
    }

    // ------------------------------------------------------------------ repetir, falhar no meio, nunca escrever

    @Test
    fun `running twice changes nothing the second time`() = runBlocking {
        dao.saveClient(trazido("c-carlos", "Carlos", "(34) 99877-1203", nomeNoWhatsApp = "Carlos Mendes"))
        dao.saveClient(trazido("c-diego", "Diego", "(34) 99811-2020", nomeNoWhatsApp = "Diego Costa"))
        dao.saveMessagingBinding(marcador(preBlockId("cliente:c-diego"), "Diego Costa", "c-diego"))
        val leitura = lidos(contato("k-carlos", "Carlos Novo", "(34) 99877-1203"), contato("k-diego", "Diego Novo", "(34) 99811-2020"))

        val primeira = concluido(sincronizar(leitura))
        val depoisDaPrimeira = todasAsLinhas()
        val segunda = concluido(sincronizar(leitura))

        assertEquals(2, primeira.clientesAtualizados)
        assertEquals(1, primeira.marcadoresAtualizados)
        assertEquals(0, segunda.clientesAtualizados)
        assertEquals(0, segunda.marcadoresAtualizados)
        assertEquals(depoisDaPrimeira, todasAsLinhas())
        // O apelido continua sendo o nome de antes da PRIMEIRA troca: repetir não o sobrescreve.
        assertEquals("Carlos Mendes", origemDe("c-carlos").apelido)
    }

    @Test
    fun `a write that fails in the middle leaves nothing half done`() = runBlocking {
        dao.saveClient(trazido("c-carlos", "Carlos", "(34) 99877-1203", nomeNoWhatsApp = "Carlos Mendes"))
        dao.saveClient(trazido("c-diego", "Diego", "(34) 99811-2020", nomeNoWhatsApp = "Diego Costa"))
        dao.saveMessagingBinding(marcador(preBlockId("cliente:c-diego"), "Diego Costa", "c-diego"))
        // O banco recusa a gravação do marcador (a última da sincronização): o cliente já atualizado tem de voltar atrás.
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER recusa_marcador BEFORE UPDATE ON messaging_bindings WHEN NEW.displayLabel = 'Diego Novo' " +
                "BEGIN SELECT RAISE(ABORT, 'falha de teste'); END",
        )
        val antes = todasAsLinhas()

        val r = sincronizar(lidos(contato("k-carlos", "Carlos Novo", "(34) 99877-1203"), contato("k-diego", "Diego Novo", "(34) 99811-2020")))

        assertEquals(ResultadoRenomeSync.Falhou, r)
        assertEquals(antes, todasAsLinhas())
        assertEquals("Carlos Mendes", origemDe("c-carlos").nomeNoWhatsApp)
        assertEquals("Diego Costa", origemDe("c-diego").nomeNoWhatsApp)
    }

    @Test
    fun `sync never touches the sessions and never changes name or phone of anyone`() = runBlocking {
        dao.saveClient(trazido("c-carlos", "Carlos", "(34) 99877-1203", nomeNoWhatsApp = "Carlos Mendes"))
        dao.saveClient(ClientEntity("c-manual", "Marcos Silva", "(34) 99555-1010", null))
        val sessao = ConversationSessionEntity("wa:conversa-real", "c-manual", "SERVICE", null, null, null, null, false, 7L, "k")
        dao.saveMessagingBinding(conversa("wa:conversa-real", "Marcos Silva", "c-manual"))
        dao.saveConversation(sessao)

        sincronizar(lidos(contato("k-carlos", "Carlos Novo", "(34) 99877-1203"), contato("k-marcos", "Marcos Novo", "(34) 99555-1010")))

        assertEquals(sessao, dao.conversation("wa:conversa-real"))
        assertEquals("Marcos Silva", dao.messagingBinding("wa:conversa-real")!!.displayLabel)
        val carlos = requireNotNull(dao.client("c-carlos"))
        assertEquals("Carlos", carlos.name)
        assertEquals("(34) 99877-1203", carlos.phone)
        assertNotNull(dao.client("c-manual"))
    }
}
