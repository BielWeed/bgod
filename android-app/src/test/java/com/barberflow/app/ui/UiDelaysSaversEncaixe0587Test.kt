package com.barberflow.app.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.SaverScope
import com.barberflow.app.agenda.lerEncaixeForaDaThreadPrincipal
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Contratos da Fatia 3 da 0.5.87 (fix-0587-ui-delays-savers-encaixe):
 * - BooleanStateSaver compartilhado em ui/BooleanStateSaver.kt preservando valor imutavel (true/false);
 * - Adocao consistente do BooleanStateSaver compartilhado em BarbeariaScreen, ClienteDetalheSheet,
 *   ClienteEditarSheet, FilePickerGuard, RemarcarSheet e RoboGuiaScreen;
 * - Delays de UI/polling em OnboardingPanel, RobotStatus e OperationalApp.feedbackDelay usando
 *   withContext(Dispatchers.Main.immediate);
 * - EncaixePrefs iniciando com valor padrao (sem abrir SharedPreferences na main thread) e movendo
 *   abertura, registro de listener e leituras para Dispatchers.IO com protecao contra sobrescrita atrasada.
 */
class UiDelaysSaversEncaixe0587Test {
    private val moduleDir: File =
        listOf(File("."), File("android-app")).first { File(it, "src/main/AndroidManifest.xml").isFile }

    private fun read(relativePath: String): String =
        File(moduleDir, relativePath).readText().replace("\r\n", "\n")

    @Test
    fun `boolean state saver saves and restores true and false as independent mutable states`() {
        val allowAll = SaverScope { true }

        val originalTrue = mutableStateOf(true)
        val savedTrue = with(BooleanStateSaver) { allowAll.save(originalTrue) }
        assertEquals(true, savedTrue)
        // Simula onDispose mutando o estado vivo depois do save no Bundle.
        originalTrue.value = false
        val restoredTrue = requireNotNull(BooleanStateSaver.restore(requireNotNull(savedTrue)))
        assertNotSame(originalTrue, restoredTrue)
        assertTrue("valor restaurado deve seguir true mesmo apos mutacao do original", restoredTrue.value)

        val originalFalse = mutableStateOf(false)
        val savedFalse = with(BooleanStateSaver) { allowAll.save(originalFalse) }
        assertEquals(false, savedFalse)
        originalFalse.value = true
        val restoredFalse = requireNotNull(BooleanStateSaver.restore(requireNotNull(savedFalse)))
        assertNotSame(originalFalse, restoredFalse)
        assertFalse("valor restaurado deve seguir false mesmo apos mutacao do original", restoredFalse.value)
    }

    @Test
    fun `boolean state saver starts clean when restored from default false after dirty mutation`() {
        val allowAll = SaverScope { true }
        val clean = mutableStateOf(false)
        val savedClean = requireNotNull(with(BooleanStateSaver) { allowAll.save(clean) })
        // Estado sujo antes da restauracao nao pode vazar para a nova instancia restaurada.
        clean.value = true
        val restored = requireNotNull(BooleanStateSaver.restore(savedClean))
        assertFalse(restored.value)
        restored.value = true
        assertTrue(restored.value)
    }

    @Test
    fun `shared boolean state saver replaces local copies and covers all six files`() {
        val saverSrc = read("src/main/java/com/barberflow/app/ui/BooleanStateSaver.kt")
        assertTrue(saverSrc.contains("package com.barberflow.app.ui"))
        assertTrue(saverSrc.contains("internal val BooleanStateSaver: Saver<MutableState<Boolean>, Boolean>"))

        val mainKotlinFiles = File(moduleDir, "src/main/java")
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .toList()
        val privateCopies = mainKotlinFiles.filter { file ->
            file.readText().contains("private val BooleanStateSaver")
        }.map { it.relativeTo(moduleDir).path.replace('\\', '/') }
        assertEquals("nao pode restar copia privada de BooleanStateSaver", emptyList<String>(), privateCopies)

        val externalConsumers = listOf(
            "src/main/java/com/barberflow/app/screens/BarbeariaScreen.kt",
            "src/main/java/com/barberflow/app/clientesconversas/ClienteDetalheSheet.kt",
            "src/main/java/com/barberflow/app/clientesconversas/ClienteEditarSheet.kt",
            "src/main/java/com/barberflow/app/agenda/RemarcarSheet.kt",
            "src/main/java/com/barberflow/app/instalacao/RoboGuiaScreen.kt",
        )
        for (path in externalConsumers) {
            val src = read(path)
            assertTrue("$path deve importar com.barberflow.app.ui.BooleanStateSaver", src.contains("import com.barberflow.app.ui.BooleanStateSaver"))
            assertTrue("$path deve passar saver = BooleanStateSaver", src.contains("saver = BooleanStateSaver"))
        }

        val filePicker = read("src/main/java/com/barberflow/app/ui/FilePickerGuard.kt")
        assertTrue(
            "FilePickerGuard deve usar saver = BooleanStateSaver em inFlightState",
            filePicker.contains("val inFlightState = rememberSaveable(saver = BooleanStateSaver) { mutableStateOf(false) }"),
        )

        val remarcar = read("src/main/java/com/barberflow/app/agenda/RemarcarSheet.kt")
        for (name in listOf(
            "pendingDbAcknowledge",
            "userSelectedTargetDate",
            "userClearedInitialTargetDate",
            "showDatePicker",
            "showTimePicker",
            "confirmCancel",
            "savingCancel",
        )) {
            assertTrue(
                "RemarcarSheet deve usar BooleanStateSaver em $name",
                remarcar.contains("var $name by rememberSaveable(appointment.id, saver = BooleanStateSaver) { mutableStateOf(false) }"),
            )
        }

        val roboGuia = read("src/main/java/com/barberflow/app/instalacao/RoboGuiaScreen.kt")
        assertTrue(
            "RoboGuiaScreen deve usar BooleanStateSaver em aguardandoAvisos",
            roboGuia.contains("var aguardandoAvisos by rememberSaveable(saver = BooleanStateSaver) { mutableStateOf(false) }"),
        )
    }

