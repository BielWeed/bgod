// A entrada de verdade: abre o banco do usuário, que fica, e entrega o robô à janela. A prova (prova/AbrirProva.kt) continua
// à parte, com banco de exemplo em pasta temporária. O robô nasce desligado.
package principal

import android.content.Context
import androidx.activity.compose.PilhaDeVoltar
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import ativacao.AtivacaoNoComputador
import ativacao.RecusaDoRobo
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.messaging.MessagingSettings
import com.barberflow.app.messaging.usarRobo
import java.io.File
import javax.swing.JOptionPane
import kotlin.system.exitProcess
import kotlinx.coroutines.runBlocking
import ligacao.ARQUIVO_DAS_ESCOLHAS
import ligacao.ARQUIVO_DA_LIGACAO
import ligacao.Ativacao
import ligacao.AvisoDeMesmoNome
import ligacao.Energia
import ligacao.EnergiaDoWindows
import ligacao.Licenca
import ligacao.MotorDoRobo
import ligacao.TravaDaPasta
import ligacao.TravaDoComputador
import plataforma.AbrirComOWindows
import plataforma.PonteDosAvisos
import plataforma.pastaDaBarbearia
import plataforma.ponteInstalada
import telas.ConferenciaDosAvisos
import telas.ESPERA_MAXIMA_AO_FECHAR_MS
import telas.InstalacaoDeVerdade
import telas.JanelaDoBarberFlow
import telas.TALVEZ_NAO_SALVOU
import telas.WhatsAppDoWindows
import telas.fecharComLimite
import telas.iconeDaJanela
import telas.paraORobo

private const val APP_VIGIADO = "WhatsApp"

internal const val BARBER_JA_ABERTO = "O Barber já está aberto neste computador, ou ainda está fechando. Procure na barra de tarefas."
internal const val BARBER_NAO_ABRIU = "Não deu para abrir os dados do Barber neste computador."
internal const val AINDA_NAO_LIBERADO =
    "Este programa ainda não está liberado para o WhatsApp de verdade. O robô continua desligado. " +
        "Não precisa fazer nada agora."

/**
 * A ativação deste computador no encaixe do robô. [daMaquina] é a MESMA que vai para a janela: o código colado na tela já
 * vale no próximo Ligar, mas não religa o robô que o plano vencido parou (a tela manda ligar em Instalação). A recusa que
 * passa sozinha (data suspeita, ativação que não deu para ler) é tentada de novo.
 */
internal fun ativacaoDoRobo(daMaquina: AtivacaoNoComputador): Ativacao = Ativacao(
    podeLigar = {
        val resposta = daMaquina.podeLigarORobo()
        val passaSozinha = resposta.recusa == RecusaDoRobo.DATA_SUSPEITA || resposta.recusa == RecusaDoRobo.SEM_LEITURA
        Licenca(resposta.pode, resposta.motivo, passaSozinha)
    },
    podeResponderAgora = daMaquina::podeResponderAgora,
)

internal data class OpcoesDoBarber(
    val pasta: File,
    /** A `ponte.exe`; nulo quando o programa não a achou. */
    val ponte: File?,
    /** Marcada na montagem ([formaDoPrograma]); quem abre o programa não a muda. */
    val forma: Forma = Forma.TRAVADO,
    /** Ver [marcaDaEscolha]. */
    val marca: String = "",
) {
    /** Travado, o robô não liga. */
    val recusa: String? get() = if (forma == Forma.TRAVADO) AINDA_NAO_LIBERADO else null

    /** Sem `--so`: na versão de teste o robô o acrescenta com o nome escrito na tela, e a ponte travada recusa sem ele. */
    val comandoDaPonte: List<String>?
        get() = ponte?.let { listOf(it.path, APP_VIGIADO) }
}

/**
 * Os dados ficam em `dados`, dentro de [pastaDaBarbearia]: fora da pasta do programa (desinstalar não os leva sem perguntar)
 * e sem seguir o usuário pela rede. A `ponte.exe` é só a que veio no instalador ([ponteInstalada]). Nulo: veio algum
 * argumento, e o programa instalado não aceita nenhum.
 */
internal fun opcoesDoBarber(
    args: Array<String>,
    propriedade: (String) -> String? = System::getProperty,
    ambiente: (String) -> String? = System::getenv,
    forma: Forma = formaDoPrograma(),
    criadaEm: (File) -> Long? = ::criadoEm,
): OpcoesDoBarber? {
    if (args.isNotEmpty()) return null
    val pasta = File(pastaDaBarbearia(ambiente, propriedade("user.home").orEmpty()), "dados")
    val ponte = ponteInstalada(propriedade)
    val marca = marcaDaEscolha(forma, propriedade("jpackage.app-version"), ponte?.let(criadaEm))
    return OpcoesDoBarber(pasta, ponte, forma, marca)
}

/**
 * Trava a pasta, abre banco e ajustes, cria o robô (desligado, ou religado se a dona deixou assim) e mostra a [janela].
 * Quando ela volta: encerra o robô e a ponte, e só então fecha o banco. Se algo não acabou, avisa que a última alteração
 * pode não ter sido salva. Devolve o código de saída.
 */
