// O que o programa INSTALADO pede ao Windows: onde estão as peças, "abrir junto com o Windows" e o WhatsApp.
// Os nomes daqui são repetidos no instalador (instalador-windows/BarberFlow.iss); um teste compara os dois.
package plataforma

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.Shell32
import com.sun.jna.platform.win32.WinReg
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.ptr.IntByReference
import com.sun.jna.win32.StdCallLibrary
import java.io.File

internal const val NOME_DA_PASTA = "BarberFlow"
internal const val NOME_NO_INICIO = "BarberFlow"
internal const val WHATSAPP_PRODUTO = "9NKSQGP7F2NH"
internal const val WHATSAPP_PACOTE = "5319275A.WhatsAppDesktop_cv1g1gvanyjgm"
internal const val WHATSAPP_NA_STORE = "ms-windows-store://pdp/?ProductId=$WHATSAPP_PRODUTO"
private const val WHATSAPP_NO_SITE = "https://apps.microsoft.com/detail/9nksqgp7f2nh"

/**
 * Os dados da barbearia: fora da pasta do programa, para instalar por cima e desinstalar não encostarem neles.
 * É a pasta que o desinstalador pergunta se apaga: o programa de verdade tem de usar esta.
 */
internal fun pastaDaBarbearia(
    ambiente: (String) -> String? = System::getenv,
    casa: String = System.getProperty("user.home"),
): File {
    val local = ambiente("LOCALAPPDATA")?.takeIf { it.isNotBlank() }?.let(::File) ?: File(File(casa, "AppData"), "Local")
    return File(local, NOME_DA_PASTA)
}

/** A ponte que veio no instalador. Nulo fora do programa instalado. */
internal fun ponteInstalada(propriedade: (String) -> String? = System::getProperty): File? =
    propriedade("compose.application.resources.dir")?.let { File(it, "ponte.exe") }?.takeIf { it.isFile }

/** O "Barber Flow.exe" que abriu este programa (o lançador do jpackage informa). Nulo quando roda pelo Gradle. */
internal fun programaInstalado(propriedade: (String) -> String? = System::getProperty): File? =
    propriedade("jpackage.app-path")?.takeIf { it.isNotBlank() }?.let(::File)

// ---------- abrir junto com o Windows (por usuário, sem administrador) ----------

internal interface InicioDoWindows {
    /** O que o Windows abre na entrada com este nome, ou nulo. */
    fun comando(nome: String): String?
    fun gravar(nome: String, comando: String)
    fun apagar(nome: String)
    /** A marca de "desligado" do Gerenciador de Tarefas, ou nulo. O programa só lê. */
    fun marcaDoGerenciador(nome: String): ByteArray?
}

internal enum class AoLigar { DESLIGADO, LIGADO, DESLIGADO_PELO_WINDOWS }

/** Começa desligado: só existe depois que a pessoa liga. Toda resposta é o que o Windows tem DEPOIS do pedido. */
internal class AbrirComOWindows(
    private val inicio: InicioDoWindows = RegistroDoWindows(),
    private val programa: File? = programaInstalado(),
) {
    val disponivel: Boolean get() = programa != null

    private val comando: String? get() = programa?.let { "\"${it.path}\"" }

    fun estado(): AoLigar {
        val meu = comando ?: return AoLigar.DESLIGADO
        if (runCatching { inicio.comando(NOME_NO_INICIO) }.getOrNull()?.equals(meu, ignoreCase = true) != true) {
            return AoLigar.DESLIGADO
        }
        // Primeiro byte ímpar = a pessoa desligou no Gerenciador de Tarefas. Regravar o comando não religa.
        val marca = runCatching { inicio.marcaDoGerenciador(NOME_NO_INICIO) }.getOrNull()?.firstOrNull()
        return if (marca != null && marca.toInt() and 1 == 1) AoLigar.DESLIGADO_PELO_WINDOWS else AoLigar.LIGADO
    }

    fun ligar(): AoLigar {
        comando?.let { meu -> runCatching { inicio.gravar(NOME_NO_INICIO, meu) } }
        return estado()
    }

    fun desligar(): AoLigar {
        runCatching { inicio.apagar(NOME_NO_INICIO) }
        return estado()
    }
}

internal class RegistroDoWindows(
    private val chave: String = "Software\\Microsoft\\Windows\\CurrentVersion\\Run",
    private val chaveDoGerenciador: String = "Software\\Microsoft\\Windows\\CurrentVersion\\Explorer\\StartupApproved\\Run",
) : InicioDoWindows {
    private val usuario = WinReg.HKEY_CURRENT_USER

    private fun existe(onde: String, nome: String) =
        Advapi32Util.registryKeyExists(usuario, onde) && Advapi32Util.registryValueExists(usuario, onde, nome)

    override fun comando(nome: String): String? =
        if (existe(chave, nome)) Advapi32Util.registryGetStringValue(usuario, chave, nome) else null

    override fun gravar(nome: String, comando: String) {
        Advapi32Util.registryCreateKey(usuario, chave)
        Advapi32Util.registrySetStringValue(usuario, chave, nome, comando)
    }

    override fun apagar(nome: String) {
        if (existe(chave, nome)) Advapi32Util.registryDeleteValue(usuario, chave, nome)
    }

    override fun marcaDoGerenciador(nome: String): ByteArray? =
        if (existe(chaveDoGerenciador, nome)) Advapi32Util.registryGetBinaryValue(usuario, chaveDoGerenciador, nome) else null
}

// ---------- WhatsApp ----------

/** O Windows devolve isto quando há pacote e o espaço dado para os nomes (nenhum) não basta. */
internal const val ERRO_PRECISA_DE_ESPACO = 122

/** Verdadeiro ou falso quando o Windows respondeu; nulo quando não deu para saber (e então não se pede nada à pessoa). */
internal fun temPacote(codigo: Int, quantos: Int): Boolean? =
    if (codigo == 0 || codigo == ERRO_PRECISA_DE_ESPACO) quantos > 0 else null

@Suppress("FunctionName")
private interface PacotesDoUsuario : StdCallLibrary {
    fun GetPackagesByPackageFamily(familia: WString, quantos: IntByReference, nomes: Pointer?, tamanho: IntByReference, texto: Pointer?): Int
}

/** Só pergunta ao Windows se o pacote está instalado para este usuário: não abre nem lê o aplicativo. */
internal fun pacoteInstalado(familia: String = WHATSAPP_PACOTE): Boolean? = try {
    val quantos = IntByReference()
    val windows = Native.load("kernel32", PacotesDoUsuario::class.java)
    temPacote(windows.GetPackagesByPackageFamily(WString(familia), quantos, null, IntByReference(), null), quantos.value)
} catch (_: LinkageError) {
    null // Não é Windows.
}

/**
 * Abre a página oficial do WhatsApp para a pessoa clicar em "Obter": o instalador dele nunca é baixado nem distribuído por
 * aqui. Sem a Store (algumas edições do Windows), tenta a mesma página no navegador.
 */
internal fun abrirPaginaDoWhatsApp(abrir: (String) -> Boolean = ::abrirNoWindows): Boolean =
    abrir(WHATSAPP_NA_STORE) || abrir(WHATSAPP_NO_SITE)

internal fun abrirNoWindows(endereco: String): Boolean = try {
    // ShellExecute devolve um número acima de 32 quando abriu.
    Shell32.INSTANCE.ShellExecute(null, "open", endereco, null, null, WinUser.SW_SHOWNORMAL).toLong() > 32
} catch (_: LinkageError) {
    false
}
