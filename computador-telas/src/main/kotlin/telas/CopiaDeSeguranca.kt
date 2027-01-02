// Cópia de segurança e restauração no computador. O arquivo é o do celular: quem lê e escreve é o `LocalDataTransfer` do app.
package telas

import android.content.Context
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.barberflow.app.BackupValidationError
import com.barberflow.app.BackupValidationException
import com.barberflow.app.LocalDataTransfer
import com.barberflow.app.RestoreCompletion
import androidx.room.contextoDaTransacaoNoFio
import com.barberflow.app.arquivoDoBanco
import com.barberflow.app.contatos.apagarMarcasDoMarcador
import com.barberflow.app.contatos.contactNameKey
import com.barberflow.app.contatos.gravarMarcaComHora
import com.barberflow.app.contatos.isContactPreBlock
import com.barberflow.app.contatos.isMatchableLabel
import com.barberflow.app.contatos.juntoEventKey
import com.barberflow.app.contatos.marcadoEventKey
import com.barberflow.app.contatos.preBlockId
import com.barberflow.app.contatos.soltaEventKey
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.InboundEventEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.messaging.MessagingSettings
import com.barberflow.app.validateAndRestoreWithCompletion
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.OverlappingFileLockException
import java.nio.file.AccessDeniedException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import ligacao.devolverConversasDoCelular
import ligacao.finalDoTelefone
import ligacao.identidadeDoAviso
import ligacao.temConversaTrocada
import plataforma.pastaDaBarbearia

internal const val NOME_DA_COPIA = "barber-flow-dados.json"
internal const val PASTA_DAS_COPIAS = "copias"
private const val AUTOMATICAS_GUARDADAS = 7
private val NOME_DE_AUTOMATICA = Regex("""automatica-\d{4}-\d{2}-\d{2}\.json""")
private const val PARCIAL = ".parcial"
/** A foto do banco feita só para escrever uma cópia. Tem dado de cliente: o que sobrar sai na próxima abertura. */
private const val TEMPORARIO = "banco-temporario-"
private const val TENTATIVAS_DE_APAGAR = 20
private const val NAO_FEZ_A_COPIA = "Não deu para fazer a cópia. Tente outra pasta."
private const val LUGAR_QUE_SE_PERDE =
    "Escolha outro lugar, como Documentos ou um pen drive. A pasta do programa pode ser apagada ao desinstalar."
private const val UM_DIA_MS = 24 * 60 * 60 * 1000L

/** O mesmo arquivo de estado que `ligacao/Principal.kt` entrega ao robô. */
private const val ESTADO_DA_LIGACAO = "ligacao"

/** A mesma trava de pasta que o programa do robô segura (`ligacao/Principal.kt`). */
private const val TRAVA_DA_PASTA = "barberflow.lock"

/** Um envio em curso pode levar 90 s para dizer o que aconteceu. */
private const val ESPERA_DO_ROBO_MS = 120_000L

private const val OUTRO_PROGRAMA = "Os dados estão abertos em outro programa. Feche o robô antes de restaurar."
private const val ROBO_NAO_PAROU = "Não deu para parar o robô."
private const val ROBO_FICOU_DESLIGADO =
    "O robô ficou desligado e não volta sozinho. Para ligar, use o botão no alto da Instalação."
private const val SEM_COPIA_DE_ANTES = "Não deu para guardar antes uma cópia do que há neste computador."

/** A frente do robô entrega a função dela. Verdadeiro: nada mais está sendo enviado nem gravado. Falso: não mexa. */
internal fun interface ParaORobo {
    suspend fun pararEEsperar(): Boolean
}

internal data class RespostaDaCopia(val deuCerto: Boolean, val mensagem: String, val copiaDeAntes: File? = null)

private class Recusada(message: String) : Exception(message)

/** O caminho de verdade, com atalhos resolvidos e as maiúsculas do disco. Nulo quando a pasta não existe. */
private fun caminhoReal(pasta: File): Path? = runCatching { pasta.toPath().toRealPath() }.getOrNull()

