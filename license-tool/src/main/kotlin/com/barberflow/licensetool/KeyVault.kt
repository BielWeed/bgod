package com.barberflow.licensetool

import java.io.File
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.interfaces.ECPrivateKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.UUID

/**
 * Cofre local da chave de venda e do registro de códigos de ativação emitidos.
 *
 * A chave privada fica somente no arquivo `chave-venda.pk8` dentro da pasta informada e nunca é
 * exibida nem registrada em mensagens de erro.
 */
class KeyVault internal constructor(
    private val dir: File,
    private val kidWriter: (Path, String) -> Unit,
) {
    constructor(dir: File) : this(
        dir = dir,
        kidWriter = { path, content ->
            Files.writeString(
                path,
                content,
                Charsets.UTF_8,
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE,
            )
        },
    )

    private val privateKeyFile = File(dir, PRIVATE_KEY_FILE)
    private val kidFile = File(dir, KID_FILE)
    private val registerFile = File(dir, REGISTER_FILE)

    /**
     * Gera um novo par EC P-256, grava a chave privada em PKCS#8 (`chave-venda.pk8`) e o
     * identificador em `chave-venda.kid`, e devolve a chave pública em SPKI Base64.
     *
     * Lança [IllegalStateException] se `chave-venda.pk8` ou `chave-venda.kid` já existir (nunca
     * sobrescreve). Se a escrita de `chave-venda.kid` falhar após gravar `chave-venda.pk8`, apaga
     * a `.pk8` recém-criada para não deixar o cofre pela metade.
     */
    fun create(kid: String): String {
        require(
            kid.isNotBlank() &&
                kid.length <= 128 &&
                kid.none { it.isWhitespace() || it.code < 0x20 || it == '"' || it == '\\' },
        ) { "Identificador da chave (kid) inválido." }

        if (privateKeyFile.exists() || kidFile.exists()) {
            throw IllegalStateException(
                "Já existe uma chave de venda nesta pasta (${dir.absolutePath}). Por segurança, nada foi substituído.",
            )
        }

        Files.createDirectories(dir.toPath())

        val pair = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()

        // A chave privada vai primeiro com CREATE_NEW: em caso de corrida, nunca sobrescreve um
        // `.kid` já existente. Se gravar o `.kid` falhar depois, a `.pk8` recém-criada é removida.
        val privateBytes = pair.private.encoded
        try {
            Files.write(
                privateKeyFile.toPath(),
                privateBytes,
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE,
            )
        } catch (_: FileAlreadyExistsException) {
            throw IllegalStateException(
                "Já existe uma chave de venda nesta pasta (${dir.absolutePath}). Por segurança, nada foi substituído.",
            )
        } finally {
            privateBytes.fill(0.toByte())
        }

        try {
            kidWriter(kidFile.toPath(), kid)
        } catch (_: FileAlreadyExistsException) {
            runCatching { Files.deleteIfExists(privateKeyFile.toPath()) }
            throw IllegalStateException(
                "Já existe uma chave de venda nesta pasta (${dir.absolutePath}). Por segurança, nada foi substituído.",
            )
        } catch (e: Throwable) {
            try {
                Files.deleteIfExists(privateKeyFile.toPath())
            } catch (cleanupError: Throwable) {
                e.addSuppressed(cleanupError)
            }
            throw e
        }

        return Base64.getEncoder().encodeToString(pair.public.encoded)
    }

    /** Carrega o identificador (`chave-venda.kid`) e a chave privada (`chave-venda.pk8`). */
    fun load(): Pair<String, ECPrivateKey> {
        if (!privateKeyFile.exists() || !kidFile.exists()) {
            throw IllegalStateException(
                "A chave de venda não foi encontrada em ${dir.absolutePath}. " +
                    "Se este computador é novo, copie para essa pasta a cópia de segurança (pen drive) " +
                    "da pasta BarberFlow-Licencas. Sem a chave não é possível gerar códigos de ativação.",
            )
        }

        val kid = Files.readString(kidFile.toPath(), Charsets.UTF_8).trim()
        if (kid.isBlank()) {
            throw IllegalStateException("O arquivo $KID_FILE está vazio ou inválido.")
        }

        val privateBytes = Files.readAllBytes(privateKeyFile.toPath())
        val privateKey = try {
            val generated = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(privateBytes))
            generated as? ECPrivateKey
                ?: throw IllegalStateException("O arquivo $PRIVATE_KEY_FILE não contém uma chave EC válida.")
        } catch (e: IllegalStateException) {
            throw e
        } catch (_: Exception) {
            throw IllegalStateException("Não foi possível ler a chave de venda em ${dir.absolutePath}.")
        } finally {
            privateBytes.fill(0.toByte())
        }

        requireP256(privateKey.params)
        return kid to privateKey
    }

    /**
     * Acrescenta uma linha no registro local (`registro.csv`) com o código de ativação emitido.
     * O arquivo é UTF-8 com BOM (escrito só na criação) para o Excel do Windows ler os acentos
     * do nome do cliente; `cliente` é opcional. As colunas `tipo`
     * (`permanente`|`teste`|`mensal`|`trimestral`|`semestral`) e `vence` (ISO do `expiresAt`, vazio no
     * permanente) ficam NO FIM da linha. Arquivo antigo de 5 colunas
     * continua recebendo linhas e o cabeçalho dele NÃO é reescrito (só arquivo novo ganha o de 7).
     */
    fun record(
        deviceCode: String,
        licenseId: String,
        token: String,
        cliente: String = "",
        tipo: String = TYPE_PERMANENT,
        vence: String = "",
        emitidoEm: Instant = Instant.now(),
    ) {
        require(tipo in VALID_TYPES) { "Tipo de registro inválido." }
        Files.createDirectories(dir.toPath())
        val needsHeader = !registerFile.exists() || registerFile.length() == 0L
        val timestamp = emitidoEm.truncatedTo(ChronoUnit.SECONDS).toString()

        val payload = buildString {
            if (needsHeader) {
                append(UTF8_BOM)
                append(CSV_HEADER)
                append('\n')
            }
            append(csvCell(timestamp))
            append(',')
            append(csvCell(cliente.trim()))
            append(',')
            append(csvCell(deviceCode))
            append(',')
            append(csvCell(licenseId))
            append(',')
            append(csvCell(token))
            append(',')
            append(csvCell(tipo))
            append(',')
            append(csvCell(vence))
            append('\n')
        }

        Files.writeString(
            registerFile.toPath(),
            payload,
            Charsets.UTF_8,
            StandardOpenOption.CREATE,
            StandardOpenOption.APPEND,
        )
    }

    /**
     * Confere no `registro.csv` se o aparelho já fez teste grátis. Chamar ANTES de [record], para o teste
     * que está sendo emitido não aparecer como "anterior". Nunca lança: o que não der para ler vira
     * [TrialHistory.Unknown].
     */
    fun previousTrials(deviceId: UUID): TrialHistory = TrialRegisterReader.read(registerFile.toPath(), deviceId)

    /**
     * Lê no `registro.csv` o plano PAGO mais longo (`monthly`) e se há código permanente (`lifetime`) do aparelho.
     * Chamar ANTES de [record]. Diferente de [previousTrials], o que não puder ser lido NÃO vira "sem histórico":
     * vira [PaidHistory.Unreadable] e quem chama não deve gerar o código.
     */
    fun paidHistory(deviceId: UUID): PaidHistory = PaidRegisterReader.read(registerFile.toPath(), deviceId)

    /**
     * Uma célula por linha: quebras de linha ASCII/Unicode (`\r\n`, `\r`, `\n`, `\u000B`, `\u000C`,
     * `\u0085`, `\u2028`, `\u2029`) viram espaço e demais controles C0/DEL/C1 (exceto `\t`) são
     * removidos; início de fórmula (`=`, `+`, `-`, `@`, `\t`, `\r`), mesmo após espaços Unicode,
     * BOM (`\uFEFF`) ou marcas invisíveis (`CharCategory.FORMAT`), ganha apóstrofo para evitar
     * CSV Formula Injection; vírgula e aspas pedem aspas e dobram as aspas.
     */
    internal fun csvCell(value: String): String {
        val rawClean = sanitizeCsvValue(value)
        val startsWithFormula =
            startsWithFormulaTrigger(value) || startsWithFormulaTrigger(rawClean)
        val clean = if (startsWithFormula) "'$rawClean" else rawClean
        return if (clean.contains(',') || clean.contains('"')) {
            "\"${clean.replace("\"", "\"\"")}\""
        } else {
            clean
        }
    }

    private fun sanitizeCsvValue(value: String): String {
        val out = StringBuilder(value.length)
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            when {
                ch == '\r' -> {
                    if (i + 1 < value.length && value[i + 1] == '\n') {
                        i++
                    }
                    out.append(' ')
                }
                ch == '\n' ||
                    ch == '\u000B' ||
                    ch == '\u000C' ||
                    ch == '\u0085' ||
                    ch == '\u2028' ||
                    ch == '\u2029' -> out.append(' ')
                ch == '\t' -> out.append(ch)
                ch < '\u0020' || ch == '\u007F' || ch in '\u0080'..'\u009F' -> Unit
                else -> out.append(ch)
            }
            i++
        }
        return out.toString()
    }

    private fun startsWithFormulaTrigger(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val cp = Character.codePointAt(text, i)
            if (!isIgnoredFormulaPrefix(cp)) {
                return cp <= 0xFFFF && cp.toChar() in FORMULA_TRIGGERS
            }
            i += Character.charCount(cp)
        }
        return false
    }

    private fun isIgnoredFormulaPrefix(codePoint: Int): Boolean {
        if (codePoint == '\t'.code || codePoint == '\r'.code) return false
        if (Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)) return true
        if (codePoint == 0x00A0 ||
            codePoint == 0x180E ||
            codePoint == 0x2007 ||
            codePoint == 0x202F ||
            codePoint == 0x2800 ||
            codePoint == 0x3164 ||
            codePoint == 0xFEFF ||
            codePoint == 0xFFA0
        ) {
            return true
        }
        return Character.getType(codePoint) == Character.FORMAT.toInt()
    }

    companion object {
        const val PRIVATE_KEY_FILE = "chave-venda.pk8"
        const val KID_FILE = "chave-venda.kid"
        const val REGISTER_FILE = "registro.csv"
        const val CSV_HEADER = "data,cliente,codigo_aparelho,license_id,codigo_ativacao,tipo,vence"
        const val TYPE_PERMANENT = "permanente"
        const val TYPE_TRIAL = "teste"
        const val TYPE_MONTHLY = "mensal"
        const val TYPE_QUARTERLY = "trimestral"
        const val TYPE_SEMIANNUAL = "semestral"
        private val VALID_TYPES = setOf(TYPE_PERMANENT, TYPE_TRIAL, TYPE_MONTHLY, TYPE_QUARTERLY, TYPE_SEMIANNUAL)
        private val FORMULA_TRIGGERS = charArrayOf('=', '+', '-', '@', '\t', '\r')
        private const val UTF8_BOM = "\uFEFF"
    }
}
