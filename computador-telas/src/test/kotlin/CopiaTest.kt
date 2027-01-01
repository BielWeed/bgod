// Cópia e restauração no computador, com o mesmo `LocalDataTransfer` do celular. Só dados inventados.
import android.content.Context
import androidx.room.useReaderConnection
import androidx.room.useWriterConnection
import androidx.room.withTransaction
import com.barberflow.app.LocalDataTransfer
import com.barberflow.app.OperationalDataFlows
import com.barberflow.app.clientesconversas.ClientesAcoes
import com.barberflow.app.agenda.permitirEncaixe
import com.barberflow.app.contatos.isContactPreBlock
import com.barberflow.app.contatos.juntoEventKey
import com.barberflow.app.contatos.marcadoEventKey
import com.barberflow.app.contatos.preBlockId
import com.barberflow.app.contatos.soltaEventKey
import com.barberflow.app.agenda.salvarPermitirEncaixe
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.AppointmentEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ConversationPreferencesEntity
import com.barberflow.app.data.DataMaintenanceLock
import com.barberflow.app.data.InboundEventEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.data.TimeBlockEntity
import com.barberflow.app.messaging.ConversationBindings
import com.barberflow.app.messaging.MessagingSettings
import com.barberflow.app.openHelper
import com.google.gson.JsonParser
import java.io.File
import java.nio.file.Files
import java.time.ZonedDateTime
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import ligacao.identidadeDoAviso
import ligacao.seguradaPorOutroIdentificador
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import prova.semearBancoDeExemplo
import telas.CopiaDeSeguranca
import telas.ParaORobo

private val TABELAS = listOf(
    "services", "professionals", "clients", "working_hours", "time_blocks", "appointments", "bot_settings",
    "conversation_preferences",
)

/** Tudo o que está nas tabelas do negócio, linha por linha, para comparar dois bancos (ou o antes e o depois). */
internal fun retrato(db: AppDatabase, tabelas: List<String> = TABELAS): Map<String, List<String>> = runBlocking {
    db.useReaderConnection { conexao ->
        tabelas.associateWith { tabela ->
            conexao.usePrepared("SELECT * FROM $tabela") { comando ->
                val linhas = ArrayList<String>()
                while (comando.step()) {
                    linhas.add(
                        (0 until comando.getColumnCount()).joinToString(" | ") { i ->
                            comando.getColumnName(i) + "=" + if (comando.isNull(i)) "nulo" else comando.getText(i)
                        },
                    )
                }
                linhas.sorted()
            }
        }
    }
}

private const val NOME_COM_ACENTO = "João Conceição da Ação 💈✂️ \"Zé\" \\ / <b>&</b>\n2ª linha \u2028 👨‍👩‍👧"

/** O banco de exemplo mais o que a cópia precisa levar e o exemplo não tem: folga, acento, emoji, ajustes e encaixe. */
private fun enriquecer(bancada: Bancada) = runBlocking {
    val dao = bancada.db.dao()
    dao.saveClient(ClientEntity("acento", NOME_COM_ACENTO, "+55 (11) 90000-9999", "contatos", nameConfirmed = false))
    dao.saveService(ServiceEntity("antigo", "Pigmentação — só às terças ☕", 45, 12_345, active = false))
    val inicio = AGORA_DOS_DESENHOS.plusDays(3).toInstant().toEpochMilli()
    dao.saveTimeBlock(TimeBlockEntity("folga-1", "leo", inicio, inicio + 3_600_000, "Médico 🩺"))
    dao.saveConversationPreferences(ConversationPreferencesEntity(singleton = 1, timeoutMinutes = 45, pixKey = "chave-inventada", styleEmojis = false))
    assertTrue(salvarPermitirEncaixe(bancada.context, false))
}

/** Um robô que estava ligado, com alguma memória da ligação. */
private const val NAO_MUDOU_E_FICOU_DESLIGADO = "Os dados não mudaram. O robô ficou desligado e não volta sozinho. " +
    "Para ligar, use o botão no alto da Instalação."

private fun ligarORobo(context: Context) {
    MessagingSettings(context).apply {
        operationalEnabled = true
        paused = false
    }
    context.getSharedPreferences("ligacao", Context.MODE_PRIVATE).edit().putString("mensagens_tratadas", "da-agenda-antiga").commit()
}

private fun roboLigado(context: Context) = MessagingSettings(context).let { it.operationalEnabled && !it.paused }

private fun memoriaDaLigacao(context: Context) = context.getSharedPreferences("ligacao", Context.MODE_PRIVATE).all

private fun CopiaDeSeguranca.restaurarJa(arquivo: File) = runBlocking { restaurar(arquivo) }

private fun CopiaDeSeguranca.copiarJa(arquivo: File) = runBlocking { fazerCopia(arquivo) }

private fun CopiaDeSeguranca.deAntes(): List<File> =
    pastaDasCopias.listFiles().orEmpty().filter { it.name.startsWith("antes-de-restaurar-") }.sorted()

private fun CopiaDeSeguranca.automaticas(): List<String> =
    pastaDasCopias.listFiles().orEmpty().map { it.name }.filter { it.startsWith("automatica-") }.sorted()

/** Nos testes não há robô ligado. */
internal val SEM_ROBO = ParaORobo { true }

/** As conversas que vão dentro do arquivo. */
private fun conversasDoArquivo(arquivo: File) = JsonParser.parseString(arquivo.readText()).asJsonObject
    .getAsJsonObject("tables").getAsJsonArray("messaging_bindings").map { it.asJsonObject }

private fun bloqueadaAqui(rotulo: String, bloqueada: Boolean = true) =
    MessagingBindingEntity(identidadeDoAviso(rotulo), rotulo, null, paused = bloqueada, lastSeenAt = 5_000, blocked = bloqueada)

/** O que o celular faz ao restaurar: o `LocalDataTransfer` do app, sem os cuidados que o computador tem por cima. */
private fun comoNoCelular(celular: Bancada, arquivo: File) {
    runBlocking { LocalDataTransfer(celular.db, context = celular.context).restoreJson(arquivo.readText(), celular.context) }
}

private fun copiaDe(bancada: Bancada) = CopiaDeSeguranca(bancada.db, bancada.context, SEM_ROBO)

private fun arquivoDeExemplo(pasta: File, nome: String = "copia.json"): File {
    val arquivo = File(pasta, nome)
    Bancada().use { origem ->
        enriquecer(origem)
        val feita = copiaDe(origem).copiarJa(arquivo)
        assertTrue(feita.deuCerto, feita.mensagem)
    }
    return arquivo
}

/** Uma pasta para os arquivos que o "usuário" escolhe, fora da pasta de dados. */
private fun comPastaDoUsuario(teste: (File) -> Unit) {
    val pasta = Files.createTempDirectory("barberflow-usuario-").toFile()
    try {
        teste(pasta)
    } finally {
        pasta.deleteRecursively()
    }
}

/** Um identificador como o que o celular grava: não sai do nome que o computador vê. */
private fun doCelular(n: Int) = "wa:" + "%064x".format(n)

private fun ligacaoNoCelular(n: Int, rotulo: String, bloqueada: Int) =
    """{"conversationId":"${doCelular(n)}","displayLabel":"$rotulo","clientId":null,"paused":$bloqueada,"lastSeenAt":1000,""" +
        """"automationSince":0,"lastProcessedAt":0,"blocked":$bloqueada,"invalidStreak":0,"pausedAt":0}"""