/**
 * Com o banco fechado o Room 2.7.2 devolve CANCELAMENTO (o escopo dele foi cancelado), não um erro comum, e relançar isso
 * deixaria a pessoa sem aviso. Chamado num `catch` de cancelamento: se quem pediu foi cancelado de verdade, relança aqui; se
 * continua ativo, quem chamou esta função trata como falha.
 */
private suspend fun relancarSeFoiQuemPediu() = currentCoroutineContext().ensureActive()

internal class CopiaDeSeguranca(
    private val db: AppDatabase,
    private val context: Context,
    private val robo: ParaORobo,
    private val agora: () -> ZonedDateTime = { ZonedDateTime.now() },
    /** Só para teste: roda com os dados novos escritos e ainda não confirmados. */
    private val antesDeGravar: () -> Unit = {},
    /** Só para teste: roda com a foto do banco tirada para a cópia e ainda não aberta. */
    private val depoisDaFoto: (File) -> Unit = {},
    /** A pasta que o desinstalador apaga quando a pessoa responde "Sim". */
    private val pastaDoPrograma: File = pastaDaBarbearia(),
) {
    private val pastaDeDados: File by lazy { requireNotNull(arquivoDoBanco(db).canonicalFile.parentFile) }
    val pastaDasCopias: File get() = File(pastaDeDados, PASTA_DAS_COPIAS)

    private val emCurso = AtomicBoolean(false)
    private val temporariosEmUso: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Enquanto for verdadeiro o X da janela espera (com um teto bem folgado, ver Fechamento). */
    val restaurando: Boolean get() = emCurso.get()

    private fun transferencia(banco: AppDatabase = db) = LocalDataTransfer(banco, context = context)

    suspend fun fazerCopia(destino: File): RespostaDaCopia = withContext(Dispatchers.IO) {
        try {
            val alvo = comExtensao(destino).canonicalFile
            if (destinoRecusado(alvo.parentFile)) return@withContext RespostaDaCopia(false, LUGAR_QUE_SE_PERDE)
            val conversas = db.clientesDao().allMessagingBindings()
            val semNome = semNomeParaOCelular(conversas)
            val peloNome = acertosDeBloqueio(db, conversas).tambemBloqueadas.size
            val resumo = gravarParaLevar(alvo)
            var atencao = if (resumo.supportsRestore) {
                ""
            } else {
                " Atenção: ela passa do limite de tamanho e não pode ser restaurada. Guarde só para consulta."
            }
            if (semNome > 0) atencao += " Atenção: bloqueados sem nome salvo: $semNome. No celular eles não continuam bloqueados."
            if (peloNome == 1) atencao += " Atenção: 1 conversa com o mesmo nome de uma bloqueada também vai bloqueada na cópia."
            if (peloNome > 1) {
                atencao += " Atenção: $peloNome conversas com o mesmo nome de uma bloqueada também vão bloqueadas na cópia."
            }
            RespostaDaCopia(true, "Cópia guardada em: ${alvo.path}$atencao")
        } catch (cancelada: CancellationException) {
            relancarSeFoiQuemPediu()
            RespostaDaCopia(false, NAO_FEZ_A_COPIA)
        } catch (_: Exception) {
            RespostaDaCopia(false, NAO_FEZ_A_COPIA)
        } catch (_: OutOfMemoryError) {
            RespostaDaCopia(false, "Faltou memória no computador para fazer a cópia. Feche outros programas e tente de novo.")
        }
    }

    /**
     * A pasta do programa inteira, em qualquer nível e menos [pastaDasCopias]: desinstalar apaga. E a dos dados, onde um nome
     * errado apagaria o banco ou os ajustes. Cada caminho é resolvido uma vez só: em pasta de rede que caiu, cada consulta
     * ao destino demora.
     */
    private fun destinoRecusado(destino: File): Boolean {
        // Pasta que não existe não recebe arquivo: a gravação falha sozinha.
        val real = caminhoReal(destino) ?: return false
        if (real == caminhoReal(pastaDeDados)) return true
        val programa = caminhoReal(pastaDoPrograma) ?: return false
        if (!real.startsWith(programa)) return false
        val copias = caminhoReal(pastaDasCopias)
        return copias == null || !real.startsWith(copias)
    }

    /** O Windows só pergunta antes de trocar o nome que a pessoa digitou: completando o ".json" aqui, não se troca nada. */
    private fun comExtensao(destino: File): File {
        if (destino.name.endsWith(".json", ignoreCase = true)) return destino
        return generateSequence(1) { it + 1 }
            .map { File(destino.path + if (it == 1) ".json" else " ($it).json") }
            .first { !it.exists() }
    }

    /** Nulo quando o arquivo serve; senão o motivo. Não muda nada. */
    suspend fun conferir(arquivo: File): String? = withContext(Dispatchers.IO) {
        try {
            ler(arquivo)
            null
        } catch (erro: BackupValidationException) {
            recusa(motivo(erro), pausou = false)
        }
    }

    /**
     * Tudo ou nada. Na ordem: confere o arquivo (se não serve, nada é tocado), pausa e para o robô, guarda uma cópia do que
     * havia e só então troca, numa transação. O robô nunca é religado aqui, nem quando a troca falha.
     */
    suspend fun restaurar(arquivo: File): RespostaDaCopia = withContext(Dispatchers.IO) {
        if (!emCurso.compareAndSet(false, true)) return@withContext RespostaDaCopia(false, "Já há uma restauração em andamento.")
        var pausou = false
        var estavaLigado = false
        var antes: File? = null
        var chegouAGravar = false
        try {
            comAPastaSoNossa {
                val transferencia = transferencia()
                val conclusao = validateAndRestoreWithCompletion(
                    prepare = {
                        val validada = ler(arquivo)
                        val ajustes = MessagingSettings(context)
                        // A mesma conta do robô: a pausa pelo limite da hora volta sozinha, então conta como ligado.
                        estavaLigado = ajustes.operationalEnabled && (!ajustes.paused || ajustes.pausedOnlyForHourlyLimit())
                        ajustes.paused = true
                        pausou = true
                        // Antes da trava de manutenção: o robô pode precisar dela para terminar o que está fazendo.
                        val parou = withTimeoutOrNull(ESPERA_DO_ROBO_MS) { robo.pararEEsperar() }
                        if (parou != true) throw Recusada(ROBO_NAO_PAROU)
                        validada
                    },
                    pauseBeforeWrite = {},
                    restore = { validada ->
                        antes = guardarOQueHavia()
                        transferencia.restoreValidated(validada, context) {
                            tirarMarcadoresDaqui(validada)
                            antesDeGravar()
                            chegouAGravar = true
                        }
                    },
                    clearPreferences = ::esquecerOQueORoboLembrava,
                )
                db.invalidationTracker.refreshAsync()
                val guardada = requireNotNull(antes)
                RespostaDaCopia(true, sucesso(conclusao, guardada), guardada)
            }
        } catch (cancelada: CancellationException) {
            relancarSeFoiQuemPediu()
            // Depois do último passo não dá para saber se a troca ficou gravada: não se promete nem uma coisa nem outra.
            val mensagem = if (chegouAGravar) {
                "Não deu para confirmar a restauração. Abra o programa de novo e confira os dados antes de ligar o robô. " +
                    "O que havia antes está em: ${antes?.path}"
            } else {
                recusa("Não deu para restaurar.", pausou, estavaLigado)
            }
            RespostaDaCopia(false, mensagem, antes)
        } catch (erro: BackupValidationException) {
            RespostaDaCopia(false, recusa(motivo(erro), pausou, estavaLigado))
        } catch (erro: Recusada) {
            RespostaDaCopia(false, recusa(erro.message.orEmpty(), pausou, estavaLigado))
        } catch (_: Exception) {
            RespostaDaCopia(false, recusa("Não deu para restaurar.", pausou, estavaLigado))
        } finally {
            emCurso.set(false)
        }
    }

    /** Uma por dia, as 7 últimas. Banco sem nada não gera cópia: sete cópias vazias empurrariam as boas para fora. */
    suspend fun copiaDoDia(): File? = withContext(Dispatchers.IO) {
        try {
            guardarADoDia()
        } catch (cancelada: CancellationException) {
            relancarSeFoiQuemPediu()
            // Como erro comum, para o cartão avisar e a próxima hora tentar de novo.
            throw IllegalStateException("O banco fechou durante a cópia do dia.", cancelada)
        }
    }

    private suspend fun guardarADoDia(): File? {
        // Roda ao abrir o programa: antes de tudo, o que um desligamento ou um arquivo preso deixou para trás.
        apagarTemporarios(TEMPORARIO) { it !in temporariosEmUso }
        if (db.dao().hasAnyBusinessData() == 0) return null
        val pasta = pastaDasCopias.apply { mkdirs() }
        val hoje = File(pasta, "automatica-${agora().toLocalDate()}.json")
        if (!hoje.exists()) gravarParaLevar(hoje)
        val arquivos = pasta.listFiles().orEmpty()
        arquivos.filter { NOME_DE_AUTOMATICA.matches(it.name) }.sortedByDescending { it.name }
            .drop(AUTOMATICAS_GUARDADAS).forEach { it.delete() }
        // Sobra de um desligamento no meio da escrita.
        arquivos.filter { PARCIAL in it.name && System.currentTimeMillis() - it.lastModified() > UM_DIA_MS }.forEach { it.delete() }
        return hoje
    }

    private fun ler(arquivo: File): LocalDataTransfer.ValidatedBackup = try {
        arquivo.inputStream().use { transferencia().validateBackupStream(it) }
    } catch (erro: IOException) {
        throw BackupValidationException(BackupValidationError.READ_FAILED, cause = erro)
    } catch (erro: SecurityException) {
        throw BackupValidationException(BackupValidationError.READ_FAILED, cause = erro)
    }

    /** Escreve ao lado e só troca no fim: o arquivo que já existia fica inteiro se algo falhar. */
    private suspend fun gravarEm(alvo: File, banco: AppDatabase = db): LocalDataTransfer.ExportSummary {
        val parcial = File.createTempFile("barberflow-", PARCIAL, alvo.parentFile)
        try {
            val resumo = FileOutputStream(parcial).use { saida ->
                transferencia(banco).exportToStream(saida, context).also { saida.channel.force(true) }
            }
            trocar(parcial, alvo)
            return resumo
        } finally {
            parcial.delete()
        }
    }

    private suspend fun trocar(parcial: File, alvo: File) {
        var tentativa = 1
        while (true) {
            try {
                try {
                    Files.move(parcial.toPath(), alvo.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(parcial.toPath(), alvo.toPath(), REPLACE_EXISTING)
                }
                return
            } catch (preso: AccessDeniedException) {
                // No Windows o antivírus segura um arquivo por instantes.
                if (tentativa++ >= 20) throw preso
                delay(25)
            }
        }
    }

    private suspend fun guardarOQueHavia(): File = try {
        val pasta = pastaDasCopias.apply { mkdirs() }
        check(pasta.isDirectory)
        val carimbo = agora().format(DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss"))
        val alvo = generateSequence(1) { it + 1 }
            .map { File(pasta, "antes-de-restaurar-$carimbo${if (it == 1) "" else "-$it"}.json") }
            .first { !it.exists() }
        check(gravarEm(alvo).supportsRestore)
        // Só vale como cópia se der para voltar com ela.
        ler(alvo)
        alvo
    } catch (cancelada: CancellationException) {
        relancarSeFoiQuemPediu()
        throw Recusada(SEM_COPIA_DE_ANTES)
    } catch (_: Exception) {
        throw Recusada(SEM_COPIA_DE_ANTES)
    }

    /** Depois de trocar os dados: a segurança e a memória do robô falavam da agenda antiga. A ativação não mora aqui. */
    private fun esquecerOQueORoboLembrava() {
        try {
            MessagingSettings(context).clearLocalData()
        } finally {
            check(context.getSharedPreferences(ESTADO_DA_LIGACAO, Context.MODE_PRIVATE).edit().clear().commit())
        }
    }

    private suspend fun <T> comAPastaSoNossa(bloco: suspend () -> T): T =
        RandomAccessFile(File(pastaDeDados, TRAVA_DA_PASTA), "rw").use { arquivo ->
            val trava = try {
                arquivo.channel.tryLock() ?: throw Recusada(OUTRO_PROGRAMA)
            } catch (_: OverlappingFileLockException) {
                // Quem segura é este mesmo programa.
                null
            }
            try {
                bloco()
            } finally {
                trava?.release()
            }
        }

    /**
     * A cópia que a pessoa pode levar para o celular (a manual e a do dia). Lá a conversa é o contato e aqui é o nome, então
     * um bloqueio daqui não chegaria lá sozinho, e o cliente que o dono ligou à conversa daqui precisa levar a de lá de
     * volta. Os acertos vão numa cópia temporária do banco, NUNCA no banco em uso.
     */
    private suspend fun gravarParaLevar(alvo: File): LocalDataTransfer.ExportSummary {
        if (!temConversaTrocada(db) && acertosDeBloqueio(db, db.clientesDao().allMessagingBindings()).vazios) return gravarEm(alvo)
        val temporario = File(pastaDasCopias.apply { mkdirs() }, "$TEMPORARIO${UUID.randomUUID()}$PARCIAL")
        temporariosEmUso.add(temporario.name)
        try {
            // Uma foto inteira e de um instante só, feita pelo próprio SQLite.
            BundledSQLiteDriver().open(arquivoDoBanco(db).path).use { conexao ->
                conexao.prepare("PRAGMA busy_timeout = 5000").use { it.step() }
                conexao.prepare("VACUUM INTO ?").use {
                    it.bindText(1, temporario.path)
                    it.step()
                }
            }
            depoisDaFoto(temporario)
            // Sem o arquivo o Room criaria um banco vazio, e a cópia vazia passaria por boa.
            check(temporario.isFile) { "a foto do banco sumiu" }
            val copia = AppDatabase.open(temporario)
            try {
                // Antes dos bloqueios: a conversa que volta também precisa ser vista por eles.
                devolverConversasDoCelular(copia)
                val acertos = acertosDeBloqueio(copia, copia.clientesDao().allMessagingBindings())
                acertos.apagar.forEach { copia.clientesDao().deleteMessagingBinding(it) }
                acertos.gravar.forEach { copia.dao().saveMessagingBinding(it) }
                // Com a hora escolhida lá, e não com `gravarEscolhaDoDono`, que a poria acima de qualquer desbloqueio do celular.
                acertos.marcas.forEach { gravarMarcaComHora(copia.dao(), it.eventKey, it.receivedAt) }
                return gravarEm(alvo, copia)
            } finally {
                copia.close()
            }
        } finally {
            // O banco temporário e o que o SQLite e o Room criam ao lado dele.
            apagarTemporarios(temporario.name) { true }
            temporariosEmUso.remove(temporario.name)
        }
    }

    /** O antivírus do Windows segura um arquivo recém-escrito por instantes: insiste antes de deixar para a próxima abertura. */
    private fun apagarTemporarios(comeco: String, pode: (String) -> Boolean) {
        repeat(TENTATIVAS_DE_APAGAR) {
            val presos = pastaDasCopias.listFiles().orEmpty()
                // Só o que é nosso: a pessoa pode guardar um "banco-temporario-x.json" nesta pasta.
                .filter { it.name.startsWith(comeco) && PARCIAL in it.name && pode(it.name.substringBefore(PARCIAL) + PARCIAL) }
                .filter { !it.delete() && it.exists() }
            if (presos.isEmpty()) return
            Thread.sleep(50)
        }
    }

    private class Acertos(
        val apagar: List<String>,
        val tambemBloqueadas: List<MessagingBindingEntity>,
        val marcadores: List<MessagingBindingEntity>,
        val marcas: List<InboundEventEntity>,
    ) {
        val gravar: List<MessagingBindingEntity> get() = tambemBloqueadas + marcadores
        val vazios: Boolean get() = apagar.isEmpty() && gravar.isEmpty()
    }

    private fun nasceuAqui(conversa: MessagingBindingEntity) = conversa.conversationId == identidadeDoAviso(conversa.displayLabel)

    /** "Conversa" é o rótulo que o app inventa quando não sabe o nome: não identifica ninguém. */
    private fun temNome(rotulo: String) = contactNameKey(rotulo).let { it.isNotBlank() && it != "conversa" }

    /**
     * Para a cópia: mesmo nome, ou mesmo final de telefone. Aqui o "~" conta (quem o tem não está nos contatos e pode ser
     * outra pessoa); a guarda do robô é mais larga porque lá errar para o lado de calar não muda nenhum dado.
     */
    private fun mesmoRotulo(um: String, outro: String): Boolean {
        if (!temNome(um)) return false
        if (contactNameKey(um) == contactNameKey(outro)) return true
        val telefone = finalDoTelefone(um) ?: return false
        return telefone == finalDoTelefone(outro)
    }

    private fun marcadorPorNome(rotulo: String) = preBlockId("pc-nome:" + contactNameKey(rotulo))

    /** O "bloquear antes de escrever" que este programa põe nas cópias (ver [acertosDeBloqueio]). */
    private fun marcadorDaqui(conversa: MessagingBindingEntity) =
        isContactPreBlock(conversa) && conversa.conversationId == marcadorPorNome(conversa.displayLabel)

    /**
     * Só o que foi bloqueado AQUI precisa de acerto; o que veio bloqueado do celular já é reconhecido lá.
     * 1) Conversa livre com o mesmo nome sai bloqueada: o celular que já a conhece não a responde.
     * 2) O bloqueio ganha o "bloquear antes de escrever" do próprio app, que o celular honra pelo nome. Um marcador antigo só
     *    sai quando a conversa dele está aqui para dizer se continua bloqueada.
     * 3) O marcador vai com `marcado:` (a hora do bloqueio) e com a marca `junto:` da conversa daqui: sem a primeira, um
     *    desbloqueio antigo do celular o venceria; sem a segunda, desbloquear a conversa lá o deixaria bloqueando pelo nome.
     *
     * Entre um bloqueio daqui e um desbloqueio feito no celular (`solta:`) vence o mais novo. A hora do bloqueio é o
     * `marcado:` da conversa (o gatilho de `AberturaDoBanco`) ou o do marcador que voltou numa cópia, o mais novo. Sem
     * nenhum (bloqueio anterior ao gatilho, ou conversa que já nasceu bloqueada), a última mensagem da pessoa. A hora da
     * cópia não serve, porque faria um bloqueio velho vencer um desbloqueio mais novo.
     */
    private suspend fun acertosDeBloqueio(banco: AppDatabase, conversas: List<MessagingBindingEntity>): Acertos {
        val dao = banco.dao()
        val ids = conversas.mapTo(HashSet()) { it.conversationId }
        val daqui = conversas.filter { it.blocked && !isContactPreBlock(it) && nasceuAqui(it) }
        val velhos = conversas.filter { marcadorDaqui(it) && identidadeDoAviso(it.displayLabel) in ids }
        val bloqueadaEm = daqui.associate {
            val gravadas = listOfNotNull(
                dao.inboundEventAt(marcadoEventKey(it.conversationId)),
                dao.inboundEventAt(marcadoEventKey(marcadorPorNome(it.displayLabel))),
            )
            it.conversationId to (gravadas.maxOrNull() ?: it.lastSeenAt)
        }
        val tambemBloqueadas = conversas.filter { livre ->
            if (livre.blocked) return@filter false
            val solta = dao.inboundEventAt(soltaEventKey(livre.conversationId))
            daqui.any {
                mesmoRotulo(it.displayLabel, livre.displayLabel) && (solta == null || bloqueadaEm.getValue(it.conversationId) > solta)
            }
        }.map { it.copy(blocked = true, paused = true, pausedAt = 0) }
        val porMarcador = daqui.filter { isMatchableLabel(it.displayLabel) }.groupBy { marcadorPorNome(it.displayLabel) }
        val marcadores = porMarcador.map { (id, suas) ->
            MessagingBindingEntity(
                conversationId = id,
                displayLabel = suas.first().displayLabel,
                // Sem cliente: a conversa daqui já está ligada a ele, e um cliente não fica com duas.
                clientId = null,
                paused = true,
                lastSeenAt = 0,
                blocked = true,
            )
        }
        val marcas = porMarcador.flatMap { (id, suas) ->
            // A mesma hora nas duas: o Desbloquear do celular só aceita `junto:` que não seja mais nova que o `marcado:`.
            val hora = suas.maxOf { bloqueadaEm.getValue(it.conversationId) }
            listOf(InboundEventEntity(marcadoEventKey(id), hora)) +
                suas.map { InboundEventEntity(juntoEventKey(id, it.conversationId), hora) }
        }
        return Acertos(velhos.map { it.conversationId }, tambemBloqueadas, marcadores, marcas)
    }

    /** Bloqueadas aqui que o celular não tem como reconhecer: sem nome salvo, e sem conversa de lá com o mesmo número. */
    private fun semNomeParaOCelular(conversas: List<MessagingBindingEntity>): Int = conversas.count { bloqueada ->
        bloqueada.blocked && !isContactPreBlock(bloqueada) && nasceuAqui(bloqueada) && !isMatchableLabel(bloqueada.displayLabel) &&
            conversas.none { !isContactPreBlock(it) && !nasceuAqui(it) && mesmoRotulo(bloqueada.displayLabel, it.displayLabel) }
    }

    /**
     * Uma cópia feita aqui leva o marcador para o celular. De volta a este computador ele sobra, porque a própria conversa
     * bloqueada veio junto: sai na mesma transação da restauração. Sem a conversa, o marcador é o único bloqueio e fica.
     */
    private fun tirarMarcadoresDaqui(copia: LocalDataTransfer.ValidatedBackup) {
        val bloqueadas = copia.bindings.filter { it.blocked && !isContactPreBlock(it) }.mapTo(HashSet()) { it.conversationId }
        val sobrando = copia.bindings.filter { marcadorDaqui(it) && identidadeDoAviso(it.displayLabel) in bloqueadas }
        // Quem chama não é `suspend`: o contexto da transação da restauração faz estas escritas entrarem nela.
        runBlocking(contextoDaTransacaoNoFio(db)) {
            sobrando.forEach {
                val chave = marcadoEventKey(it.conversationId)
                val hora = db.dao().inboundEventAt(chave)
                db.clientesDao().deleteMessagingBinding(it.conversationId)
                // As marcas dele (`marcado:`, `varios:`, `junto:`, `outra:`) saem pela função que o app usa ao apagar um marcador.
                apagarMarcasDoMarcador(db.dao(), it.conversationId)
                // A hora do bloqueio fica: pode ser a única prova de quando foi, e a próxima cópia a leva de volta.
                if (hora != null) db.dao().insertEvent(InboundEventEntity(chave, hora))
            }
        }
    }

    private suspend fun sucesso(conclusao: RestoreCompletion, guardada: File): String = buildString {
        append("Cópia restaurada. O robô ficou desligado e não volta sozinho.")
        append(" O que havia antes ficou guardado em: ${guardada.path}")
        if (conclusao == RestoreCompletion.PREFERENCES_CLEANUP_PENDING) {
            append(" Não deu para limpar os ajustes antigos do robô.")
        }
        val bloqueadas = runCatching { db.clientesDao().allMessagingBindings() }.getOrDefault(emptyList())
            .filter { it.blocked && !isContactPreBlock(it) }
        if (bloqueadas.isNotEmpty()) {
            append(" Conversas bloqueadas: ${bloqueadas.size}. Aqui o robô as reconhece pelo nome: confira antes de ligar.")
            val semNome = bloqueadas.count { it.displayLabel.isBlank() || it.displayLabel == "Conversa" }
            if (semNome > 0) append(" Sem nome, que ele não reconhece: $semNome.")
        }
    }

    private fun motivo(erro: BackupValidationException): String =
        if (erro.error == BackupValidationError.OUT_OF_MEMORY) {
            "Faltou memória no computador para restaurar esta cópia. Feche outros programas e tente de novo."
        } else {
            erro.userMessage
        }

    /** [estavaLigado]: só então se fala do robô; quem já o tinha desligado não precisa ouvir que ele ficou assim. */
    private fun recusa(motivo: String, pausou: Boolean, estavaLigado: Boolean = false): String =
        motivo.removeSuffix(" Nada foi alterado.") + when {
            !pausou -> " Nada foi alterado."
            estavaLigado -> " Os dados não mudaram. $ROBO_FICOU_DESLIGADO"
            else -> " Os dados não mudaram."
        }
}