    @Test
    fun `onboarding robot status and feedback delay wrap delays in Dispatchers Main immediate`() {
        val onboarding = read("src/main/java/com/barberflow/app/OnboardingPanel.kt")
        assertTrue(onboarding.contains("withContext(Dispatchers.Main.immediate) { delay(1500) }"))
        assertEquals(emptyList<String>(), findBareDelays("src/main/java/com/barberflow/app/OnboardingPanel.kt", onboarding))

        val robotStatus = read("src/main/java/com/barberflow/app/messaging/RobotStatus.kt")
        assertTrue(robotStatus.contains("withContext(Dispatchers.Main.immediate) { delay(1500) }"))
        assertEquals(emptyList<String>(), findBareDelays("src/main/java/com/barberflow/app/messaging/RobotStatus.kt", robotStatus))

        val operationalApp = read("src/main/java/com/barberflow/app/OperationalApp.kt")
        assertTrue(
            "feedbackDelay deve usar Dispatchers.Main.immediate",
            operationalApp.contains(
                "internal var feedbackDelay: suspend (Long) -> Unit = { withContext(Dispatchers.Main.immediate) { delay(it) } }",
            ),
        )
    }

    @Test
    fun `encaixe prefs helper runs reads off the calling thread and returns exact boolean`() {
        val caller = Thread.currentThread()
        val threads = mutableListOf<Thread?>()
        val resultTrue = runBlocking {
            lerEncaixeForaDaThreadPrincipal {
                threads += Thread.currentThread()
                true
            }
        }
        val resultFalse = runBlocking {
            lerEncaixeForaDaThreadPrincipal {
                threads += Thread.currentThread()
                false
            }
        }
        assertTrue(resultTrue)
        assertFalse(resultFalse)
        for (readThread in threads) {
            assertNotNull(readThread)
            assertNotEquals("leitura de encaixe nao pode rodar na thread chamadora", caller, readThread)
            assertTrue("leitura deve rodar no pool IO", readThread!!.name.contains("DefaultDispatcher"))
        }
    }

    @Test
    // Contrato atualizado na 0.5.91: abertura, registro e leituras iniciais saem da main thread para Dispatchers.IO.
    fun `encaixe prefs starts from memory and moves every read off main thread`() {
        val src = read("src/main/java/com/barberflow/app/agenda/EncaixePrefs.kt")
        val ouvinteSrc = read("src/main/java/com/barberflow/app/agenda/EncaixeNoAparelho.kt")
        assertFalse(
            "composicao inicial nao deve abrir barber_flow_agenda na main thread",
            src.contains("EncaixeStateHolder(mutableStateOf(permitirEncaixe(appContext)))"),
        )
        val effect = src.substringAfter("DisposableEffect(appContext, lifecycleOwner, holder)")
        assertFalse(
            "DisposableEffect nao deve abrir SharedPreferences na main thread",
            effect.substringBefore("withContext(Dispatchers.IO)").contains("encaixePrefs(appContext)"),
        )
        assertTrue(
            "primeiro quadro inicia com o valor conhecido em memoria e registra/le em Dispatchers.IO",
            src.contains("EncaixeStateHolder(mutableStateOf(encaixeDoPrimeiroQuadro(appContext)))") &&
                src.contains("withContext(Dispatchers.IO)") &&
                src.contains("ouvirChave(prefs, KEY_PERMITIR_ENCAIXE) { refreshOnIo() }") &&
                ouvinteSrc.contains("prefs.registerOnSharedPreferenceChangeListener(ouvinte)") &&
                ouvinteSrc.contains("prefs.unregisterOnSharedPreferenceChangeListener(ouvinte)"),
        )
        assertFalse("nao deve manter syncOnMain lendo SharedPreferences na main thread", src.contains("fun syncOnMain()"))
        assertFalse(
            "DisposableEffect nao deve atribuir state.value = permitirEncaixe direto na main thread",
            src.contains("state.value = permitirEncaixe(appContext)"),
        )
        assertFalse(
            "mainHandler.post nao deve reler permitirEncaixe na main thread",
            src.contains("runCatching { permitirEncaixe(appContext) }"),
        )
        assertTrue(
            "listener e ON_RESUME devem atualizar via IO",
            src.contains("fun refreshOnIo()") &&
                src.contains("lerEncaixeForaDaThreadPrincipal { permitirEncaixe(appContext) }"),
        )
        assertTrue(
            "atualizacoes assincronas devem descartar leituras atrasadas com requestSeq e appliedSeq",
            src.contains("holder.requestSeq.incrementAndGet()") &&
                src.contains("seq > holder.appliedSeq.get()") &&
                src.contains("writeSeq > holder.appliedSeq.get()"),
        )
    }

    private fun findBareDelays(path: String, src: String): List<String> = buildList {
        src.lines().forEachIndexed { idx, line ->
            val trimmed = line.trim()
            if (!trimmed.contains("delay(")) return@forEachIndexed
            if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
            if (!trimmed.contains("withContext(Dispatchers.Main.immediate) { delay(")) {
                add("$path:${idx + 1}: $trimmed")
            }
        }
    }
}