/** O formato exato que a 0.5.5 do celular gravava (JSONObject.toString(2), barra escapada, sem `settings`). */
private fun doCelularAntigo(conversas: String = "") = """
    {
      "application": "Barber Flow",
      "databaseVersion": 12,
      "exportedAt": "2026-09-16T12:00:00Z",
      "tables": {
        "services": [
          {"id": "cut", "name": "Corte", "durationMinutes": 30, "priceCents": 3500, "active": 1}
        ],
        "professionals": [
          {"id": "barber", "name": "Rafael", "active": 1}
        ],
        "clients": [
          {"id": "client", "name": "Carlos", "phone": "+5534999990000", "source": null, "nameConfirmed": 1}
        ],
        "working_hours": [
          {"id": "wh1", "professionalId": "barber", "dayOfWeek": 1, "startMinute": 540, "endMinute": 1080}
        ],
        "time_blocks": [],
        "appointments": [
          {"id": "a1", "clientId": "client", "professionalId": "barber", "serviceId": "cut", "startsAtEpochMs": 1000, "endsAtEpochMs": 1801000, "status": "CONFIRMED"}
        ],
        "bot_settings": [
          {"singleton": 1, "paused": 0, "timezone": "America\/Sao_Paulo"}
        ],
        "conversation_sessions": [],
        "outbox": [],
        "messaging_bindings": [$conversas],
        "conversation_preferences": [],
        "conversation_metrics": [],
        "reminders": [],
        "local_audit_events": [],
        "conversation_menus": [],
        "message_templates": []
      }
    }
""".trimIndent()

private fun arquivoDoCelular(pasta: File, conversas: String = "") =
    File(pasta, "celular.json").apply { writeText(doCelularAntigo(conversas)) }

class CopiaTest {
    @get:Rule val prazo: Timeout = Timeout.seconds(30)

    @Test
    fun `ida e volta leva tudo, com acento, emoji e encaixe`() = comPastaDoUsuario { usuario ->
        val arquivo = File(usuario, "minha.json")
        Bancada().use { origem ->
            enriquecer(origem)
            val esperado = retrato(origem.db)
            assertTrue(esperado.values.all { it.isNotEmpty() }, "exemplo pobre: $esperado")
            val feita = copiaDe(origem).copiarJa(arquivo)
            assertTrue(feita.deuCerto, feita.mensagem)
            assertTrue(feita.mensagem.contains(arquivo.canonicalPath), feita.mensagem)

            Bancada(comExemplo = false).use { destino ->
                val volta = copiaDe(destino).restaurarJa(arquivo)
                assertTrue(volta.deuCerto, volta.mensagem)
                assertEquals(esperado, retrato(destino.db))
                assertFalse(permitirEncaixe(destino.context))
                assertEquals(NOME_COM_ACENTO, runBlocking { destino.db.dao().client("acento")?.name })
                // Como no celular: das conversas voltam as ligadas a um cliente, as bloqueadas e as que o dono pausou.
                fun conversas(db: AppDatabase) = runBlocking { db.clientesDao().allMessagingBindings() }
                    // Os marcadores de bloqueio por nome (feitos só para a cópia) não são conversas.
                    .filter { (it.clientId != null || it.blocked || it.paused) && !isContactPreBlock(it) }
                    .map { listOf(it.conversationId, it.displayLabel, it.clientId, it.blocked) }.sortedBy { it.toString() }
                assertEquals(3, conversas(origem.db).size)
                assertEquals(conversas(origem.db), conversas(destino.db))
            }
        }
    }

