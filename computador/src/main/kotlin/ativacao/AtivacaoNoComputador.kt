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

/**
 * Por que o robô não pode ligar. Quem liga o robô decide pelo TIPO, nunca pela frase: [DATA_SUSPEITA] passa sozinho
 * (data corrigida, ou confirmada depois de algumas horas), então vale tentar de novo em vez de desistir.
 */
enum class RecusaDoRobo(val frase: String) {
    NAO_ATIVADO("Este computador ainda não foi ativado."),
    TESTE_ACABOU("Seu teste acabou. O robô fica desligado até ativar."),
    PLANO_ACABOU("Seu plano acabou. O robô fica desligado até ativar."),
    DATA_SUSPEITA(
        "O prazo aparece como vencido. Confira se a data e a hora deste computador estão certas. " +
            "Se estiverem certas, peça um código novo para quem te vendeu.",
    ),
    DE_OUTRO_APARELHO("A ativação guardada é de outro aparelho. Peça um código para este computador."),
    CODIGO_NAO_VALE("A ativação guardada não vale. Cole o código de ativação de novo."),
    SEM_LEITURA("Não deu para ler a ativação deste computador. Cole o código de ativação de novo."),
    SEM_CODIGO_DO_COMPUTADOR("Não deu para ler o código deste computador."),
}

/** A resposta para "pode ligar o robô?". [recusa] é nula quando pode; [motivo] é a frase para mostrar ao dono. */
data class LicencaDoRobo(val recusa: RecusaDoRobo?) {
    val pode: Boolean get() = recusa == null
    val motivo: String? get() = recusa?.frase
}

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

    private val guardado = FileActivationStore(File(pasta, "activation.v1"))
    @Volatile private var emissaoLida: Pair<UUID, Instant>? = null

    /** O mesmo controlador do celular. O código do revisor da loja do Google nunca é aceito aqui. */
    val controle: ActivationController = ActivationController(
        store = guardado,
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
     * O encaixe do robô, que pergunta sem poder suspender. Chame UMA vez ao abrir o programa, antes de religar o robô
     * (`religarSeEscolhido`): é aqui que o disco é lido; sem isso a resposta é "não" até alguém abrir a Ativação. A
     * pergunta devolvida ([podeResponderAgora]) não lê nem grava arquivo, serve antes de cada resposta e enxerga na hora
     * um código colado na tela. Quem anota o relógio é a janela aberta ([anotarRelogio]). Quando ela disser "não", a
     * [RecusaDoRobo] vem de [podeLigarORobo].
     */
    suspend fun prepararParaORobo(): () -> Boolean {
        podeLigarORobo()
        return ::podeResponderAgora
    }

    /**
     * Quando o código em uso (a licença [licenca]) foi emitido, segundo ele mesmo, que o controlador já conferiu. Nulo
     * se não deu para ler. Serve para perceber um computador com a data atrasada.
     */
    fun emitidoEm(licenca: UUID): Instant? {
        emissaoLida?.let { if (it.first == licenca) return it.second }
        return try {
            val corpo = guardado.read()?.split('.')?.get(1) ?: return null
            val dados = JSONObject(String(Base64.getUrlDecoder().decode(corpo), Charsets.UTF_8))
            if (UUID.fromString(dados.getString("licenseId")) != licenca) return null
            Instant.parse(dados.getString("issuedAt")).also { emissaoLida = licenca to it }
        } catch (_: Exception) {
            null
        }
    }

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
        LicencaDoRobo(RecusaDoRobo.SEM_LEITURA)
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
        if (vista.automationAllowed) return LicencaDoRobo(null)
        val recusa = when (vista.problem) {
            null -> RecusaDoRobo.NAO_ATIVADO
            ActivationProblem.NO_DEVICE_ID -> RecusaDoRobo.SEM_CODIGO_DO_COMPUTADOR
            ActivationProblem.STORAGE -> RecusaDoRobo.SEM_LEITURA
            ActivationProblem.INVALID_CODE -> RecusaDoRobo.CODIGO_NAO_VALE
            ActivationProblem.WRONG_DEVICE -> RecusaDoRobo.DE_OUTRO_APARELHO
            ActivationProblem.TRIAL_EXPIRED -> vencidoOuDataSuspeita(RecusaDoRobo.TESTE_ACABOU)
            ActivationProblem.PAID_EXPIRED -> vencidoOuDataSuspeita(RecusaDoRobo.PLANO_ACABOU)
        }
        return LicencaDoRobo(recusa)
    }

    /** Vencido só por uma data que o controlador ainda não confirmou não é o mesmo que acabado. */
    private fun vencidoOuDataSuspeita(acabou: RecusaDoRobo): RecusaDoRobo =
        if (controle.expiredByUnconfirmedClock()) RecusaDoRobo.DATA_SUSPEITA else acabou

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
