// Cópia de segurança e restauração no computador. O arquivo é o do celular: quem lê e escreve é o `LocalDataTransfer` do app.
package telas

import android.content.Context
import com.barberflow.app.BackupValidationError
import com.barberflow.app.BackupValidationException
import com.barberflow.app.LocalDataTransfer
import com.barberflow.app.RestoreCompletion
import com.barberflow.app.arquivoDoBanco
import com.barberflow.app.contatos.contactNameKey
import com.barberflow.app.contatos.isContactPreBlock
import com.barberflow.app.contatos.isMatchableLabel
import com.barberflow.app.contatos.preBlockId
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.DataMaintenanceLock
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
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import ligacao.identidadeDoAviso

internal const val NOME_DA_COPIA = "barber-flow-dados.json"
internal const val PASTA_DAS_COPIAS = "copias"
private const val AUTOMATICAS_GUARDADAS = 7
private val NOME_DE_AUTOMATICA = Regex("""automatica-\d{4}-\d{2}-\d{2}\.json""")
private const val PARCIAL = ".parcial"
private const val UM_DIA_MS = 24 * 60 * 60 * 1000L

/** O mesmo arquivo de estado que `ligacao/Principal.kt` entrega ao robô. */
private const val ESTADO_DA_LIGACAO = "ligacao"

/** A mesma trava de pasta que o programa do robô segura (`ligacao/Principal.kt`). */
private const val TRAVA_DA_PASTA = "barberflow.lock"

/** Um envio em curso pode levar 90 s para dizer o que aconteceu. */
private const val ESPERA_DO_ROBO_MS = 120_000L

private const val OUTRO_PROGRAMA = "Os dados estão abertos em outro programa. Feche o robô antes de restaurar."
private const val ROBO_NAO_PAROU = "Não deu para parar o robô."
private const val SEM_COPIA_DE_ANTES = "Não deu para guardar antes uma cópia do que há neste computador."

/** A frente do robô entrega a função dela. Só volta quando nada mais está sendo enviado nem gravado; se não der, falha. */
internal fun interface ParaORobo {
    suspend fun pararEEsperar()
}

internal data class RespostaDaCopia(val deuCerto: Boolean, val mensagem: String, val copiaDeAntes: File? = null)

private class Recusada(message: String) : Exception(message)

