package com.barberflow.app.instalacao

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Contratos estaticos da Fatia 3 da 0.5.86 (fix-0586-mainthread-prefs):
 * - ActivationController.initialize tem fast-path lock-free via initializedHealthy;
 * - BateriaScreen, UpdatePanel e OperationalApp nao abrem/leem SharedPreferences nem IPC na composicao/ON_RESUME;
 * - RoboGuiaScreen le listenerConnected em IO e serializa atualizarEstados com Mutex;
 * - Todos os delay() de UI/polling nos arquivos da fatia estao envolvidos em withContext(Dispatchers.Main.immediate)
 *   (ou Dispatchers.IO em outboxCountsResilientFlow).
 */
class MainThreadPrefs0586Test {
    private val moduleDir: File =
        listOf(File("."), File("android-app")).first { File(it, "src/main/AndroidManifest.xml").isFile }

    private fun read(relativePath: String): String =
        File(moduleDir, relativePath).readText().replace("\r\n", "\n")

    @Test
    fun `activation controller initialize checks initializedHealthy fast path before mutex`() {
        val src = read("src/main/java/com/barberflow/app/activation/ActivationController.kt")
        assertTrue(src.contains("@Volatile private var initializedHealthy = false"))
        val initBody = src.substringAfter("suspend fun initialize() {").substringBefore("fun view():")
        val fastPathIdx = initBody.indexOf("if (initializedHealthy && state.let { it.initialized && !it.storageProblem }) return")
        val lockIdx = initBody.indexOf("mutex.withLock")
        assertTrue("fast-path deve existir antes do mutex.withLock", fastPathIdx in 0 until lockIdx)
        val persistIdx = initBody.indexOf("persistClockIfChanged(freshBoot)")
        val healthyTrueIdx = initBody.indexOf("initializedHealthy = !diskState.storageProblem")
        assertTrue("initializedHealthy so deve ser marcado apos persistClockIfChanged", healthyTrueIdx > persistIdx && persistIdx >= 0)
        assertTrue("deactivate deve zerar initializedHealthy antes de gravar storageProblem", src.contains("if (!cleared) initializedHealthy = false"))
    }

    @Test
    fun `bateria screen loads prefs power manager and cancels reminder off the main thread`() {
        val src = read("src/main/java/com/barberflow/app/instalacao/BateriaScreen.kt")
        assertFalse(
            "nao pode chamar lerBateriaLivre na composicao inicial",
            src.contains("mutableStateOf(lerBateriaLivre(context))"),
        )
        assertFalse(
            "nao pode ler KEY_PASSO2_FEITO na composicao inicial",
            src.contains("mutableStateOf(prefs.getBoolean(KEY_PASSO2_FEITO, false))"),
        )
        assertFalse(
            "nao pode ler KEY_PASSO3_FEITO na composicao inicial",
            src.contains("mutableStateOf(prefs.getBoolean(KEY_PASSO3_FEITO, false))"),
        )
        assertTrue(
            "ON_RESUME deve carregar preferencias e BatteryReminder.cancel dentro de Dispatchers.IO",
            src.contains("withContext(Dispatchers.IO)") &&
                src.contains("BatteryReminder.cancel(appContext)") &&
                src.contains("lerBateriaLivre(appContext)"),
        )
        assertTrue(
            "nao deve renderizar cartoes de passo antes do primeiro carregamento",
            src.contains("if (!carregado)"),
        )
    }

    @Test
    fun `update panel reads update alerts enabled off the main thread`() {
        val src = read("src/main/java/com/barberflow/app/update/UpdatePanel.kt")
        assertFalse(
            "nao pode ler areAlertsEnabled na composicao inicial",
            src.contains("mutableStateOf(UpdateNotification.areAlertsEnabled(context))"),
        )
        assertFalse(
            "nao pode ler areAlertsEnabled direto no ON_RESUME",
            Regex("""ON_RESUME\s*->\s*\{\s*updateAlertsEnabled\s*=""").containsMatchIn(src),
        )
        assertTrue(
            "areAlertsEnabled deve rodar em Dispatchers.IO",
            src.contains("withContext(Dispatchers.IO) { UpdateNotification.areAlertsEnabled(appContext) }"),
        )
    }

