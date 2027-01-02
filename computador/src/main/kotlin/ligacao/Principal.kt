package ligacao

import android.content.Context
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.messaging.MessagingSettings
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.OverlappingFileLockException
import kotlin.system.exitProcess
import kotlinx.coroutines.runBlocking

private const val PERMITIR_WHATSAPP = "--permitir-whatsapp-real"
private const val CONTATO_DE_TESTE = "--contato-de-teste"

private const val USO =
    "Uso: --dados <pasta> --app <nome do aplicativo vigiado> [--ligar] [--contato-de-teste <nome exato>] --ponte <comando da ponte>"

private const val SAIDA_USO = 64
private const val SAIDA_JA_ABERTO = 2
private const val SAIDA_SEM_PERMISSAO = 3
private const val SAIDA_PONTE_CAIU = 4

/**
 * O programa do computador: trava a pasta de dados, abre banco e ajustes e roda o robô com a ponte como processo filho.
 * `--ponte` é o último: tudo o que vem depois é o comando, ao qual o programa acrescenta o nome do aplicativo vigiado.
 */
fun main(args: Array<String>) {
    exitProcess(executar(args))
}

internal fun executar(args: Array<String>): Int {
    var pasta: String? = null
    var app: String? = null
    var ligar = false
    var whatsappPermitido = false
    var contato: String? = null
    var ponte = emptyList<String>()
    var i = 0
    while (i < args.size) {
        when (args[i]) {
            "--dados" -> pasta = args.getOrNull(++i)
            "--app" -> app = args.getOrNull(++i)
            "--ligar" -> ligar = true
            PERMITIR_WHATSAPP -> whatsappPermitido = true
            CONTATO_DE_TESTE -> contato = args.getOrNull(++i) ?: ""
            "--ponte" -> {
                ponte = args.drop(i + 1)
                i = args.size
            }
            else -> return recusar(USO)
        }
        i++
    }
    val dados = pasta?.takeIf { it.isNotBlank() } ?: return recusar(USO)
    val vigiado = app?.takeIf { it.isNotBlank() } ?: return recusar(USO)
    if (ponte.isEmpty()) return recusar(USO)
    if (contato?.isBlank() == true) return recusar(USO)
    val somente = contato
    // Também o que vai depois do executável: a ponte antiga vigiava o primeiro nome que recebesse.
    // No WhatsApp de verdade, só com a opção própria E com um único contato de teste.
    if ((ponte.drop(1) + vigiado).any { it.contains("whatsapp", ignoreCase = true) } && (!whatsappPermitido || somente == null)) {
        return recusar("Este programa ainda não está liberado para o WhatsApp de verdade. Nada foi iniciado.")
    }
    val diretorio = File(dados).apply { mkdirs() }
    RandomAccessFile(File(diretorio, "barberflow.lock"), "rw").use { arquivo ->
        val trava = try {
            arquivo.channel.tryLock()
        } catch (_: OverlappingFileLockException) {
            null
        }
        if (trava == null) {
            println("Já existe um Barber aberto nesta pasta. Feche o outro antes de abrir de novo.")
            return SAIDA_JA_ABERTO
        }
        // Outra pasta de dados não basta: dois robôs no mesmo computador responderiam à mesma mensagem.
        val unico = TravaDoComputador.pegar()
        if (unico == null) {
            println("Já há um robô do Barber ligado neste computador. Pare-o antes de abrir outro.")
            return SAIDA_JA_ABERTO
        }
        val contatoNaPonte = if (somente == null) emptyList() else listOf("--so", somente)
        return unico.use { rodar(diretorio, ponte + vigiado + contatoNaPonte, ligar, somente) }
    }
}

private fun recusar(motivo: String): Int {
    println(motivo)
    return SAIDA_USO
}

private fun rodar(diretorio: File, comando: List<String>, ligar: Boolean, somente: String?): Int = Context(diretorio).use { contexto ->
    val ajustes = MessagingSettings(contexto)
    if (ligar) {
        ajustes.operationalEnabled = true
        ajustes.paused = false
    } else if (!ajustes.operationalEnabled || ajustes.paused) {
        println("O robô está desligado ou pausado nesta pasta: ele não vai responder. Para ligar, abra com --ligar.")
    }
    val db = AppDatabase.open(File(diretorio, "barber-flow.db"))
    try {
        // Uma linha por resposta, "tempo resultado", sem nome nem texto.
        val provas = File(diretorio, "provas.txt")
        val fim = runBlocking {
            Robo(
                db, ajustes, contexto.getSharedPreferences("ligacao", Context.MODE_PRIVATE), comando, AvisosNoTerminal,
                somente = somente, medir = { provas.appendText("$it\n") },
            ).rodar()
        }
        when (fim) {
            FimDoRobo.SEM_PERMISSAO -> {
                println(
                    "O Windows não deixa este programa ler os avisos. Abra Configurações > Privacidade e segurança > " +
                        "Notificações, permita o acesso e abra o Barber de novo.",
                )
                SAIDA_SEM_PERMISSAO
            }
            FimDoRobo.PONTE_RECUSOU -> {
                println("A ligação com o Windows recusou este aplicativo. O robô não ligou.")
                SAIDA_USO
            }
            FimDoRobo.PONTE_CAIU -> {
                println("A ligação com o Windows caiu várias vezes seguidas. Reinicie o computador e abra o Barber de novo.")
                SAIDA_PONTE_CAIU
            }
        }
    } finally {
        db.close()
    }
}
