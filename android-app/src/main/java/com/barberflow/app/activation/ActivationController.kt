package com.barberflow.app.activation

import com.barberflow.app.licensing.LicenseVerifier
import com.barberflow.app.licensing.VerifiedLicense
import com.barberflow.licensing.DeviceCode
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

enum class ActivationProblem { NO_DEVICE_ID, STORAGE, INVALID_CODE, WRONG_DEVICE, TRIAL_EXPIRED, PAID_EXPIRED }

enum class ActivationResult {
    ACTIVATED, INVALID_CODE, WRONG_DEVICE, NO_DEVICE_ID, STORAGE,
    TRIAL_EXPIRED, ALREADY_PERMANENT, TRIAL_NOT_NEWER,
    PAID_EXPIRED, PAID_NOT_NEWER, ALREADY_PAID, PAID_ALREADY_PERMANENT,
}

/** Que tipo de licença o código guardado é (`null` na vista = nenhum código guardado). */
enum class ActivationPlan { LIFETIME, TRIAL, PAID }

/**
 * Retrato imutável do que a interface e o robô do WhatsApp precisam saber.
 * `automationAllowed` é a única porta do robô: só `activated`, nunca "ainda carregando".
 */
data class ActivationView(
    val initialized: Boolean,
    /** Código do aparelho já formatado para o barbeiro copiar; nulo se o aparelho não tem identificador. */
    val deviceCode: String?,
    val activated: Boolean,
    val problem: ActivationProblem?,
    val plan: ActivationPlan? = null,
    val trialExpiresAt: Instant? = null,
    val trialLicenseId: UUID? = null,
    val expiresAt: Instant? = trialExpiresAt,
    val licenseId: UUID? = trialLicenseId,
) {
    val automationAllowed: Boolean get() = activated
    val trialActive: Boolean get() = activated && plan == ActivationPlan.TRIAL
    val trialExpired: Boolean get() = !activated && problem == ActivationProblem.TRIAL_EXPIRED
    val paidActive: Boolean get() = activated && plan == ActivationPlan.PAID
    val paidExpired: Boolean get() = !activated && problem == ActivationProblem.PAID_EXPIRED
}

/**
 * Para o plano `lifetime` o relógio do celular não importa (o `LicenseVerifier` só o usa para recusar
 * `issuedAt` no futuro e para validar vencimento, que `lifetime` não tem). Um "agora" fixo e distante
 * impede que um relógio errado trave uma venda legítima; planos com vencimento ficam sempre vencidos
 * e são recusados.
 */
private val ACTIVATION_CLOCK: Instant = Instant.parse("9999-01-01T00:00:00Z")

/** Limite máximo de validade aceito para o código do revisor do Google Play. */
private val REVIEW_MAX_DURATION: Duration = Duration.ofDays(DeviceCode.REVIEW_MAX_DAYS.toLong())
/** Até quanto o relógio pode adiantar de uma vez sem desconfiança: erro desse tamanho custa no máximo um dia do plano. */
private const val JUMP_LIMIT_MS = 24 * 60 * 60 * 1000L
/**
 * Quanto tempo um salto maior tem de ficar de pé para valer. Mais que uma tarde com a data adiantada de propósito (jogo, teste) e
 * menos que um dia: há celular que encerra o app todo dia, e nele o relógio visto pararia de andar.
 */
private const val JUMP_CONFIRM_MS = 6 * 60 * 60 * 1000L
/** Folga entre a hora do celular e o tempo desde que ele ligou (acertos automáticos de segundos). */
private const val JUMP_DRIFT_MS = 2 * 60 * 1000L

internal fun isWithinClockJumpLimit(wallMs: Long, knownMs: Long): Boolean =
    wallMs <= knownMs || knownMs > Long.MAX_VALUE - JUMP_LIMIT_MS || wallMs <= knownMs + JUMP_LIMIT_MS

private const val MAX_RAW_INPUT_CHARS = 65_536

/** Uma assinatura ES256 (64 bytes) em base64url sem padding tem sempre 86 caracteres. */
private const val SIGNATURE_CHARS = 86
/**
 * base64url de `{"alg":"ES256",`: todo código emitido pela ferramenta do dono começa assim (a ordem dos
 * campos é travada por teste em ActivationIssuerTest). Ancorar no prefixo inteiro, e não só em "eyJ",
 * evita que uma saudação colada antes do código ("Hey Joao" + quebra de linha vira "HeyJoaoeyJ...")
 * seja tomada pelo começo do token.
 */