    @Test
    fun `robo guia reads listenerConnected off main thread and guards concurrent atualizarEstados`() {
        val src = read("src/main/java/com/barberflow/app/instalacao/RoboGuiaScreen.kt")
        assertTrue(
            "listenerConnected deve ser lido fora da thread principal",
            src.contains("val servicoAgora = lerForaDaThreadPrincipal { settings.listenerConnected }"),
        )
        assertFalse(
            "nao deve atribuir settings.listenerConnected direto fora do IO reader",
            src.contains("servicoConectado = settings.listenerConnected"),
        )
        assertTrue(
            "atualizarEstados deve evitar disparo duplo concorrente com Mutex e coalescing",
            src.contains("val atualizarMutex = remember { Mutex() }") &&
                src.contains("val atualizarPendente = remember { AtomicBoolean(false) }") &&
                src.contains("while (atualizarMutex.tryLock())"),
        )
    }

    @Test
    fun `operational app avoids opening onboarding and messaging safety prefs on main thread composition`() {
        val src = read("src/main/java/com/barberflow/app/OperationalApp.kt")
        assertFalse(
            "nao pode abrir onboarding na composicao",
            src.contains("remember { context.getSharedPreferences(\"onboarding\""),
        )
        assertFalse(
            "nao pode abrir messaging_safety na main thread no DisposableEffect",
            Regex("""DisposableEffect\(context\)\s*\{\s*val appContext = [^\n]+\n\s*val messagingPrefs = appContext\.getSharedPreferences""").containsMatchIn(src),
        )
        assertTrue(
            "onboarding deve ser carregado em Dispatchers.IO",
            src.contains("context.getSharedPreferences(\"onboarding\", Context.MODE_PRIVATE)"),
        )
        assertTrue(
            "messaging_safety deve ser aberto em Dispatchers.IO",
            src.contains("appContext.getSharedPreferences(\"messaging_safety\", Context.MODE_PRIVATE)"),
        )
        assertTrue(
            "OperationalApp deve aguardar onboardingLoaded antes de montar AppShell para nao piscar onboarding",
            src.contains("if (!onboardingLoaded)"),
        )
    }

    @Test
    fun `ui polling delays in slice files are wrapped in Dispatchers Main immediate or IO`() {
        val files = listOf(
            "src/main/java/com/barberflow/app/activation/ActivationPanel.kt",
            "src/main/java/com/barberflow/app/instalacao/RoboGuiaScreen.kt",
            "src/main/java/com/barberflow/app/instalacao/FuncionamentoScreen.kt",
            "src/main/java/com/barberflow/app/instalacao/InstalacaoComponents.kt",
            "src/main/java/com/barberflow/app/screens/InstalacaoScreen.kt",
            "src/main/java/com/barberflow/app/OperationalApp.kt",
        )
        val bareDelays = mutableListOf<String>()
        for (path in files) {
            val lines = read(path).lines()
            lines.forEachIndexed { idx, line ->
                val trimmed = line.trim()
                if (!trimmed.contains("delay(")) return@forEachIndexed
                if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
                // A costura de teste feedbackDelay nao e polling de UI.
                if (trimmed.contains("internal var feedbackDelay")) return@forEachIndexed
                val wrapped = trimmed.contains("withContext(Dispatchers.Main.immediate) { delay(") ||
                    trimmed.contains("withContext(Dispatchers.IO) { delay(")
                if (!wrapped) {
                    bareDelays += "$path:${idx + 1}: $trimmed"
                }
            }
        }
        assertEquals("delays de UI sem withContext(Dispatchers.Main.immediate ou IO)", emptyList<String>(), bareDelays)
    }
}