internal class CopiaDeSeguranca(
    private val db: AppDatabase,
    private val context: Context,
    private val agora: () -> ZonedDateTime = { ZonedDateTime.now() },
    private val robo: ParaORobo = ParaORobo {},
    /** Só para teste: roda com os dados novos escritos e ainda não confirmados. */
    private val antesDeGravar: () -> Unit = {},
) {
    private val pastaDeDados: File by lazy { requireNotNull(arquivoDoBanco(db).canonicalFile.parentFile) }
    val pastaDasCopias: File get() = File(pastaDeDados, PASTA_DAS_COPIAS)

    private val emCurso = AtomicBoolean(false)

    /** Enquanto for verdadeiro o X da janela espera, sem prazo. */
    val restaurando: Boolean get() = emCurso.get()

    private fun transferencia() = LocalDataTransfer(db, context = context)

    suspend fun fazerCopia(destino: File): RespostaDaCopia = withContext(Dispatchers.IO) {
        try {
            val alvo = comExtensao(destino).canonicalFile
            // Ali ficam o banco e os ajustes: um nome errado apagaria um deles.
            if (alvo.parentFile == pastaDeDados) return@withContext RespostaDaCopia(false, "Escolha outra pasta. Esta é a dos dados do programa.")
            val resumo = comBloqueiosPorNome { gravarEm(alvo) }
            val atencao = if (resumo.supportsRestore) {
                ""
            } else {
                " Atenção: ela passa do limite de tamanho e não pode ser restaurada. Guarde só para consulta."
            }
            RespostaDaCopia(true, "Cópia guardada em: ${alvo.path}$atencao")
        } catch (cancelada: CancellationException) {
            throw cancelada
        } catch (_: Exception) {
            RespostaDaCopia(false, "Não deu para fazer a cópia. Tente outra pasta.")
        } catch (_: OutOfMemoryError) {
            RespostaDaCopia(false, "Faltou memória no computador para fazer a cópia. Feche outros programas e tente de novo.")
        }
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
        var antes: File? = null
        try {
            comAPastaSoNossa {
                val transferencia = transferencia()
                val conclusao = validateAndRestoreWithCompletion(
                    prepare = {
                        val validada = ler(arquivo)
                        MessagingSettings(context).paused = true
                        pausou = true
                        // Antes da trava de manutenção: o robô pode precisar dela para terminar o que está fazendo.
                        withTimeoutOrNull(ESPERA_DO_ROBO_MS) { robo.pararEEsperar() } ?: throw Recusada(ROBO_NAO_PAROU)
                        validada
                    },
                    pauseBeforeWrite = {},
                    restore = { validada ->
                        antes = guardarOQueHavia()
                        transferencia.restoreValidated(validada, context, antesDeGravar)
                    },
                    clearPreferences = ::esquecerOQueORoboLembrava,
                )
                db.invalidationTracker.refreshAsync()
                val guardada = requireNotNull(antes)
                RespostaDaCopia(true, sucesso(conclusao, guardada), guardada)
            }
        } catch (cancelada: CancellationException) {
            throw cancelada
        } catch (erro: BackupValidationException) {
            RespostaDaCopia(false, recusa(motivo(erro), pausou))
        } catch (erro: Recusada) {
            RespostaDaCopia(false, recusa(erro.message.orEmpty(), pausou))
        } catch (_: Exception) {
            RespostaDaCopia(false, recusa("Não deu para restaurar.", pausou))
        } finally {
            emCurso.set(false)
        }
    }

    /** Uma por dia, as 7 últimas. Banco sem nada não gera cópia: sete cópias vazias empurrariam as boas para fora. */
    suspend fun copiaDoDia(): File? = withContext(Dispatchers.IO) {
        if (db.dao().hasAnyBusinessData() == 0) return@withContext null
        val pasta = pastaDasCopias.apply { mkdirs() }
        val hoje = File(pasta, "automatica-${agora().toLocalDate()}.json")
        // Sob a trava do processamento: nunca junto com uma restauração, que troca as conversas por baixo. Ocupado: fica para depois.
        if (!hoje.exists()) {
            DataMaintenanceLock.withProcessingIfIdle { comBloqueiosPorNome { gravarEm(hoje) } } ?: return@withContext null
        }
        val arquivos = pasta.listFiles().orEmpty()
        arquivos.filter { NOME_DE_AUTOMATICA.matches(it.name) }.sortedByDescending { it.name }
            .drop(AUTOMATICAS_GUARDADAS).forEach { it.delete() }
        // Sobra de um desligamento no meio da escrita.
        arquivos.filter { it.name.endsWith(PARCIAL) && System.currentTimeMillis() - it.lastModified() > UM_DIA_MS }.forEach { it.delete() }
        hoje
    }

    private fun ler(arquivo: File): LocalDataTransfer.ValidatedBackup = try {
        arquivo.inputStream().use { transferencia().validateBackupStream(it) }
    } catch (erro: IOException) {
        throw BackupValidationException(BackupValidationError.READ_FAILED, cause = erro)
    } catch (erro: SecurityException) {
        throw BackupValidationException(BackupValidationError.READ_FAILED, cause = erro)
    }

    /** Escreve ao lado e só troca no fim: o arquivo que já existia fica inteiro se algo falhar. */
    private suspend fun gravarEm(alvo: File): LocalDataTransfer.ExportSummary {
        val parcial = File.createTempFile("barberflow-", PARCIAL, alvo.parentFile)
        try {
            val resumo = FileOutputStream(parcial).use { saida ->
                transferencia().exportToStream(saida, context).also { saida.channel.force(true) }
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
        throw cancelada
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
     * Um bloqueio feito AQUI fica num identificador que o celular nunca vê (lá é o contato, aqui é o nome). Enquanto a cópia
     * é escrita, cada um ganha o "bloquear antes de escrever" do próprio app, que o celular honra pelo nome. Sai em seguida.
     */
    private suspend fun <T> comBloqueiosPorNome(bloco: suspend () -> T): T {
        val conversas = db.clientesDao().allMessagingBindings()
        val jaHa = conversas.mapTo(HashSet()) { it.conversationId }
        val marcadores = conversas
            .filter { it.blocked && !isContactPreBlock(it) && it.conversationId == identidadeDoAviso(it.displayLabel) }
            .filter { isMatchableLabel(it.displayLabel) }
            .map {
                MessagingBindingEntity(
                    conversationId = preBlockId(contactNameKey(it.displayLabel)),
                    displayLabel = it.displayLabel,
                    // Sem cliente: a conversa daqui já está ligada a ele, e um cliente não fica com duas.
                    clientId = null,
                    paused = true,
                    lastSeenAt = 0,
                    automationSince = 0,
                    lastProcessedAt = 0,
                    blocked = true,
                    invalidStreak = 0,
                    pausedAt = 0,
                )
            }
            .distinctBy { it.conversationId }
            .filter { it.conversationId !in jaHa }
        try {
            marcadores.forEach { db.dao().saveMessagingBinding(it) }
            return bloco()
        } finally {
            withContext(NonCancellable) { marcadores.forEach { db.clientesDao().deleteMessagingBinding(it.conversationId) } }
        }
    }

    private suspend fun sucesso(conclusao: RestoreCompletion, guardada: File): String = buildString {
        append("Cópia restaurada. O robô ficou pausado e não volta sozinho.")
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

    private fun recusa(motivo: String, pausou: Boolean): String = motivo.removeSuffix(" Nada foi alterado.") +
        if (pausou) " Os dados não mudaram. O robô ficou pausado." else " Nada foi alterado."
}