private const val HEADER_START = "eyJhbGciOiJFUzI1NiIs"
private const val HEADER_MIN = 10
private const val PAYLOAD_MIN = 10
private const val SIGNATURE_MIN = 20

private fun isTokenChar(ch: Char): Boolean =
    ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '_' || ch == '-'

private fun isAlternateDash(ch: Char): Boolean =
    ch in '\u2010'..'\u2015' || ch == '\u2212' || ch == '\uFE58' || ch == '\uFE63' || ch == '\uFF0D'

/**
 * Tira de um texto colado (WhatsApp, e-mail, bloco de notas) só o token de ativação: remove invisíveis
 * (`\p{Cf}`: espaço de largura zero, BOM...), espaços de qualquer tipo (inclusive NBSP), quebras de linha e
 * a marcação `*`, `~` e crase; troca traços tipográficos (U+2010 a U+2015, U+2212, U+FE58, U+FE63 e U+FF0D)
 * por `-`; depois extrai o token `a.b.c`. Nunca remove `_` nem `-`, que fazem parte do token. Sem token
 * reconhecível devolve texto vazio.
 *
 * A extração é linear no tamanho do texto: nada de expressão regular com retrocesso (um texto de 64 K sem
 * ponto chegou a levar 17 s). O texto é cortado em blocos de caracteres de token e pontos; em cada bloco, da
 * esquerda para a direita, vale o primeiro cabeçalho `eyJhbGciOiJFUzI1NiIs...` que fecha as três partes, de modo que uma frase terminada
 * em ponto antes do código ("Pronto, ta liberado. eyJ...") não vira parte do token.
 */
fun normalizeActivationInput(raw: String): String {
    if (raw.length > MAX_RAW_INPUT_CHARS) return ""
    val cleaned = StringBuilder(raw.length)
    for (ch in raw) {
        if (ch.isWhitespace() || Character.isSpaceChar(ch) || ch.isISOControl() ||
            ch.category == CharCategory.FORMAT || ch == '*' || ch == '~' || ch == '`'
        ) continue
        cleaned.append(if (isAlternateDash(ch)) '-' else ch)
    }
    var start = 0
    while (start < cleaned.length) {
        var end = start
        while (end < cleaned.length && (isTokenChar(cleaned[end]) || cleaned[end] == '.')) end++
        if (end > start) tokenIn(cleaned.substring(start, end))?.let { return it }
        start = end + 1
    }
    return ""
}

/** Primeiro token `eyJ...` . `payload` . `assinatura` dentro de um bloco só de caracteres de token e pontos. */
private fun tokenIn(block: String): String? {
    val parts = block.split('.')
    for (index in 0..parts.size - 3) {
        val header = parts[index]
        // A primeira ocorrência do prefixo é a única que precisa ser testada: se ela não deixa 10 caracteres,
        // as seguintes também não.
        val at = header.indexOf(HEADER_START)
        if (at < 0 || header.length - at < HEADER_MIN) continue
        val payload = parts[index + 1]
        val signature = parts[index + 2]
        if (payload.length < PAYLOAD_MIN || signature.length < SIGNATURE_MIN) continue
        // Texto colado logo depois ("...assinaturaObrigado"): a assinatura tem tamanho fixo.
        return "${header.substring(at)}.$payload.${signature.take(SIGNATURE_CHARS)}"
    }
    return null
}

/**
 * Fonte única de `automationAllowed`. Falha fechado: qualquer erro, em qualquer ponto, é "travado".
 *
 * `initialize`/`activate`/`deactivate` fazem E/S (fora da thread principal) e trocam um retrato
 * imutável; `view()` só lê esse retrato (sem E/S) e guarda o último resultado da verificação por
 * token + aparelho, então é barato o bastante para ser chamado a cada notificação.
 *
 * Planos com prazo (teste grátis `trial` e plano pago `monthly`): aceitos além do permanente (`lifetime`).
 * - O permanente é conferido SEMPRE primeiro e com o relógio fixo [ACTIVATION_CLOCK]: nada dos planos com prazo
 *   (relógio, arquivo do relógio, vencimento) pode trancar quem já pagou para sempre.
 * - Planos com prazo dependem do relógio, mas "agora" nunca anda para trás: vale o maior entre o relógio do celular,
 *   o maior instante já visto (`seen`, só em memória aqui e num arquivo À PARTE) e o `issuedAt` do próprio código.
 * - Um salto grande do relógio para a frente (operadora, bateria zerada, ajuste errado) só entra em `seen` depois de o relógio
 *   andar certo por [JUMP_CONFIRM_MS], medido pelo tempo desde que o celular ligou ([uptime]). Sem isso, segundos com a data errada
 *   venciam para sempre um plano pago. Enquanto a data estiver errada o plano aparece vencido, e volta quando ela é corrigida.
 * - `view()` nunca grava em disco. O instante visto é gravado em `initialize`, `activate` e [checkpointClock] (vigia).
 */