    @Test
    fun `o arquivo sai no formato do celular e a segunda volta dá o mesmo`() = comPastaDoUsuario { usuario ->
        val primeiro = arquivoDeExemplo(usuario, "um.json")
        val texto = primeiro.readText()
        assertTrue(texto.startsWith("""{"application":"Barber Flow","databaseVersion":17,"exportedAt":""""), texto.take(120))
        assertTrue(texto.contains(""""settings":{"permitirEncaixe":false}"""))
        assertTrue(texto.contains(""""outbox":[]"""))
        // Inteiro sai como número e texto como texto, como o `Cursor` do Android.
        assertTrue(texto.contains(""""durationMinutes":45,"priceCents":12345,"active":0"""), "tipos trocados")
        val segundo = File(usuario, "dois.json")
        Bancada(comExemplo = false).use { destino ->
            val copia = copiaDe(destino)
            assertTrue(copia.restaurarJa(primeiro).deuCerto)
            assertTrue(copia.copiarJa(segundo).deuCerto)
        }
        fun tabela(arquivo: File, nome: String) =
            JsonParser.parseString(arquivo.readText()).asJsonObject.getAsJsonObject("tables").getAsJsonArray(nome).toString()
        for (nome in TABELAS) assertEquals(tabela(primeiro, nome), tabela(segundo, nome), nome)
    }

    @Test
    fun `cópia antiga feita no celular abre no computador`() = comPastaDoUsuario { usuario ->
        val arquivo = arquivoDoCelular(usuario)
        Bancada().use { bancada ->
            val volta = copiaDe(bancada).restaurarJa(arquivo)
            assertTrue(volta.deuCerto, volta.mensagem)
            val dao = bancada.db.dao()
            runBlocking {
                assertEquals("Carlos", dao.client("client")?.name)
                assertEquals(3500L, dao.appointment("a1")?.priceCents)
                assertEquals("America/Sao_Paulo", dao.settingsValue()?.timezone)
                assertNull(dao.client("diego"), "o que havia tem de sair")
            }
        }
    }

    @Test
    fun `bloqueado no celular continua sem resposta no computador`() = comPastaDoUsuario { usuario ->
        val arquivo = arquivoDoCelular(
            usuario,
            ligacaoNoCelular(1, "Maria Silva", 1) + "," + ligacaoNoCelular(2, "+55 34 98888-0000", 1),
        )
        Bancada().use { bancada ->
            val volta = copiaDe(bancada).restaurarJa(arquivo)
            assertTrue(volta.deuCerto, volta.mensagem)
            assertTrue(volta.mensagem.contains("Conversas bloqueadas: 2."), volta.mensagem)
            runBlocking {
                // O problema, no motor de sempre: aqui a pessoa é o hash do nome, e essa conversa nasce livre.
                val daqui = identidadeDoAviso("Maria Silva")
                ConversationBindings(bancada.db).observe(daqui, "Maria Silva", System.currentTimeMillis())
                assertEquals(false, bancada.db.dao().messagingBinding(daqui)?.blocked)
                // E o que o robô daqui consulta antes de responder.
                assertTrue(seguradaPorOutroIdentificador(bancada.db, "Maria Silva"))
                // Restaurar insere: não é um bloqueio feito agora, e o gatilho da hora não dispara.
                assertNull(bancada.db.dao().inboundEventAt(marcadoEventKey(doCelular(1))))
                assertTrue(seguradaPorOutroIdentificador(bancada.db, "+55 34 98888-0000"))
                assertFalse(seguradaPorOutroIdentificador(bancada.db, "Carlos"))
            }
        }
    }

    @Test
    fun `bloqueado no computador continua bloqueado no celular`() = comPastaDoUsuario { usuario ->
        val arquivo = File(usuario, "do-pc.json")
        Bancada().use { pc ->
            val daqui = identidadeDoAviso("Pedro Novo")
            runBlocking {
                pc.db.dao().saveMessagingBinding(
                    MessagingBindingEntity(daqui, "Pedro Novo", null, paused = true, lastSeenAt = 5_000, blocked = true),
                )
            }
            val antes = retrato(pc.db, listOf("messaging_bindings"))
            val copia = copiaDe(pc)
            assertTrue(copia.copiarJa(arquivo).deuCerto)
            // A automática também pode ser levada para o celular.
            val automatica = assertNotNull(runBlocking { copia.copiaDoDia() })
            automatica.copyTo(File(usuario, "do-dia.json"))
            assertEquals(antes, retrato(pc.db, listOf("messaging_bindings")), "fazer cópia não deixa nada no banco")
        }
        for (feita in listOf(arquivo, File(usuario, "do-dia.json"))) {
            Bancada(comExemplo = false).use { celular ->
                comoNoCelular(celular, feita)
                runBlocking {
                    // O celular vê a pessoa com outro identificador: o motor tem de fazê-la nascer bloqueada.
                    ConversationBindings(celular.db).observe(doCelular(7), "Pedro Novo", System.currentTimeMillis())
                    assertEquals(true, celular.db.dao().messagingBinding(doCelular(7))?.blocked, feita.name)
                }
            }
        }
    }

    @Test
    fun `o celular que já conhece a conversa também passa a não responder`() = comPastaDoUsuario { usuario ->
        val arquivo = File(usuario, "do-pc.json")
        val doDia = File(usuario, "do-dia.json")
        Bancada().use { pc ->
            runBlocking {
                // A conversa que veio do celular (livre, ligada ao cliente) e a da mesma pessoa que o dono bloqueou aqui.
                pc.db.dao().saveMessagingBinding(
                    MessagingBindingEntity(doCelular(3), "Diego Martins", "diego", paused = false, lastSeenAt = 1_000),
                )
                pc.db.dao().saveMessagingBinding(bloqueadaAqui("Diego Martins"))
            }
            val antes = retrato(pc.db, listOf("messaging_bindings"))
            val copia = copiaDe(pc)
            val feita = copia.copiarJa(arquivo)
            assertTrue(feita.mensagem.contains("1 conversa com o mesmo nome de uma bloqueada também vai bloqueada"), feita.mensagem)
            assertNotNull(runBlocking { copia.copiaDoDia() }).copyTo(doDia)
            assertEquals(antes, retrato(pc.db, listOf("messaging_bindings")), "o banco em uso não muda")
            assertEquals(emptyList<String>(), copia.pastaDasCopias.list().orEmpty().filter { ".parcial" in it }, "sobrou o banco temporário")
        }
        for (feita in listOf(arquivo, doDia)) {
            Bancada(comExemplo = false).use { celular ->
                comoNoCelular(celular, feita)
                runBlocking {
                    ConversationBindings(celular.db).observe(doCelular(3), "Diego Martins", System.currentTimeMillis())
                    val conversa = celular.db.dao().messagingBinding(doCelular(3))
                    assertEquals(true, conversa?.blocked, feita.name)
                    assertEquals("diego", conversa?.clientId)
                }
            }
        }
    }

    @Test
    fun `desbloquear no celular a conversa levada do computador solta também o bloqueio pelo nome`() = comPastaDoUsuario { usuario ->
        val arquivo = File(usuario, "do-pc.json")
        Bancada().use { pc ->
            runBlocking { pc.db.dao().saveMessagingBinding(bloqueadaAqui("Pedro Novo")) }
            assertTrue(copiaDe(pc).copiarJa(arquivo).deuCerto)
        }
        Bancada(comExemplo = false).use { celular ->
            comoNoCelular(celular, arquivo)
            runBlocking {
                // Na tela do celular a conversa e o bloqueio pelo nome são uma linha só: o Desbloquear manda os dois.
                val linha = celular.db.clientesDao().allMessagingBindings().filter { it.displayLabel == "Pedro Novo" }
                assertEquals(2, linha.size)
                assertEquals(2, ClientesAcoes(celular.db).desbloquear(linha.map { it.conversationId }, System.currentTimeMillis()))
                ConversationBindings(celular.db).observe(doCelular(7), "Pedro Novo", System.currentTimeMillis())
                assertEquals(false, celular.db.dao().messagingBinding(doCelular(7))?.blocked)
            }
        }
    }

    @Test
    fun `bloqueado aqui depois de um desbloqueio antigo do celular nasce bloqueado lá`() = comPastaDoUsuario { usuario ->
        val arquivo = File(usuario, "do-pc.json")
        Bancada().use { pc ->
            runBlocking {
                // O que sobra de uma cópia do celular: a conversa que o dono desbloqueou lá some, a marca `solta:` fica.
                pc.db.dao().insertEvent(InboundEventEntity(soltaEventKey(doCelular(7)), 1_000))
                pc.db.dao().saveMessagingBinding(bloqueadaAqui("Pedro Novo"))
            }
            assertTrue(copiaDe(pc).copiarJa(arquivo).deuCerto)
        }
        Bancada(comExemplo = false).use { celular ->
            comoNoCelular(celular, arquivo)
            runBlocking {
                ConversationBindings(celular.db).observe(doCelular(7), "Pedro Novo", System.currentTimeMillis())
                assertEquals(true, celular.db.dao().messagingBinding(doCelular(7))?.blocked)
            }
        }
    }

    @Test
    fun `desbloqueio mais novo feito no celular vence o bloqueio antigo daqui`() = comPastaDoUsuario { usuario ->
        val arquivo = File(usuario, "do-pc.json")
        Bancada().use { pc ->
            runBlocking {
                // Bloqueados aqui (última mensagem em 5.000) e desbloqueados no celular depois (9.000): o Pedro só deixou a
                // marca; o Diego, que é cliente, voltou com a conversa livre.
                pc.db.dao().saveMessagingBinding(bloqueadaAqui("Pedro Novo"))
                pc.db.dao().saveMessagingBinding(bloqueadaAqui("Diego Martins"))
                pc.db.dao().saveMessagingBinding(
                    MessagingBindingEntity(doCelular(3), "Diego Martins", "diego", paused = false, lastSeenAt = 1_000),
                )
                pc.db.dao().insertEvent(InboundEventEntity(soltaEventKey(doCelular(7)), 9_000))
                pc.db.dao().insertEvent(InboundEventEntity(soltaEventKey(doCelular(3)), 9_000))
            }
            val feita = copiaDe(pc).copiarJa(arquivo)
            assertTrue(feita.deuCerto, feita.mensagem)
            assertFalse(feita.mensagem.contains("mesmo nome"), feita.mensagem)
        }
        Bancada(comExemplo = false).use { celular ->
            comoNoCelular(celular, arquivo)
            runBlocking {
                ConversationBindings(celular.db).observe(doCelular(7), "Pedro Novo", System.currentTimeMillis())
                assertEquals(false, celular.db.dao().messagingBinding(doCelular(7))?.blocked)
                assertEquals(false, celular.db.dao().messagingBinding(doCelular(3))?.blocked)
            }
        }
    }

    @Test
    fun `bloquear aqui grava a hora, mesmo sem mensagem nova`() = comPastaDoUsuario { usuario ->
        val arquivo = File(usuario, "do-pc.json")
        val id = identidadeDoAviso("Pedro Novo")
        Bancada().use { pc ->
            runBlocking {
                // A conversa voltou livre, com a marca de um desbloqueio feito no celular depois da última mensagem.
                pc.db.dao().saveMessagingBinding(bloqueadaAqui("Pedro Novo", bloqueada = false))
                pc.db.dao().insertEvent(InboundEventEntity(soltaEventKey(doCelular(7)), 9_000))
                ClientesAcoes(pc.db).bloquearComFotos(listOf(id))
                val primeira = assertNotNull(pc.db.dao().inboundEventAt(marcadoEventKey(id)))
                assertTrue(primeira > 9_000, "$primeira")
                // Bloquear de novo regrava a hora por cima da que já existe.
                ClientesAcoes(pc.db).desbloquear(listOf(id), System.currentTimeMillis())
                ClientesAcoes(pc.db).bloquearComFotos(listOf(id))
                assertEquals(true, pc.db.dao().messagingBinding(id)?.blocked)
                assertTrue(assertNotNull(pc.db.dao().inboundEventAt(marcadoEventKey(id))) > primeira)
            }
            assertTrue(copiaDe(pc).copiarJa(arquivo).deuCerto)
        }
        Bancada(comExemplo = false).use { celular ->
            comoNoCelular(celular, arquivo)
            runBlocking {
                ConversationBindings(celular.db).observe(doCelular(7), "Pedro Novo", System.currentTimeMillis())
                assertEquals(true, celular.db.dao().messagingBinding(doCelular(7))?.blocked)
            }
        }
    }

    @Test
    fun `cópia não vai para dentro da pasta do programa, menos em copias`() = comPastaDoUsuario { usuario ->
        val programa = File(usuario, "BarberFlow")
        val dados = File(programa, "dados")
        val minhas = File(dados, "minhas").apply { mkdirs() }
        val copias = File(dados, "copias").apply { mkdirs() }
        val documentos = File(usuario, "Documentos").apply { mkdirs() }
        val context = Context(dados)
        val db = AppDatabase.open(File(dados, "barber-flow.db"))
        try {
            runBlocking { semearBancoDeExemplo(db, AGORA_DOS_DESENHOS) }
            val copia = CopiaDeSeguranca(db, context, SEM_ROBO, pastaDoPrograma = programa)
            val recusadas = mutableListOf(programa, dados, minhas)
            // Atalho de pasta para dentro (onde o sistema deixa criar) e o mesmo caminho com outras maiúsculas (no Windows).
            val atalho = File(usuario, "atalho")
            if (runCatching { Files.createSymbolicLink(atalho.toPath(), minhas.toPath()) }.isSuccess) recusadas.add(atalho)
            File(usuario, "barberflow/DADOS/Minhas").takeIf { it.isDirectory }?.let(recusadas::add)
            for (pasta in recusadas) {
                val arquivo = File(pasta, "x.json")
                val feita = copia.copiarJa(arquivo)
                assertFalse(feita.deuCerto, pasta.path)
                assertTrue(feita.mensagem.contains("como Documentos ou um pen drive"), feita.mensagem)
                assertFalse(arquivo.exists(), pasta.path)
            }
            for (pasta in listOf(copias, File(copias, "antigas").apply { mkdirs() }, documentos, usuario)) {
                val arquivo = File(pasta, "x.json")
                val feita = copia.copiarJa(arquivo)
                assertTrue(feita.deuCerto, "${pasta.path}: ${feita.mensagem}")
                assertTrue(arquivo.exists(), pasta.path)
            }
        } finally {
            db.close()
            context.close()
        }
    }

    @Test
    fun `no banco de exemplo a pasta temporária continua valendo como destino`() {
        Bancada().use { bancada ->
            // A pasta acima dos dados aqui é a temporária do Windows: não é a pasta do programa.
            val arquivo = File(bancada.pasta.parentFile, "${bancada.pasta.name}-levada.json")
            try {
                val feita = copiaDe(bancada).copiarJa(arquivo)
                assertTrue(feita.deuCerto, feita.mensagem)
            } finally {
                arquivo.delete()
            }
        }
    }

    @Test
    fun `se a foto do banco some antes de abrir, não sai cópia vazia`() = comPastaDoUsuario { usuario ->
        val arquivo = File(usuario, "do-pc.json")
        // O exemplo tem um bloqueado daqui, então a cópia passa pela foto do banco.
        Bancada().use { pc ->
            val copia = CopiaDeSeguranca(pc.db, pc.context, SEM_ROBO, depoisDaFoto = { assertTrue(it.delete()) })
            val feita = copia.copiarJa(arquivo)
            assertFalse(feita.deuCerto, feita.mensagem)
            assertFalse(arquivo.exists())
        }
    }

    @Test
    fun `depois de desbloquear a cópia sai sem o marcador, mesmo voltando a cópias antigas`() = comPastaDoUsuario { usuario ->
        val doTelefone = arquivoDoCelular(usuario)
        Bancada().use { pc ->
            val copia = copiaDe(pc)
            fun doPedro(arquivo: File) = conversasDoArquivo(arquivo).filter { it.get("displayLabel").asString == "Pedro Novo" }
            runBlocking { pc.db.dao().saveMessagingBinding(bloqueadaAqui("Pedro Novo")) }
            // Bloqueado: vão a conversa e o marcador por nome.
            val comBloqueio = File(usuario, "com-bloqueio.json")
            assertTrue(copia.copiarJa(comBloqueio).deuCerto)
            assertEquals(2, doPedro(comBloqueio).size)
            val deAntes = assertNotNull(copia.restaurarJa(doTelefone).copiaDeAntes)

            // A que o programa guardou sozinho não tem marcador; a que o dono fez tem.
            for (origem in listOf(deAntes, comBloqueio)) {
                val volta = copia.restaurarJa(origem)
                assertTrue(volta.deuCerto, volta.mensagem)
                // O marcador que a cópia trouxe sai junto com a restauração; o bloqueio fica na conversa.
                val doBanco = runBlocking { pc.db.clientesDao().allMessagingBindings() }.filter { it.displayLabel == "Pedro Novo" }
                assertEquals(listOf(true to 5_000L), doBanco.map { it.blocked to it.lastSeenAt }, origem.name)
                val marca = juntoEventKey(preBlockId("pc-nome:pedro novo"), identidadeDoAviso("Pedro Novo"))
                assertNull(runBlocking { pc.db.dao().inboundEventAt(marca) }, origem.name)
                // A hora do bloqueio que a cópia trouxe fica, mesmo com o marcador apagado.
                val hora = runBlocking { pc.db.dao().inboundEventAt(marcadoEventKey(preBlockId("pc-nome:pedro novo"))) }
                assertEquals(if (origem == comBloqueio) 5_000L else null, hora, origem.name)
                runBlocking { pc.db.dao().saveMessagingBinding(bloqueadaAqui("Pedro Novo", bloqueada = false)) }
                val depois = File(usuario, "depois.json")
                assertTrue(copia.copiarJa(depois).deuCerto)
                val foi = doPedro(depois).map { it.get("blocked").asInt to it.get("lastSeenAt").asLong }
                assertEquals(listOf(0 to 5_000L), foi, origem.name)
            }
        }
    }

    @Test
    fun `cópia não bloqueia quem só tem o mesmo nome de um bloqueado que veio do celular`() = comPastaDoUsuario { usuario ->
        val arquivo = File(usuario, "do-pc.json")
        Bancada().use { pc ->
            runBlocking {
                // Duas Marias diferentes no celular: uma bloqueada, a outra é cliente.
                pc.db.dao().saveMessagingBinding(
                    MessagingBindingEntity(doCelular(1), "Maria", null, paused = true, lastSeenAt = 1_000, blocked = true),
                )
                pc.db.dao().saveMessagingBinding(MessagingBindingEntity(doCelular(2), "Maria", "diego", paused = false, lastSeenAt = 1_000))
                // E um "~Zé" (fora dos contatos) bloqueado aqui não é o "Zé" de lá.
                pc.db.dao().saveMessagingBinding(bloqueadaAqui("~Zé"))
                pc.db.dao().saveMessagingBinding(MessagingBindingEntity(doCelular(3), "Zé", "lucas", paused = false, lastSeenAt = 1_000))
            }
            val feita = copiaDe(pc).copiarJa(arquivo)
            assertTrue(feita.deuCerto, feita.mensagem)
            assertFalse(feita.mensagem.contains("mesmo nome"), feita.mensagem)
            val foi = conversasDoArquivo(arquivo).associate { it.get("conversationId").asString to it.get("blocked").asInt }
            assertEquals(1, foi[doCelular(1)])
            assertEquals(0, foi[doCelular(2)])
            assertEquals(0, foi[doCelular(3)])
        }
    }

    @Test
    fun `o marcador só sai quando a conversa dele está junto para responder pelo bloqueio`() = comPastaDoUsuario { usuario ->
        val marcador = MessagingBindingEntity(
            preBlockId("pc-nome:pedro novo"), "Pedro Novo", null, paused = true, lastSeenAt = 0, blocked = true,
        )
        val soOMarcador = File(usuario, "so-marcador.json")
        Bancada().use { pc ->
            runBlocking { pc.db.dao().saveMessagingBinding(marcador) }
            assertTrue(copiaDe(pc).copiarJa(soOMarcador).deuCerto)
        }
        Bancada(comExemplo = false).use { destino ->
            val copia = copiaDe(destino)
            assertTrue(copia.restaurarJa(soOMarcador).deuCerto)
            // Sem a conversa ele é o único bloqueio: fica.
            val doBanco = runBlocking { destino.db.clientesDao().allMessagingBindings() }.filter { it.displayLabel == "Pedro Novo" }
            assertEquals(listOf(marcador.conversationId), doBanco.map { it.conversationId })
            // Com a conversa desbloqueada ao lado, não vai para a cópia seguinte.
            runBlocking { destino.db.dao().saveMessagingBinding(bloqueadaAqui("Pedro Novo", bloqueada = false)) }
            val depois = File(usuario, "depois.json")
            assertTrue(copia.copiarJa(depois).deuCerto)
            val foi = conversasDoArquivo(depois).filter { it.get("displayLabel").asString == "Pedro Novo" }
            assertEquals(listOf(identidadeDoAviso("Pedro Novo")), foi.map { it.get("conversationId").asString })
        }
    }

    @Test
    fun `banco temporário que sobrou sai quando o programa abre`() {
        Bancada(comExemplo = false).use { bancada ->
            val copia = copiaDe(bancada)
            copia.pastaDasCopias.mkdirs()
            val sobras = listOf("", "-wal", "-shm", ".lck").map { File(copia.pastaDasCopias, "banco-temporario-x.parcial$it") }
            sobras.forEach { it.writeText("dado de cliente") }
            val boa = File(copia.pastaDasCopias, "automatica-2026-12-01.json").apply { writeText("boa") }
            val daPessoa = File(copia.pastaDasCopias, "banco-temporario-x.json").apply { writeText("minha") }
            runBlocking { copia.copiaDoDia() }
            assertEquals(emptyList<File>(), sobras.filter { it.exists() })
            assertTrue(boa.exists())
            assertTrue(daPessoa.exists(), "apagou um arquivo que não era temporário")
        }
    }

    @Test
    fun `a cópia avisa dos bloqueados sem nome salvo`() = comPastaDoUsuario { usuario ->
        Bancada().use { pc ->
            val comNome = copiaDe(pc).copiarJa(File(usuario, "um.json"))
            assertFalse(comNome.mensagem.contains("sem nome salvo"), comNome.mensagem)
            runBlocking { listOf("+55 34 97777-0000", "~Zé").forEach { pc.db.dao().saveMessagingBinding(bloqueadaAqui(it)) } }
            val feita = copiaDe(pc).copiarJa(File(usuario, "dois.json"))
            assertTrue(feita.mensagem.contains("bloqueados sem nome salvo: 2."), feita.mensagem)
        }
    }

    @Test
    fun `execSQL dentro da transação entra nela e volta atrás com ela`() {
        Bancada().use { bancada ->
            val antes = retrato(bancada.db)
            var falha: Throwable? = null
            // Em outro fio e com prazo: o defeito que este teste guarda é ficar esperando para sempre.
            val fio = thread(isDaemon = true) {
                falha = runCatching {
                    runBlocking {
                        bancada.db.withTransaction<Unit> {
                            val banco = bancada.db.openHelper.writableDatabase
                            check(banco.inTransaction())
                            banco.execSQL("DELETE FROM appointments")
                            error("falhou no meio")
                        }
                    }
                }.exceptionOrNull()
            }
            fio.join(5_000)
            assertFalse(fio.isAlive, "travou")
            assertEquals("falhou no meio", falha?.message)
            assertEquals(antes, retrato(bancada.db))
        }
    }

    @Test
    fun `arquivo grande vai e volta`() = comPastaDoUsuario { usuario ->
        val arquivo = File(usuario, "grande.json")
        Bancada().use { origem ->
            runBlocking {
                origem.db.useWriterConnection { conexao ->
                    conexao.usePrepared(
                        "WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 20000) " +
                            "INSERT INTO clients (id, name, phone, source, nameConfirmed) " +
                            "SELECT 'muitos-' || i, 'Cliente número ' || i || ' 💈', '', NULL, 1 FROM n",
                    ) { it.step() }
                }
            }
            assertTrue(copiaDe(origem).copiarJa(arquivo).deuCerto)
        }
        assertTrue(arquivo.length() > 1_000_000, "${arquivo.length()}")
        Bancada(comExemplo = false).use { destino ->
            val volta = copiaDe(destino).restaurarJa(arquivo)
            assertTrue(volta.deuCerto, volta.mensagem)
            assertEquals(20_000 + 12, retrato(destino.db, listOf("clients")).getValue("clients").size)
        }
    }

    @Test
    fun `arquivo que não serve não muda nada e diz o motivo`() = comPastaDoUsuario { usuario ->
        val bom = arquivoDeExemplo(usuario).readText()
        val casos = linkedMapOf<String, Pair<ByteArray, String>>()
        fun caso(nome: String, texto: String, motivo: String) = casos.put(nome, texto.toByteArray() to motivo)
        caso("vazio", "", "não é uma cópia do Barber Flow")
        caso("texto", "isto não é uma cópia", "não é uma cópia do Barber Flow")
        caso("outro-formato", "[1,2,3]", "não é uma cópia do Barber Flow")
        caso("lava", bom.replace("\"Barber Flow\"", "\"Lava em Dia\""), "não é uma cópia do Barber Flow")
        caso("salao", bom.replace("\"Barber Flow\"", "\"Salão em Dia\""), "não é uma cópia do Barber Flow")
        caso("adega", bom.replace("\"Barber Flow\"", "\"Adega Flow\""), "não é uma cópia do Barber Flow")
        caso("nova", bom.replace("\"databaseVersion\":17", "\"databaseVersion\":18"), "versão mais nova")
        caso("velha", bom.replace("\"databaseVersion\":17", "\"databaseVersion\":1"), "versão antiga")
        caso("cortado-no-meio", bom.substring(0, bom.length / 2), "inválido ou corrompido")
        caso("cortado-no-fim", bom.dropLast(1), "inválido ou corrompido")
        caso("sobra", "$bom{}", "inválido ou corrompido")
        caso("referencia", bom.replace("\"clientId\":\"diego\"", "\"clientId\":\"ninguem\""), "inválido ou corrompido")
        casos["bytes-estragados"] = bom.toByteArray().also { it[it.size / 2] = 0xFF.toByte() } to "inválido ou corrompido"
        casos["enorme"] = ByteArray(25 * 1024 * 1024 + 1) { ' '.code.toByte() } to "grande demais"

        Bancada().use { bancada ->
            ligarORobo(bancada.context)
            val paradas = CopyOnWriteArrayList<String>()
            val copia = CopiaDeSeguranca(bancada.db, bancada.context, robo = { paradas.add("parou") })
            val antes = retrato(bancada.db)
            for ((nome, caso) in casos) {
                val (bytes, motivo) = caso
                val arquivo = File(usuario, "$nome.json").apply { writeBytes(bytes) }
                val conferido = assertNotNull(runBlocking { copia.conferir(arquivo) }, nome)
                assertTrue(conferido.contains(motivo), "$nome: $conferido")
                assertTrue(conferido.endsWith("Nada foi alterado."), "$nome: $conferido")
                val volta = copia.restaurarJa(arquivo)
                assertFalse(volta.deuCerto, nome)
                assertTrue(volta.mensagem.contains(motivo), "$nome: ${volta.mensagem}")
                assertTrue(volta.mensagem.endsWith("Nada foi alterado."), "$nome: ${volta.mensagem}")
                assertEquals(antes, retrato(bancada.db), nome)
                assertTrue(roboLigado(bancada.context), "$nome mexeu no robô")
                assertTrue(permitirEncaixe(bancada.context), "$nome mexeu no encaixe")
                assertEquals(1, memoriaDaLigacao(bancada.context).size, "$nome mexeu na memória da ligação")
            }
            val sumido = copia.restaurarJa(File(usuario, "nao-existe.json"))
            assertTrue(sumido.mensagem.contains("Não foi possível ler"), sumido.mensagem)
            assertNull(runBlocking { copia.conferir(File(usuario, "copia.json")) })
            assertEquals(emptyList<File>(), copia.deAntes(), "arquivo recusado não gera cópia de antes")
            assertEquals(emptyList<String>(), paradas.toList(), "arquivo recusado não para o robô")
        }
    }

    @Test
    fun `antes de trocar guarda o que havia, e essa cópia volta`() = comPastaDoUsuario { usuario ->
        val novo = arquivoDoCelular(usuario)
        Bancada().use { bancada ->
            enriquecer(bancada)
            val antes = retrato(bancada.db)
            val copia = copiaDe(bancada)
            val volta = copia.restaurarJa(novo)
            assertTrue(volta.deuCerto, volta.mensagem)
            val guardada = assertNotNull(volta.copiaDeAntes)
            assertEquals(File(bancada.pasta, "copias").canonicalFile, guardada.parentFile)
            assertTrue(volta.mensagem.contains(guardada.path), volta.mensagem)

            val desfeito = copia.restaurarJa(guardada)
            assertTrue(desfeito.deuCerto, desfeito.mensagem)
            assertEquals(antes, retrato(bancada.db))
        }
    }

    @Test
    fun `duas restaurações no mesmo segundo não apagam a primeira cópia de antes`() = comPastaDoUsuario { usuario ->
        val novo = arquivoDoCelular(usuario)
        Bancada().use { bancada ->
            val copia = CopiaDeSeguranca(bancada.db, bancada.context, SEM_ROBO, agora = { AGORA_DOS_DESENHOS })
            val primeira = assertNotNull(copia.restaurarJa(novo).copiaDeAntes)
            val conteudo = primeira.readText()
            val segunda = assertNotNull(copia.restaurarJa(novo).copiaDeAntes)
            assertTrue(primeira != segunda)
            assertEquals(conteudo, primeira.readText())
            assertEquals(2, copia.deAntes().size)
        }
    }

    @Test
    fun `sem conseguir guardar o que havia, não restaura`() = comPastaDoUsuario { usuario ->
        val novo = arquivoDoCelular(usuario)
        Bancada().use { bancada ->
            ligarORobo(bancada.context)
            File(bancada.pasta, "copias").writeText("um arquivo no lugar da pasta")
            val antes = retrato(bancada.db)
            val volta = copiaDe(bancada).restaurarJa(novo)
            assertFalse(volta.deuCerto)
            assertTrue(volta.mensagem.contains("guardar antes uma cópia"), volta.mensagem)
            assertTrue(volta.mensagem.endsWith(NAO_MUDOU_E_FICOU_DESLIGADO), volta.mensagem)
            assertEquals(antes, retrato(bancada.db))
            assertTrue(MessagingSettings(bancada.context).paused)
            assertEquals(1, memoriaDaLigacao(bancada.context).size, "sem troca, a memória da ligação fica")
        }
    }

    @Test
    fun `dado de agora que não voltaria segura a restauração`() = comPastaDoUsuario { usuario ->
        val novo = arquivoDoCelular(usuario)
        Bancada().use { bancada ->
            // Dois horários confirmados um em cima do outro: a cópia de agora seria recusada na volta.
            val inicio = AGORA_DOS_DESENHOS.plusDays(1).toInstant().toEpochMilli()
            runBlocking {
                repeat(2) { i ->
                    bancada.db.dao().insertAppointment(
                        AppointmentEntity("junto-$i", "diego", "leo", "corte", inicio, inicio + 60_000, "CONFIRMED", 1),
                    )
                }
            }
            val antes = retrato(bancada.db)
            val volta = copiaDe(bancada).restaurarJa(novo)
            assertFalse(volta.deuCerto)
            assertTrue(volta.mensagem.contains("Os dados não mudaram."), volta.mensagem)
            assertEquals(antes, retrato(bancada.db))
        }
    }

    @Test
    fun `depois de restaurar o robô fica parado e esquece a agenda antiga`() = comPastaDoUsuario { usuario ->
        val novo = arquivoDoCelular(usuario)
        Bancada().use { bancada ->
            ligarORobo(bancada.context)
            assertTrue(roboLigado(bancada.context))
            val antes = retrato(bancada.db)
            val noMomentoDeParar = CopyOnWriteArrayList<Pair<Boolean, Boolean>>()
            val copia = CopiaDeSeguranca(bancada.db, bancada.context, robo = {
                // Já pausado, e nada foi trocado ainda.
                noMomentoDeParar.add(MessagingSettings(bancada.context).paused to (retrato(bancada.db) == antes))
                true
            })
            val volta = copia.restaurarJa(novo)
            assertTrue(volta.deuCerto, volta.mensagem)
            assertEquals(listOf(true to true), noMomentoDeParar.toList())
            assertTrue(MessagingSettings(bancada.context).paused)
            assertFalse(MessagingSettings(bancada.context).operationalEnabled)
            assertEquals(emptyMap<String, Any?>(), memoriaDaLigacao(bancada.context))
            assertTrue(volta.mensagem.contains("não volta sozinho"), volta.mensagem)
        }
    }

    @Test
    fun `se o robô não para, não restaura`() = comPastaDoUsuario { usuario ->
        val novo = arquivoDoCelular(usuario)
        Bancada().use { bancada ->
            ligarORobo(bancada.context)
            val antes = retrato(bancada.db)
            val copia = CopiaDeSeguranca(bancada.db, bancada.context, robo = ParaORobo { false })
            val volta = copia.restaurarJa(novo)
            assertFalse(volta.deuCerto)
            assertEquals("Não deu para parar o robô. $NAO_MUDOU_E_FICOU_DESLIGADO", volta.mensagem)
            assertEquals(antes, retrato(bancada.db))
            assertTrue(MessagingSettings(bancada.context).paused)
            assertEquals(emptyList<File>(), copia.deAntes())
            // De novo, agora com ele já desligado: não se manda ligar o que a pessoa não tinha ligado.
            assertEquals("Não deu para parar o robô. Os dados não mudaram.", copia.restaurarJa(novo).mensagem)
        }
    }

    @Test
    fun `parada que quebra também não restaura`() = comPastaDoUsuario { usuario ->
        val novo = arquivoDoCelular(usuario)
        Bancada().use { bancada ->
            val antes = retrato(bancada.db)
            val copia = CopiaDeSeguranca(bancada.db, bancada.context, robo = ParaORobo { error("envio preso") })
            val volta = copia.restaurarJa(novo)
            assertFalse(volta.deuCerto)
            assertEquals(antes, retrato(bancada.db))
            assertEquals(emptyList<File>(), copia.deAntes())
        }
    }

    @Test
    fun `queda no meio da troca não deixa metade`() = comPastaDoUsuario { usuario ->
        val novo = arquivoDoCelular(usuario)
        val tomada = File(usuario, "como-o-disco-estava").apply { mkdirs() }
        Bancada().use { bancada ->
            enriquecer(bancada)
            ligarORobo(bancada.context)
            val antes = retrato(bancada.db)
            val copia = CopiaDeSeguranca(bancada.db, bancada.context, SEM_ROBO, antesDeGravar = {
                // Os dados novos já foram escritos e ainda não confirmados: é assim que o disco ficaria se faltasse luz.
                for (nome in listOf("barber-flow.db", "barber-flow.db-wal")) File(bancada.pasta, nome).copyTo(File(tomada, nome))
                throw java.io.IOException("disco caiu")
            })
            val volta = copia.restaurarJa(novo)
            assertFalse(volta.deuCerto)
            assertTrue(volta.mensagem.endsWith(NAO_MUDOU_E_FICOU_DESLIGADO), volta.mensagem)
            assertEquals(antes, retrato(bancada.db))
            assertFalse(permitirEncaixe(bancada.context), "o encaixe de antes fica")
            assertTrue(MessagingSettings(bancada.context).paused)

            val religado = AppDatabase.open(File(tomada, "barber-flow.db"))
            try {
                assertEquals(antes, retrato(religado))
            } finally {
                religado.close()
            }
            // E o banco segue inteiro para gravar.
            runBlocking { bancada.db.dao().saveClient(ClientEntity("depois", "Depois", "", null)) }
        }
    }

    @Test
    fun `disco cheio no meio da troca não muda nada`() = comPastaDoUsuario { usuario ->
        val arquivo = File(usuario, "grande.json")
        Bancada().use { origem ->
            runBlocking {
                // Uma transação só: 3000 gravações no disco uma a uma levariam mais que o prazo do teste.
                origem.db.withTransaction {
                    repeat(3_000) { origem.db.dao().saveClient(ClientEntity("g$it", "Nome comprido inventado número $it ".repeat(8), "", null)) }
                }
            }
            assertTrue(copiaDe(origem).copiarJa(arquivo).deuCerto)
        }
        Bancada().use { bancada ->
            val antes = retrato(bancada.db)
            runBlocking {
                bancada.db.useWriterConnection { conexao ->
                    val paginas = conexao.usePrepared("PRAGMA page_count") { it.step(); it.getLong(0) }
                    conexao.usePrepared("PRAGMA max_page_count = ${paginas + 3}") { it.step() }
                }
            }
            val volta = copiaDe(bancada).restaurarJa(arquivo)
            assertFalse(volta.deuCerto, volta.mensagem)
            assertTrue(volta.mensagem.contains("Os dados não mudaram."), volta.mensagem)
            assertEquals(antes, retrato(bancada.db))
        }
    }

    @Test
    fun `espera o robô terminar o que está fazendo antes de trocar`() = comPastaDoUsuario { usuario ->
        val novo = arquivoDoCelular(usuario)
        Bancada().use { bancada ->
            val antes = retrato(bancada.db)
            val copia = copiaDe(bancada)
            runBlocking {
                val ocupado = CompletableDeferred<Unit>()
                val soltar = CompletableDeferred<Unit>()
                launch(Dispatchers.Default) {
                    DataMaintenanceLock.withProcessingIfIdle {
                        ocupado.complete(Unit)
                        soltar.await()
                    }
                }
                ocupado.await()
                val restaurando = async(Dispatchers.Default) { copia.restaurar(novo) }
                delay(1_500)
                assertFalse(restaurando.isCompleted)
                assertTrue(copia.restaurando)
                assertEquals(antes, retrato(bancada.db))
                // A segunda pedida junto não entra.
                assertFalse(copia.restaurar(novo).deuCerto)
                soltar.complete(Unit)
                assertTrue(withTimeout(30_000) { restaurando.await() }.deuCerto)
                assertFalse(copia.restaurando)
            }
        }
    }

    @Test
    fun `quem está olhando o banco recebe os dados novos`() = comPastaDoUsuario { usuario ->
        val novo = arquivoDoCelular(usuario)
        Bancada().use { bancada ->
            val copia = copiaDe(bancada)
            runBlocking {
                val vistos = CopyOnWriteArrayList<List<String>>()
                val ouvindo = launch(Dispatchers.Default) {
                    OperationalDataFlows.from(bancada.db).services().collect { lista -> vistos.add(lista.map { it.id }) }
                }
                withTimeout(10_000) { while (vistos.isEmpty()) delay(20) }
                assertTrue(copia.restaurar(novo).deuCerto)
                withTimeout(10_000) { while (vistos.last() != listOf("cut")) delay(20) }
                ouvindo.cancel()
            }
        }
    }

    @Test
    fun `ativação não entra na cópia nem é tocada`() = comPastaDoUsuario { usuario ->
        val novo = arquivoDoCelular(usuario)
        Bancada().use { bancada ->
            val licenca = File(bancada.pasta, "ativacao.dat").apply { writeText("codigo-inventado-do-teste") }
            bancada.context.getSharedPreferences("ativacao", Context.MODE_PRIVATE).edit().putString("codigo", "segredo-inventado").commit()
            val ajustes = File(bancada.pasta, "ativacao.json")
            val antes = ajustes.readText()
            val copia = copiaDe(bancada)
            val feita = File(usuario, "feita.json")
            assertTrue(copia.copiarJa(feita).deuCerto)
            assertFalse(feita.readText().contains("segredo-inventado"))
            assertFalse(feita.readText().contains("codigo-inventado"))
            assertTrue(copia.restaurarJa(novo).deuCerto)
            assertEquals("codigo-inventado-do-teste", licenca.readText())
            assertEquals(antes, ajustes.readText())
        }
    }

    @Test
    fun `fazer cópia não estraga o arquivo que já estava lá quando falha`() = comPastaDoUsuario { usuario ->
        val destino = File(usuario, "semana.json").apply { writeText("cópia antiga") }
        Bancada().use { bancada ->
            val copia = copiaDe(bancada)
            assertNotNull(copia.pastaDasCopias)
            bancada.db.close()
            val feita = copia.copiarJa(destino)
            assertFalse(feita.deuCerto, feita.mensagem)
            assertEquals("cópia antiga", destino.readText())
            assertEquals(listOf("semana.json"), usuario.list().orEmpty().toList(), "sobrou arquivo pela metade")
        }
        // Falha no meio da escrita: uma tabela some, e outras já foram para o arquivo parcial.
        Bancada().use { bancada ->
            runBlocking {
                bancada.db.useWriterConnection { conexao -> conexao.usePrepared("DROP TABLE appointments") { it.step() } }
            }
            val feita = copiaDe(bancada).copiarJa(destino)
            assertFalse(feita.deuCerto, feita.mensagem)
            assertEquals("cópia antiga", destino.readText())
            assertEquals(listOf("semana.json"), usuario.list().orEmpty().toList(), "sobrou arquivo pela metade")
        }
        // Falha depois de escrito o parcial: no lugar do arquivo há uma pasta com coisa dentro, que não se troca.
        val ocupado = File(usuario, "ocupado.json").apply { mkdirs() }
        File(ocupado, "dentro").writeText("x")
        Bancada().use { bancada ->
            assertFalse(copiaDe(bancada).copiarJa(ocupado).deuCerto)
            assertEquals(listOf("ocupado.json", "semana.json"), usuario.list().orEmpty().sorted(), "sobrou arquivo pela metade")
        }
    }

    @Test
    fun `com o banco fechado a restauração e a cópia do dia falham como qualquer falha`() = comPastaDoUsuario { usuario ->
        val novo = arquivoDoCelular(usuario)
        Bancada().use { bancada ->
            val copia = copiaDe(bancada)
            assertNotNull(copia.pastaDasCopias)
            bancada.db.close()
            // O Room responde com cancelamento; quem pediu continua vivo e tem de receber a resposta.
            val volta = copia.restaurarJa(novo)
            assertFalse(volta.deuCerto, volta.mensagem)
            assertTrue(volta.mensagem.contains("Os dados não mudaram"), volta.mensagem)
            val falha = runBlocking { runCatching { copia.copiaDoDia() }.exceptionOrNull() }
            assertNotNull(falha)
            assertFalse(falha is CancellationException, "$falha")
            assertEquals(emptyList<String>(), copia.automaticas())
        }
    }

    @Test
    fun `fazer cópia completa o nome com json e não escreve na pasta dos dados`() = comPastaDoUsuario { usuario ->
        Bancada().use { bancada ->
            val copia = copiaDe(bancada)
            assertTrue(copia.copiarJa(File(usuario, "sem-nome")).deuCerto)
            assertTrue(File(usuario, "sem-nome.json").isFile)
            // De novo sem a extensão: não passa por cima da que já existe.
            val primeira = File(usuario, "sem-nome.json").readText()
            val outra = copia.copiarJa(File(usuario, "sem-nome"))
            assertTrue(outra.mensagem.contains("sem-nome (2).json"), outra.mensagem)
            assertEquals(primeira, File(usuario, "sem-nome.json").readText())
            ligarORobo(bancada.context)
            val ajustes = File(bancada.pasta, "messaging_safety.json")
            val antes = ajustes.readText()
            val recusada = copia.copiarJa(ajustes)
            assertFalse(recusada.deuCerto, recusada.mensagem)
            assertEquals(antes, ajustes.readText())
        }
    }

    @Test
    fun `cópia do dia guarda uma por dia, só as sete últimas`() {
        Bancada().use { bancada ->
            var dia: ZonedDateTime = AGORA_DOS_DESENHOS
            val copia = CopiaDeSeguranca(bancada.db, bancada.context, SEM_ROBO, agora = { dia })
            val hoje = assertNotNull(runBlocking { copia.copiaDoDia() })
            assertEquals("automatica-2027-01-06.json", hoje.name)
            val primeira = hoje.readText()
            runBlocking { bancada.db.dao().saveClient(ClientEntity("novo", "Novo", "", null)) }
            runBlocking { copia.copiaDoDia() }
            assertEquals(primeira, hoje.readText(), "no mesmo dia não regrava")

            val deAntes = File(copia.pastaDasCopias, "antes-de-restaurar-2020-01-01-000000.json").apply { writeText("x") }
            val minha = File(copia.pastaDasCopias, "automatica-minha.json").apply { writeText("x") }
            repeat(9) {
                dia = dia.plusDays(1)
                runBlocking { copia.copiaDoDia() }
            }
            assertEquals((9..15).map { "automatica-2027-01-%02d.json".format(it) } + "automatica-minha.json", copia.automaticas())
            assertTrue(deAntes.exists() && minha.exists())
            assertNull(runBlocking { copia.conferir(File(copia.pastaDasCopias, "automatica-2027-01-15.json")) })
        }
    }

    @Test
    fun `banco vazio ou que não se lê não gira as cópias boas para fora`() {
        Bancada(comExemplo = false).use { bancada ->
            var dia: ZonedDateTime = AGORA_DOS_DESENHOS
            val copia = CopiaDeSeguranca(bancada.db, bancada.context, SEM_ROBO, agora = { dia })
            assertNull(runBlocking { copia.copiaDoDia() })
            assertEquals(emptyList<String>(), copia.automaticas())
            copia.pastaDasCopias.mkdirs()
            val boas = (1..7).map { File(copia.pastaDasCopias, "automatica-2026-12-%02d.json".format(it)).apply { writeText("boa") } }
            repeat(10) {
                dia = dia.plusDays(1)
                runBlocking { copia.copiaDoDia() }
            }
            assertTrue(boas.all { it.exists() })
            bancada.db.close()
            assertTrue(runCatching { runBlocking { copia.copiaDoDia() } }.isFailure)
            assertTrue(boas.all { it.exists() })
        }
    }

    @Test
    fun `com os dados abertos em outro programa não restaura`() = comPastaDoUsuario { usuario ->
        val novo = arquivoDoCelular(usuario)
        Bancada().use { bancada ->
            val antes = retrato(bancada.db)
            val outro = ProcessBuilder(
                File(System.getProperty("java.home"), "bin/java").path, "-Xmx64m", "-XX:+UseSerialGC", "-cp",
                // Só as classes do programinha e a biblioteca do Kotlin: o classpath do executor de testes varia.
                listOf(SeguraAPasta::class.java, Unit::class.java)
                    .joinToString(File.pathSeparator) { File(it.protectionDomain.codeSource.location.toURI()).path },
                "SeguraAPasta", File(bancada.pasta, "barberflow.lock").path,
            ).redirectError(ProcessBuilder.Redirect.INHERIT).start()
            try {
                assertEquals("segurando", outro.inputStream.bufferedReader().readLine())
                val volta = copiaDe(bancada).restaurarJa(novo)
                assertFalse(volta.deuCerto, volta.mensagem)
                assertTrue(volta.mensagem.contains("outro programa"), volta.mensagem)
                assertEquals(antes, retrato(bancada.db))
            } finally {
                outro.outputStream.close()
                outro.waitFor()
            }
            assertTrue(copiaDe(bancada).restaurarJa(novo).deuCerto)
        }
    }
}
