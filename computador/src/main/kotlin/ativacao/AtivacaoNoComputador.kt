// Ativação do programa do computador: o MESMO controlador, verificador e arquivos do celular (compilados daqui), com o
// que muda no Windows: de onde vem o código do aparelho, em que pasta a ativação fica e o relógio de "ligado há quanto
// tempo". Sem servidor e sem rede.
package ativacao

import com.barberflow.app.activation.ActivationController
import com.barberflow.app.activation.ActivationProblem
import com.barberflow.app.activation.ActivationView
import com.barberflow.app.activation.FileActivationClockStore
import com.barberflow.app.activation.FileActivationStore
import com.barberflow.app.licensing.LicenseVerifier
import com.barberflow.licensing.DeviceCode
import java.io.File
import java.security.KeyFactory
import java.security.PublicKey
import java.security.spec.X509EncodedKeySpec
import java.time.Instant
import java.util.Base64
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** A resposta para "pode ligar o robô?". [motivo] é a frase para mostrar ao dono; nulo quando pode. */
data class LicencaDoRobo(val pode: Boolean, val motivo: String?)

const val MOTIVO_NAO_ATIVADO = "Este computador ainda não foi ativado."
const val MOTIVO_TESTE_ACABOU = "Seu teste acabou. O robô fica desligado até ativar."
const val MOTIVO_PLANO_ACABOU = "Seu plano acabou. O robô fica desligado até ativar."
const val MOTIVO_DE_OUTRO_APARELHO = "A ativação guardada é de outro aparelho. Peça um código para este computador."
const val MOTIVO_CODIGO_NAO_VALE = "A ativação guardada não vale. Cole o código de ativação de novo."
const val MOTIVO_SEM_LEITURA = "Não deu para ler a ativação deste computador. Cole o código de ativação de novo."
const val MOTIVO_SEM_CODIGO_DO_COMPUTADOR = "Não deu para ler o código deste computador."

/**
 * Entra na conta do código do computador no lugar do nome do pacote do celular: o código de um nunca é o do outro, então
 * um código de ativação vendido para o celular não abre o computador, nem o contrário.
 */
private const val NOME_DO_PROGRAMA = "com.barberflow.app.computador"

/** O código do aparelho sai do identificador da máquina; vazio ou de um caractere só não identifica ninguém. */
internal fun idDoComputador(identificador: String?): UUID? {
    val texto = identificador?.trim().orEmpty()
    val uteis = texto.filter { it.isLetterOrDigit() }.lowercase(Locale.ROOT)
    if (uteis.isEmpty() || uteis.all { it == uteis[0] }) return null
    return DeviceCode.deviceIdFor(texto, NOME_DO_PROGRAMA)
}

/**
 * Pasta só da ativação, por usuário do Windows e que não acompanha perfil de rede. Fica FORA da pasta de dados (banco e
 * ajustes) e da pasta do programa: restaurar uma cópia, reinstalar ou desinstalar não a apaga nem a leva a outro lugar.
 */
internal fun pastaDaAtivacao(localAppData: String?, pastaDoUsuario: String): File {
    val base = localAppData?.takeIf { it.isNotBlank() }?.let { File(it) } ?: File(pastaDoUsuario, "AppData/Local")
    return File(base, "BarberFlow-Ativacao")
}

/** Chaves públicas de venda (kid -> SPKI base64). Qualquer coisa errada devolve vazio: nada é liberado. */
internal fun lerChaves(json: String): Map<String, PublicKey> = try {
    require(json.length <= 16_384)
    val valores = JSONObject(json.trimStart('\uFEFF'))
    require(valores.length() in 1..16)
    valores.keys().asSequence().map { it as String }.associateWith { kid ->
        require(kid.length in 1..128)
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(valores.getString(kid))))
    }
} catch (_: Exception) {
    emptyMap()
}

/** O mesmo `android-app/licensing-keys.json` do aplicativo do celular, copiado para dentro do programa pelo build. */
internal fun chavesDoAplicativo(): Map<String, PublicKey> {
    val arquivo = AtivacaoNoComputador::class.java.getResourceAsStream("/licensing-keys.json") ?: return emptyMap()
    return arquivo.use { lerChaves(String(it.readNBytes(16_385), Charsets.UTF_8)) }
}