class ActivationController internal constructor(
    private val store: ActivationStore,
    private val verifier: LicenseVerifier,
    private val deviceId: () -> UUID?,
    private val clockStore: ActivationClockStore,
    private val acceptReviewCode: Boolean = false,
    /** Milissegundos desde que o celular ligou (não muda com o ajuste da hora). Sem ele, todo instante é aceito na hora. */
    private val uptime: (() -> Long)? = null,
    /** Contador de reinicializações do sistema (`< 0` = indisponível; nunca sobrescreve contador válido). */
    private val bootCount: (() -> Int)? = null,
    private val clock: () -> Instant = Instant::now,
) {
    constructor(store: ActivationStore, verifier: LicenseVerifier, deviceId: () -> UUID?) :
        this(store, verifier, deviceId, MemoryActivationClockStore(), acceptReviewCode = false, clock = Instant::now)

    private data class State(
        val initialized: Boolean = false,
        val token: String? = null,
        val storageProblem: Boolean = false,
    )

    /** [activeUntil]: vencimento do plano com prazo ATIVO que esta vista mostra; é até aí que o cache vale. [issuedAt]: a emissão dele. */
    private data class Cached(
        val state: State,
        val deviceId: UUID?,
        val view: ActivationView,
        val activeUntil: Instant?,
        val issuedAt: Instant,
    )

    private sealed interface Classified {
        data class Lifetime(val license: VerifiedLicense) : Classified
        data class Trial(val license: VerifiedLicense, val expiresAt: Instant) : Classified
        data class Paid(val license: VerifiedLicense, val expiresAt: Instant) : Classified
        data object WrongDevice : Classified
        data object Invalid : Classified
    }

    private val mutex = Mutex()
    @Volatile private var state = State()
    @Volatile private var initializedHealthy = false
    @Volatile private var cached: Cached? = null

    private val clockStateLock = Any()
    /** Maior instante já visto (ms). Fora do [State] de propósito: `view()` roda sem trava e não pode trocar o retrato. */
    private val seen = AtomicLong(0L)
    /** Último valor que sei que está no arquivo do relógio (lido ou gravado). Protegido por [clockStateLock]. */
    private var persistedSeen = 0L
    /** Salto futuro em espera, estado persistido dele e se há licença com prazo sendo observada. Protegidos por [clockStateLock]. */
    private var jump: PendingClockJump? = null
    private var persistedJump: PendingClockJump? = null
    private var jumpPending = false
    private var jumpObserved = false
    /** Último `bootCount` válido (`>= 0`) lido fora de [clockStateLock] e fora de [view] (evita Binder IPC na Main Thread). */
    @Volatile private var cachedBootCount: Int? = null

    /**
     * Lê o código guardado. Idempotente quando saudável; enquanto o problema for `STORAGE` tenta de
     * novo a cada chamada (o armazenamento pode ter voltado).
     */
    suspend fun initialize() {
        if (initializedHealthy && state.let { it.initialized && !it.storageProblem }) return
        mutex.withLock {
            val current = state
            if (current.initialized && !current.storageProblem) {
                initializedHealthy = true
                return@withLock
            }
            val diskState = withContext(Dispatchers.IO) {
                try {
                    State(initialized = true, token = store.read())
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    State(initialized = true, storageProblem = true)
                }
            }
            withContext(Dispatchers.IO) {
                loadClock()
                refreshBootCount()
            }
            state = diskState
            evaluateView(bootFromCacheOnly = false) // já conta o instante de agora para o teste guardado
            val freshBoot = cachedBootCount
            withContext(Dispatchers.IO) { persistClockIfChanged(freshBoot) }
            initializedHealthy = !diskState.storageProblem
        }
    }

    fun view(): ActivationView = evaluateView(bootFromCacheOnly = true)

    private fun evaluateView(bootFromCacheOnly: Boolean): ActivationView {
        val current = state
        val id = currentDeviceId()
        val rawNow = clock()
        cached?.let { hit ->
            if (hit.state == current && hit.deviceId == id) {
                val until = hit.activeUntil ?: return hit.view
                val pending = !observe(rawNow, until, hit.issuedAt, bootFromCacheOnly = bootFromCacheOnly)
                // O cache de um plano com prazo ATIVO vale só até o vencimento: depois disso, recalcula (nada de "válido preso").
                if (!pending && later(rawNow, seenInstant()).isBefore(until)) return hit.view
            }
        }
        val computed = compute(current, id, rawNow, bootFromCacheOnly = bootFromCacheOnly)
        val activeUntil = if (computed.trialActive || computed.paidActive) computed.expiresAt else null
        // Vencido só pelo relógio de agora não fica guardado: se ele estava adiantado, a leitura depois da correção libera de novo.
        val expiredOnlyNow = (computed.trialExpired || computed.paidExpired) && computed.expiresAt?.isAfter(seenInstant()) == true
        val pendingNow = synchronized(clockStateLock) { jumpPending }
        val issuedAt = if (activeUntil == null) null else current.token?.let { declaredClaims(it)?.issuedAt }
        cached = if (expiredOnlyNow || pendingNow) null else Cached(current, id, computed, activeUntil, issuedAt ?: Instant.EPOCH)
        return computed
    }

    /**
     * "Agora" que os planos com prazo usam: nunca antes do maior instante já visto. Só leitura (sem E/S).
     * Para a tela decidir a janela de destaque e para os lembretes do vigia.
     */
    fun effectiveNow(): Instant = later(clock(), seenInstant())

    /** O plano aparece vencido só por uma data ainda não confirmada (ver [observe])? Corrigida a data, ele volta. */
    fun expiredByUnconfirmedClock(): Boolean {
        val current = view()
        return (current.trialExpired || current.paidExpired) && current.expiresAt?.isAfter(seenInstant()) == true
    }

    /**
     * Grava o maior instante já visto, se mudou (a rodada do vigia chama; a tela nunca). Nunca lança. Sem plano
     * com prazo guardado o valor não se mexe, então não há o que gravar.
     */
    suspend fun checkpointClock() {
        mutex.withLock {
            val freshBoot = withContext(NonCancellable + Dispatchers.IO) { refreshBootCount() }
            evaluateView(bootFromCacheOnly = false)
            withContext(NonCancellable + Dispatchers.IO) { persistClockIfChanged(freshBoot) }
        }
    }

    /**
     * Verifica antes de gravar; só grava o que verificou. Nunca lança.
     *
     * Código com prazo (teste ou pago): o que vale é o arquivo AGORA (relido aqui, dentro da trava), nunca o retrato
     * em memória. Se a leitura falhar, recusa (`STORAGE`) em vez de gravar às cegas por cima de um permanente ou de
     * um plano que não deu para ler.
     */
    suspend fun activate(input: String): ActivationResult = mutex.withLock {
        val id = currentDeviceId() ?: return@withLock ActivationResult.NO_DEVICE_ID
        val token = normalizeActivationInput(input)
        if (token.isEmpty()) return@withLock ActivationResult.INVALID_CODE
        when (val found = classifySafely(token, id)) {
            Classified.Invalid -> ActivationResult.INVALID_CODE
            Classified.WrongDevice -> ActivationResult.WRONG_DEVICE
            is Classified.Lifetime -> write(token, expiresAt = null, issuedAt = found.license.issuedAt)
            is Classified.Trial -> activateTrial(token, found, id)
            is Classified.Paid -> activatePaid(token, found, id)
        }
    }

    private suspend fun readStoredOnDisk(): Result<String?> = withContext(Dispatchers.IO) {
        try {
            Result.success(store.read())
        } catch (corrupted: CorruptedActivationStorageException) {
            Result.failure(corrupted)
        } catch (_: Exception) {
            Result.failure(ActivationStorageException())
        }
    }

    private suspend fun activateTrial(token: String, found: Classified.Trial, id: UUID): ActivationResult {
        val onDisk = readStoredOnDisk()
        val readError = onDisk.exceptionOrNull()
        // Só conteúdo estragado conta como "sem plano legível"; falha real de leitura continua STORAGE.
        if (readError != null && readError !is CorruptedActivationStorageException) return ActivationResult.STORAGE
        var storedTrial: Classified.Trial? = null
        onDisk.getOrNull()?.let { raw ->
            when (val stored = classifySafely(raw, id)) {
                is Classified.Lifetime -> return ActivationResult.ALREADY_PERMANENT
                is Classified.Paid -> return ActivationResult.ALREADY_PAID
                is Classified.Trial -> storedTrial = stored
                else -> Unit // vazio, lixo, de outro aparelho: pode ser coberto
            }
        }
        val rawNow = clock()
        val effective = later(later(rawNow, seenInstant()), found.license.issuedAt)
        if (!found.expiresAt.isAfter(effective)) return ActivationResult.TRIAL_EXPIRED
        storedTrial?.let { if (!found.expiresAt.isAfter(it.expiresAt)) return ActivationResult.TRIAL_NOT_NEWER }
        return write(token, expiresAt = found.expiresAt, issuedAt = found.license.issuedAt)
    }

    private suspend fun activatePaid(token: String, found: Classified.Paid, id: UUID): ActivationResult {
        val onDisk = readStoredOnDisk()
        val readError = onDisk.exceptionOrNull()
        if (readError != null && readError !is CorruptedActivationStorageException) return ActivationResult.STORAGE
        var storedPaid: Classified.Paid? = null
        onDisk.getOrNull()?.let { raw ->
            when (val stored = classifySafely(raw, id)) {
                is Classified.Lifetime -> return ActivationResult.PAID_ALREADY_PERMANENT
                is Classified.Paid -> storedPaid = stored
                else -> Unit // teste (ativo ou vencido), vazio, lixo, de outro aparelho: pode ser coberto
            }
        }
        val rawNow = clock()
        val effective = later(later(rawNow, seenInstant()), found.license.issuedAt)
        if (!found.expiresAt.isAfter(effective)) return ActivationResult.PAID_EXPIRED
        storedPaid?.let { if (!found.expiresAt.isAfter(it.expiresAt)) return ActivationResult.PAID_NOT_NEWER }
        return write(token, expiresAt = found.expiresAt, issuedAt = found.license.issuedAt)
    }

    /** Gravar e publicar o estado andam juntos e NÃO podem ser cancelados no meio. */
    private suspend fun write(token: String, expiresAt: Instant?, issuedAt: Instant): ActivationResult {
        // Girar a tela ou sair durante o fsync gravava o arquivo mas deixava o processo inteiro em "Ainda não ativado".
        val stored = withContext(NonCancellable) {
            val written = withContext(Dispatchers.IO) {
                try {
                    store.write(token)
                    true
                } catch (_: Exception) {
                    false
                }
            }
            if (written) {
                state = State(initialized = true, token = token)
                if (expiresAt != null) {
                    val freshBoot = withContext(Dispatchers.IO) { refreshBootCount() }
                    observe(clock(), expiresAt, issuedAt, bootFromCacheOnly = false)
                    withContext(Dispatchers.IO) { persistClockIfChanged(freshBoot) }
                }
                initializedHealthy = true
            }
            written
        }
        return if (stored) ActivationResult.ACTIVATED else ActivationResult.STORAGE
    }

    /**
     * Esquece o código. Se o arquivo não puder ser apagado, `view()` mostra `STORAGE` (travado) só até a
     * próxima `initialize()`, que relê o arquivo e, com o código ainda lá, volta a liberar. O arquivo do relógio
     * NÃO é apagado: sair e entrar de novo não devolve dias do teste.
     */
    suspend fun deactivate() {
        mutex.withLock {
            withContext(NonCancellable) {
                val cleared = withContext(Dispatchers.IO) {
                    try {
                        store.clear()
                        true
                    } catch (_: Exception) {
                        false
                    }
                }
                if (!cleared) initializedHealthy = false
                state = State(initialized = true, token = null, storageProblem = !cleared)
                if (cleared) initializedHealthy = true
            }
        }
    }

    private fun currentDeviceId(): UUID? = try {
        deviceId()
    } catch (_: Exception) {
        null
    }

    // ---- o relógio do teste ----

    private fun later(a: Instant, b: Instant): Instant = if (a.isAfter(b)) a else b

    private fun seenInstant(): Instant = Instant.ofEpochMilli(seen.get())

    /**
     * Registra o instante de agora, sem passar do vencimento do teste em jogo (o teto da emenda 5). Um salto além de
     * [JUMP_LIMIT_MS] do que já se sabe (o visto ou a emissão do código) espera a confirmação.
     * Devolve `false` enquanto houver salto futuro ainda não confirmado.
     */
    private fun observe(
        rawNow: Instant,
        cap: Instant,
        issuedAt: Instant,
        bootFromCacheOnly: Boolean = true,
    ): Boolean =
        synchronized(clockStateLock) {
            jumpObserved = true
            val capMs = cap.toEpochMilli()
            if (seen.get() >= capMs) {
                jump = null
                jumpPending = false
                return@synchronized true
            }
            val wallMs = rawNow.toEpochMilli()
            val knownMs = maxOf(seen.get(), issuedAt.toEpochMilli())
            if (!confirmedLocked(wallMs, knownMs, bootFromCacheOnly = bootFromCacheOnly)) {
                jumpPending = true
                return@synchronized false
            }
            val capped = if (rawNow.isAfter(cap)) cap else rawNow
            val millis = capped.toEpochMilli()
            val updatedSeen = seen.accumulateAndGet(millis) { current, candidate ->
                if (candidate > current) candidate else current
            }
            if (updatedSeen >= capMs ||
                isWithinClockJumpLimit(wallMs, maxOf(updatedSeen, issuedAt.toEpochMilli()))
            ) {
                jump = null
            }
            jumpPending = false
            true
        }

    private fun readBootCount(): Int? {
        val raw = try {
            bootCount?.invoke()
        } catch (_: Exception) {
            null
        } ?: return null
        return if (raw >= 0) raw else null
    }

    /** Lê `bootCount` fora de [clockStateLock] (e fora de [view]); falha ou valor `< 0` nunca apaga cache válido. */
    private fun refreshBootCount(): Int? {
        val fresh = readBootCount()
        if (fresh != null) cachedBootCount = fresh
        return fresh ?: cachedBootCount
    }

    private fun confirmedLocked(wallMs: Long, knownMs: Long, bootFromCacheOnly: Boolean): Boolean {
        val up = uptime?.invoke() ?: return true
        if (isWithinClockJumpLimit(wallMs, knownMs)) {
            jump = null
            return true
        }
        val currentBoot = cachedBootCount
        val start = jump
        if (start == null) {
            jump = PendingClockJump(wallMs, up, 0L, currentBoot)
            return false
        }
        val bootChanged = currentBoot != null && start.bootCount != null && currentBoot != start.bootCount
        if (bootChanged || up < start.uptimeMs) {
            // Reboot: mantém o tempo já acumulado se o relógio continuou igual ou além da âncora anterior.
            val keepAccumulated = if (wallMs >= start.wallMs - JUMP_DRIFT_MS) start.accumulatedUptimeMs else 0L
            jump = PendingClockJump(wallMs, up, keepAccumulated, currentBoot ?: start.bootCount)
            return keepAccumulated >= JUMP_CONFIRM_MS
        }
        val upDelta = up - start.uptimeMs
        // Mudou de novo no meio da espera: conta do começo (quando chamado via view() só com cache, preserva o
        // acumulado até uma operação de IO confirmar se houve reboot real com mudança de bootCount).
        if (abs((wallMs - start.wallMs) - upDelta) > JUMP_DRIFT_MS) {
            if (bootFromCacheOnly && bootCount != null) {
                return false
            }
            jump = PendingClockJump(wallMs, up, 0L, currentBoot ?: start.bootCount)
            return false
        }
        if (start.bootCount == null && currentBoot != null) {
            jump = start.copy(bootCount = currentBoot)
        }
        return upDelta >= JUMP_CONFIRM_MS - start.accumulatedUptimeMs
    }

    private fun loadClock() {
        val loaded = try {
            clockStore.read()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null // ilegível = ausente
        }
        val loadedJump = try {
            clockStore.readPendingJump()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null // ilegível = ausente
        }
        synchronized(clockStateLock) {
            if (loaded != null) {
                val millis = loaded.toEpochMilli()
                seen.accumulateAndGet(millis) { current, candidate -> if (candidate > current) candidate else current }
                if (millis > persistedSeen) persistedSeen = millis
            }
            if (loadedJump != null && persistedJump == null) {
                persistedJump = loadedJump
                if (jump == null) {
                    jump = loadedJump
                    jumpPending = true
                }
            }
        }
    }

    private fun persistClockIfChanged(currentBoot: Int? = cachedBootCount) {
        val seenToWrite: Long
        val previouslyPersistedSeen: Long
        synchronized(clockStateLock) {
            seenToWrite = seen.get()
            previouslyPersistedSeen = persistedSeen
        }
        var currentPersistedSeen = previouslyPersistedSeen
        if (seenToWrite > previouslyPersistedSeen) {
            try {
                clockStore.write(Instant.ofEpochMilli(seenToWrite))
                synchronized(clockStateLock) {
                    if (seenToWrite > persistedSeen) persistedSeen = seenToWrite
                    currentPersistedSeen = persistedSeen
                }
            } catch (_: Exception) {
                // Melhor esforço: a próxima rodada tenta de novo; o teste nunca depende deste arquivo para funcionar.
            }
        }
        val shouldWriteJump: Boolean
        val targetJump: PendingClockJump?
        synchronized(clockStateLock) {
            if (!jumpObserved) {
                shouldWriteJump = false
                targetJump = null
            } else if (jumpPending) {
                val currentJump = jump
                if (currentJump == null) {
                    shouldWriteJump = false
                    targetJump = null
                } else {
                    val up = uptime?.invoke()
                    val sameBoot = currentBoot == null ||
                        currentJump.bootCount == null ||
                        currentBoot == currentJump.bootCount
                    val snapshot = if (sameBoot && up != null && up > currentJump.uptimeMs) {
                        val wallNow = clock().toEpochMilli()
                        val upDelta = up - currentJump.uptimeMs
                        if (abs((wallNow - currentJump.wallMs) - upDelta) <= JUMP_DRIFT_MS) {
                            val nextAcc = if (upDelta >= Long.MAX_VALUE - currentJump.accumulatedUptimeMs) {
                                JUMP_CONFIRM_MS
                            } else {
                                currentJump.accumulatedUptimeMs + upDelta
                            }
                            if (nextAcc < JUMP_CONFIRM_MS) {
                                PendingClockJump(
                                    wallNow,
                                    up,
                                    nextAcc,
                                    currentBoot ?: currentJump.bootCount,
                                ).also { jump = it }
                            } else {
                                currentJump
                            }
                        } else {
                            currentJump
                        }
                    } else {
                        currentJump
                    }
                    shouldWriteJump = snapshot != persistedJump
                    targetJump = snapshot
                }
            } else {
                // Só apaga o salto salvo quando o novo seen já está seguro em disco (ou nada novo precisava ser gravado).
                shouldWriteJump = persistedJump != null && seen.get() <= currentPersistedSeen
                targetJump = null
            }
        }
        if (shouldWriteJump) {
            try {
                clockStore.writePendingJump(targetJump)
                synchronized(clockStateLock) {
                    persistedJump = targetJump
                }
            } catch (_: Exception) {
                // Melhor esforço: a próxima rodada tenta de novo.
            }
        }
    }

    // ---- a conferência ----

    private fun compute(
        current: State,
        id: UUID?,
        rawNow: Instant,
        bootFromCacheOnly: Boolean = true,
    ): ActivationView {
        val code = id?.let { runCatching { DeviceCode.format(it) }.getOrNull() }
        if (!current.initialized) return ActivationView(false, code, false, null)
        if (current.storageProblem) return ActivationView(true, code, false, ActivationProblem.STORAGE)
        if (id == null || code == null) return ActivationView(true, null, false, ActivationProblem.NO_DEVICE_ID)
        val token = current.token ?: return ActivationView(true, code, false, null)
        return when (val found = classifySafely(token, id)) {
            is Classified.Lifetime -> ActivationView(true, code, true, null, plan = ActivationPlan.LIFETIME)
            is Classified.Trial -> timedView(
                plan = ActivationPlan.TRIAL,
                expiredProblem = ActivationProblem.TRIAL_EXPIRED,
                license = found.license,
                expiresAt = found.expiresAt,
                code = code,
                rawNow = rawNow,
                bootFromCacheOnly = bootFromCacheOnly,
            )
            is Classified.Paid -> timedView(
                plan = ActivationPlan.PAID,
                expiredProblem = ActivationProblem.PAID_EXPIRED,
                license = found.license,
                expiresAt = found.expiresAt,
                code = code,
                rawNow = rawNow,
                bootFromCacheOnly = bootFromCacheOnly,
            )
            Classified.WrongDevice -> ActivationView(true, code, false, ActivationProblem.WRONG_DEVICE)
            Classified.Invalid -> ActivationView(true, code, false, ActivationProblem.INVALID_CODE)
        }
    }

    private fun timedView(
        plan: ActivationPlan,
        expiredProblem: ActivationProblem,
        license: VerifiedLicense,
        expiresAt: Instant,
        code: String,
        rawNow: Instant,
        bootFromCacheOnly: Boolean = true,
    ): ActivationView {
        observe(rawNow, expiresAt, license.issuedAt, bootFromCacheOnly = bootFromCacheOnly)
        val effective = later(later(rawNow, seenInstant()), license.issuedAt)
        val live = expiresAt.isAfter(effective)
        val isTrial = plan == ActivationPlan.TRIAL
        return ActivationView(
            initialized = true,
            deviceCode = code,
            activated = live,
            problem = if (live) null else expiredProblem,
            plan = plan,
            trialExpiresAt = if (isTrial) expiresAt else null,
            trialLicenseId = if (isTrial) license.licenseId else null,
            expiresAt = expiresAt,
            licenseId = license.licenseId,
        )
    }

    private fun classifySafely(token: String, id: UUID): Classified = try {
        classify(token, id)
    } catch (_: Exception) {
        Classified.Invalid
    }

    /**
     * Que código é este, para ESTE aparelho? Só assinatura e aparelho, sem olhar relógio nenhum. O permanente vem
     * primeiro e com o relógio fixo; os planos com prazo (teste e pago) são verificados com `now = issuedAt` declarado
     * (a assinatura cobre o `issuedAt`, então declarar outro quebra a assinatura) e o vencimento é comparado depois,
     * com o "agora" efetivo: assim "vencido" (assinado de verdade) e "falsificado" não se confundem.
     */
    private fun classify(token: String, id: UUID): Classified {
        verifier.verify(token, id, id, ACTIVATION_CLOCK)?.takeIf { it.plan == "lifetime" }
            ?.let { return Classified.Lifetime(it) }
        val declared = declaredClaims(token) ?: return Classified.Invalid
        timedFor(token, id, declared.issuedAt)?.let { return it }
        if (acceptReviewCode && declared.deviceId == DeviceCode.REVIEW_DEVICE_ID) {
            val review = timedFor(token, DeviceCode.REVIEW_DEVICE_ID, declared.issuedAt) as? Classified.Paid
            return if (review != null && isWithinReviewLimit(review)) review else Classified.Invalid
        }
        // Assinatura e chave certas, mas de outro aparelho? A conferência continua sendo do LicenseVerifier:
        // só lemos o deviceId declarado para perguntar a ele com esse id.
        val claimed = declared.deviceId
        if (claimed != id) {
            val lifetimeOfOther = verifier.verify(token, claimed, claimed, ACTIVATION_CLOCK)?.plan == "lifetime"
            if (lifetimeOfOther || timedFor(token, claimed, declared.issuedAt) != null) return Classified.WrongDevice
        }
        return Classified.Invalid
    }

    private fun isWithinReviewLimit(paid: Classified.Paid): Boolean {
        val span = Duration.between(paid.license.issuedAt, paid.expiresAt)
        return !span.isNegative && span <= REVIEW_MAX_DURATION
    }

    private fun timedFor(token: String, id: UUID, issuedAt: Instant): Classified? {
        val license = verifier.verify(token, id, id, issuedAt) ?: return null
        val expiresAt = license.expiresAt ?: return null
        return when {
            license.plan == "trial" && license.status == "trialing" -> Classified.Trial(license, expiresAt)
            license.plan == "monthly" && license.status == "active" -> Classified.Paid(license, expiresAt)
            else -> null
        }
    }

    private class Declared(val deviceId: UUID, val issuedAt: Instant)

    /** Lê (sem confiar) o aparelho e o `issuedAt` que o código diz ter; quem confere é o [LicenseVerifier]. */
    private fun declaredClaims(token: String): Declared? = try {
        val payload = token.split('.')[1]
        val json = JSONObject(String(Base64.getUrlDecoder().decode(payload), Charsets.UTF_8))
        Declared(UUID.fromString(json.getString("deviceId")), Instant.parse(json.getString("issuedAt")))
    } catch (_: Exception) {
        null
    }
}