internal fun abrirBarber(
    opcoes: OpcoesDoBarber,
    avisar: (String) -> Unit,
    /** UMA só, para o robô e para a janela. Sem valor de fábrica: nenhum teste lê a do usuário sem querer. */
    daMaquina: AtivacaoNoComputador,
    energia: Energia = EnergiaDoWindows(),
    pegarTrava: () -> AutoCloseable? = TravaDoComputador::pegar,
    /** Roda o fechamento com prazo; falso: não deu. */
    fecharOBanco: (() -> Unit) -> Boolean = { fecharComLimite(ESPERA_MAXIMA_AO_FECHAR_MS, it) },
    janela: (AppDatabase, Context, MotorDoRobo, AtivacaoNoComputador) -> Unit,
): Int {
    val pasta = try {
        TravaDaPasta.pegar(opcoes.pasta)
    } catch (_: Exception) {
        avisar(BARBER_NAO_ABRIU)
        return 1
    }
    if (pasta == null) {
        avisar(BARBER_JA_ABERTO)
        return 2
    }
    return pasta.use {
        val dados = abrirDados(opcoes.pasta)
        if (dados == null) {
            avisar(BARBER_NAO_ABRIU)
            return@use 1
        }
        val (context, db) = dados
        var parou = true
        var fechou = true
        try {
            val daAtivacao = ativacaoDoRobo(daMaquina)
            val motor = MotorDoRobo(
                db, context, opcoes.comandoDaPonte, daAtivacao,
                energia = energia,
                recusa = opcoes.recusa,
                soUmContato = opcoes.forma == Forma.TESTE,
                marca = opcoes.marca,
                pegarTrava = pegarTrava,
                medir = { File(opcoes.pasta, "provas.txt").appendText("$it\n") },
            )
            usarRobo(context, motor).use {
                try {
                    runBlocking {
                        // A ativação só responde "pode agora" depois de conferida uma vez, mesmo com o robô desligado.
                        runCatching { daAtivacao.podeLigar() }
                        motor.religarSeEscolhido()
                    }
                    janela(db, context, motor, daMaquina)
                } finally {
                    parou = runBlocking { motor.encerrar() }
                }
            }
        } finally {
            // Robô que não acabou pode estar gravando: o banco não se fecha por baixo dele (ele aguenta o programa sair).
            // Gravação da tela que ficou presa não pode deixar o programa rodando sem janela.
            if (parou) {
                fechou = fecharOBanco {
                    try {
                        db.close()
                    } finally {
                        context.close()
                    }
                }
            }
        }
        if (parou && fechou) {
            0
        } else {
            avisar(TALVEZ_NAO_SALVOU)
            1
        }
    }
}

/** Os ajustes e o banco abertos de verdade (o Room só abre o arquivo na primeira consulta); nulo quando não deu. */
private fun abrirDados(pasta: File): Pair<Context, AppDatabase>? {
    var context: Context? = null
    var db: AppDatabase? = null
    return try {
        val ajustes = Context(pasta).also { context = it }
        val banco = AppDatabase.open(File(pasta, "barber-flow.db")).also { db = it }
        MessagingSettings(ajustes)
        // Os arquivos do robô também: ilegíveis, o programa avisa que não abriu em vez de cair depois.
        ajustes.getSharedPreferences(ARQUIVO_DA_LIGACAO, Context.MODE_PRIVATE)
        ajustes.getSharedPreferences(ARQUIVO_DAS_ESCOLHAS, Context.MODE_PRIVATE)
        runBlocking { banco.dao().inboundEventCount("") }
        ajustes to banco
    } catch (_: Exception) {
        runCatching { db?.close() }
        runCatching { context?.close() }
        null
    }
}

private fun janelaDoBarber(
    db: AppDatabase,
    context: Context,
    motor: MotorDoRobo,
    daMaquina: AtivacaoNoComputador,
    tituloDaForma: String,
) {
    val instalacao = InstalacaoDeVerdade(
        motor, WhatsAppDoWindows(), comOWindows = AbrirComOWindows(), mesmoNome = AvisoDeMesmoNome(db, context),
        conferencia = ConferenciaDosAvisos(PonteDosAvisos(ponteInstalada()?.let { listOf(it.path) })),
    )
    val antesDeRestaurar = paraORobo(motor)
    val pilha = PilhaDeVoltar()
    application(exitProcessOnExit = false) {
        JanelaDoBarberFlow(
            db, context, pilha,
            robo = antesDeRestaurar,
            estado = rememberWindowState(size = DpSize(1280.dp, 800.dp)),
            titulo = tituloDaForma,
            aoFechar = ::exitApplication,
            icone = iconeDaJanela(),
            instalacao = instalacao,
            ativacao = daMaquina,
        )
    }
}

private fun mostrar(frase: String) = JOptionPane.showMessageDialog(null, frase, "Barber Flow", JOptionPane.INFORMATION_MESSAGE)

fun main(args: Array<String>) {
    val opcoes = opcoesDoBarber(args)
    if (opcoes == null) {
        mostrar(BARBER_NAO_ABRIU)
        exitProcess(64)
    }
    // Sai à força: uma linha de execução presa não pode deixar o programa sem janela e com a pasta travada.
    val titulo = tituloDaJanela(opcoes.forma)
    exitProcess(
        abrirBarber(opcoes, ::mostrar, AtivacaoNoComputador.doUsuario) { db, context, motor, daMaquina ->
            janelaDoBarber(db, context, motor, daMaquina, titulo)
        },
    )
}