/** Onde fica a segunda marca do relógio: outra pasta, longe da primeira, para apagar uma não apagar as duas. */
internal fun pastaDaMarcaDoRelogio(appData: String?, pastaDoUsuario: String): File {
    val base = appData?.takeIf { it.isNotBlank() }?.let { File(it) } ?: File(pastaDoUsuario, "AppData/Roaming")
    return File(base, "BarberFlow-Marca")
}

/**
 * A ativação deste computador. Há uma por pasta: a janela e o robô recebem a MESMA ([doUsuario]), para um código colado
 * na tela valer na hora para o robô.
 */
class AtivacaoNoComputador(
    pasta: File,
    pastaDaMarca: File = File(pasta, "marca"),
    private val identificador: IdentificadorDaMaquina = MachineGuidDoWindows(),
    chaves: Map<String, PublicKey> = chavesDoAplicativo(),
    relogio: () -> Instant = Instant::now,
    ligadoHaMs: () -> Long = ::ligadoHaQuantoTempoMs,
) {
    @Volatile private var idLido: UUID? = null

    /** O mesmo controlador do celular. O código do revisor da loja do Google nunca é aceito aqui. */
    val controle: ActivationController = ActivationController(
        store = FileActivationStore(File(pasta, "activation.v1")),
        verifier = LicenseVerifier(chaves),
        // Só o que deu certo fica guardado: uma falha ao ler é tentada de novo.
        deviceId = { idLido ?: idDoComputador(identificador.ler())?.also { idLido = it } },
        clockStore = RelogioEmDoisLugares(
            FileActivationClockStore(File(pasta, "activation-clock.v1")),
            FileActivationClockStore(File(pastaDaMarca, "marca.v1")),
        ),
        acceptReviewCode = false,
        uptime = ligadoHaMs,
        clock = relogio,
    )

    /**
     * Pergunte antes de ligar o robô e de tempos em tempos enquanto ele estiver ligado: é assim que o vencimento o
     * desliga e que o maior instante já visto é anotado (relógio voltado para trás não devolve dias). Nunca lança por
     * falha de leitura: na dúvida a resposta é não.
     */
    suspend fun podeLigarORobo(): LicencaDoRobo = try {
        controle.initialize()
        controle.checkpointClock()
        licencaDe(controle.view())
    } catch (cancelado: CancellationException) {
        throw cancelado
    } catch (_: Exception) {
        LicencaDoRobo(false, MOTIVO_SEM_LEITURA)
    }

    /**
     * Para o robô já ligado perguntar antes de cada resposta: não lê nem grava arquivo, e um plano que vence com ele
     * ligado passa a dar "não" na hora. Só vale depois de [podeLigarORobo]; antes disso é "não".
     */
    fun podeResponderAgora(): Boolean = try {
        controle.view().automationAllowed
    } catch (_: Exception) {
        false
    }

    /** O mesmo que [podeLigarORobo], fora da linha da tela: a janela chama de tempos em tempos para anotar o relógio. */
    suspend fun anotarRelogio() {
        withContext(Dispatchers.IO) { podeLigarORobo() }
    }

    private fun licencaDe(vista: ActivationView): LicencaDoRobo {
        if (vista.automationAllowed) return LicencaDoRobo(true, null)
        val motivo = when (vista.problem) {
            null -> MOTIVO_NAO_ATIVADO
            ActivationProblem.NO_DEVICE_ID -> MOTIVO_SEM_CODIGO_DO_COMPUTADOR
            ActivationProblem.STORAGE -> MOTIVO_SEM_LEITURA
            ActivationProblem.INVALID_CODE -> MOTIVO_CODIGO_NAO_VALE
            ActivationProblem.WRONG_DEVICE -> MOTIVO_DE_OUTRO_APARELHO
            ActivationProblem.TRIAL_EXPIRED -> MOTIVO_TESTE_ACABOU
            ActivationProblem.PAID_EXPIRED -> MOTIVO_PLANO_ACABOU
        }
        return LicencaDoRobo(false, motivo)
    }

    companion object {
        /** A ativação do programa instalado. */
        val doUsuario: AtivacaoNoComputador by lazy {
            val casa = System.getProperty("user.home")
            AtivacaoNoComputador(
                pasta = pastaDaAtivacao(System.getenv("LOCALAPPDATA"), casa),
                pastaDaMarca = pastaDaMarcaDoRelogio(System.getenv("APPDATA"), casa),
            )
        }
    }
}
