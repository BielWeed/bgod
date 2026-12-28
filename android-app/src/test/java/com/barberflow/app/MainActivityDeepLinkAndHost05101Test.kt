package com.barberflow.app

import android.content.Context
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.InstallItem
import com.barberflow.app.ui.shell.MainTab
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MainActivityDeepLinkAndHost05101Test {
    @Test(timeout = 30_000)
    fun `MainActivity atribui sequencia monotonica compartilhada e preserva no Bundle`() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            controller.newIntent(MainActivity.openTabIntent(app, MainTab.CLIENTES))
            controller.newIntent(MainActivity.openUpdatesIntent(app))
            controller.newIntent(MainActivity.openBateriaIntent(app))

            val saved = Bundle()
            controller.saveInstanceState(saved)
            assertEquals(1, saved.getInt("open_tab_request", -1))
            assertEquals(2, saved.getInt("open_updates_request", -1))
            assertEquals(3, saved.getInt("open_bateria_request", -1))
            assertEquals(3, saved.getInt("notification_request_seq", -1))
            assertEquals(MainTab.CLIENTES.name, saved.getString("open_tab_name"))

            controller.recreate()
            controller.newIntent(MainActivity.openRoboGuiaIntent(app))
            val savedAfterRecreate = Bundle()
            controller.saveInstanceState(savedAfterRecreate)
            assertEquals(4, savedAfterRecreate.getInt("open_robo_guia_request", -1))
            assertEquals(4, savedAfterRecreate.getInt("notification_request_seq", -1))
        } finally {
            controller.destroy()
        }
    }

    @Test(timeout = 30_000)
    fun `MainActivity multi-extra onNewIntent mantem prioridade de onCreate`() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val multi = MainActivity.openTabIntent(app, MainTab.HOJE)
                .putExtra(MainActivity.EXTRA_OPEN_BATERIA, true)
                .putExtra(MainActivity.EXTRA_OPEN_ROBO_GUIA, true)
                .putExtra(MainActivity.EXTRA_OPEN_ACTIVATION, true)
                .putExtra(MainActivity.EXTRA_OPEN_UPDATES, true)
            controller.newIntent(multi)

            val saved = Bundle()
            controller.saveInstanceState(saved)
            assertEquals(1, saved.getInt("open_tab_request", -1))
            assertEquals(2, saved.getInt("open_bateria_request", -1))
            assertEquals(3, saved.getInt("open_robo_guia_request", -1))
            assertEquals(4, saved.getInt("open_activation_request", -1))
            assertEquals(5, saved.getInt("open_updates_request", -1))
            assertEquals(5, saved.getInt("notification_request_seq", -1))
        } finally {
            controller.destroy()
        }
    }

    @Test(timeout = 30_000)
    fun `OpenRequestTrackerState escolhe sempre o pedido mais recente nas duas direcoes`() {
        // Direção 1: UPDATES(1) chega antes de TAB(2)
        val tracker1 = OpenRequestTrackerState().observe(
            openUpdatesRequest = 1,
            openActivationRequest = 0,
            openRoboGuiaRequest = 0,
            openBateriaRequest = 0,
            openTabRequest = 2,
        )
        assertEquals(
            Destination.Tab(MainTab.CLIENTES),
            tracker1.latestPendingDestination(
                openUpdatesRequest = 1,
                handledOpenUpdatesRequest = 0,
                openActivationRequest = 0,
                handledOpenActivationRequest = 0,
                openRoboGuiaRequest = 0,
                handledOpenRoboGuiaRequest = 0,
                openBateriaRequest = 0,
                handledOpenBateriaRequest = 0,
                openTabRequest = 2,
                handledOpenTabRequest = 0,
                openTab = MainTab.CLIENTES,
            ),
        )

        // Direção 2: TAB(1) chega antes de UPDATES(2)
        val tracker2 = OpenRequestTrackerState().observe(
            openUpdatesRequest = 2,
            openActivationRequest = 0,
            openRoboGuiaRequest = 0,
            openBateriaRequest = 0,
            openTabRequest = 1,
        )
        assertEquals(
            Destination.InstalacaoItem(InstallItem.ATUALIZACOES),
            tracker2.latestPendingDestination(
                openUpdatesRequest = 2,
                handledOpenUpdatesRequest = 0,
                openActivationRequest = 0,
                handledOpenActivationRequest = 0,
                openRoboGuiaRequest = 0,
                handledOpenRoboGuiaRequest = 0,
                openBateriaRequest = 0,
                handledOpenBateriaRequest = 0,
                openTabRequest = 1,
                handledOpenTabRequest = 0,
                openTab = MainTab.CLIENTES,
            ),
        )

        // Repetição de canal: UPDATES(1) -> TAB(2) -> UPDATES(3)
        val tracker3 = tracker1.observe(
            openUpdatesRequest = 3,
            openActivationRequest = 0,
            openRoboGuiaRequest = 0,
            openBateriaRequest = 0,
            openTabRequest = 2,
        )
        assertEquals(
            Destination.InstalacaoItem(InstallItem.ATUALIZACOES),
            tracker3.latestPendingDestination(
                openUpdatesRequest = 3,
                handledOpenUpdatesRequest = 0,
                openActivationRequest = 0,
                handledOpenActivationRequest = 0,
                openRoboGuiaRequest = 0,
                handledOpenRoboGuiaRequest = 0,
                openBateriaRequest = 0,
                handledOpenBateriaRequest = 0,
                openTabRequest = 2,
                handledOpenTabRequest = 0,
                openTab = MainTab.CLIENTES,
            ),
        )

        // TAB com openTab == null não engole UPDATES pendente.
        assertEquals(
            Destination.InstalacaoItem(InstallItem.ATUALIZACOES),
            tracker1.latestPendingDestination(
                openUpdatesRequest = 1,
                handledOpenUpdatesRequest = 0,
                openActivationRequest = 0,
                handledOpenActivationRequest = 0,
                openRoboGuiaRequest = 0,
                handledOpenRoboGuiaRequest = 0,
                openBateriaRequest = 0,
                handledOpenBateriaRequest = 0,
                openTabRequest = 2,
                handledOpenTabRequest = 0,
                openTab = null,
            ),
        )

        // Round-trip do encode/decode e fallback para array inválido.
        val encoded = tracker3.encode()
        assertEquals(tracker3, OpenRequestTrackerState.decode(encoded))
        assertEquals(OpenRequestTrackerState(), OpenRequestTrackerState.decode(null))
        assertEquals(OpenRequestTrackerState(), OpenRequestTrackerState.decode(intArrayOf(1, 2, 3)))
        assertNull(
            OpenRequestTrackerState().latestPendingDestination(
                openUpdatesRequest = 0,
                handledOpenUpdatesRequest = 0,
                openActivationRequest = 0,
                handledOpenActivationRequest = 0,
                openRoboGuiaRequest = 0,
                handledOpenRoboGuiaRequest = 0,
                openBateriaRequest = 0,
                handledOpenBateriaRequest = 0,
                openTabRequest = 0,
                handledOpenTabRequest = 0,
                openTab = null,
            ),
        )
    }

    @Test(timeout = 30_000)
    fun `distinctSafeDatabaseFlow deduplica emissoes iguais trata Exception e relanca CancellationException`() = runBlocking {
        val values = distinctSafeDatabaseFlow(
            create = { flowOf(listOf("a"), listOf("a"), listOf("b"), listOf("b"), listOf("a")) },
        ).toList()
        assertEquals(listOf(listOf("a"), listOf("b"), listOf("a")), values)

        val failures = AtomicInteger(0)
        val afterFailure = distinctSafeDatabaseFlow<List<String>>(
            create = { flow { throw IllegalStateException("falha de leitura") } },
            onFailure = { failures.incrementAndGet() },
        ).toList()
        assertEquals(emptyList<List<String>>(), afterFailure)
        assertEquals(1, failures.get())

        try {
            distinctSafeDatabaseFlow<List<String>>(
                create = { flow { throw CancellationException("cancelado") } },
                onFailure = { failures.incrementAndGet() },
            ).toList()
            fail("esperava CancellationException relancada")
        } catch (_: CancellationException) {
            // esperado
        }
        assertEquals("CancellationException nao deve disparar onFailure", 1, failures.get())
    }

    @Test(timeout = 30_000)
    fun `purgeStaleExportTempFiles remove arquivo antigo e futuro alem da tolerancia preservando recentes`() {
        val dir = java.nio.file.Files.createTempDirectory("bf-purge-test-").toFile()
        try {
            val nowMs = 1_700_000_000_000L
            val tooOld = File(dir, "barber-flow-export-old.json.tmp").apply {
                writeText("old")
                setLastModified(nowMs - EXPORT_TEMP_MAX_AGE_MS - 1_000L)
            }
            val boundaryOld = File(dir, "barber-flow-export-boundary-old.json.tmp").apply {
                writeText("boundary-old")
                setLastModified(nowMs - EXPORT_TEMP_MAX_AGE_MS)
            }
            val recentFuture = File(dir, "barber-flow-export-recent-future.json.tmp").apply {
                writeText("recent-future")
                setLastModified(nowMs + FUTURE_EXPORT_TEMP_TOLERANCE_MS)
            }
            val tooFarFuture = File(dir, "barber-flow-export-far-future.json.tmp").apply {
                writeText("far-future")
                setLastModified(nowMs + FUTURE_EXPORT_TEMP_TOLERANCE_MS + 1_000L)
            }
            val unrelated = File(dir, "outro-arquivo.tmp").apply {
                writeText("keep")
                setLastModified(nowMs + FUTURE_EXPORT_TEMP_TOLERANCE_MS + 60_000L)
            }

            purgeStaleExportTempFiles(dir, nowMs = nowMs)

            assertFalse("arquivo antigo acima do limite deve ser removido", tooOld.exists())
            assertTrue("arquivo no limite exato de idade deve ser mantido", boundaryOld.exists())
            assertTrue("arquivo dentro da tolerancia futura deve ser mantido", recentFuture.exists())
            assertFalse("arquivo futuro alem da tolerancia deve ser removido", tooFarFuture.exists())
            assertTrue("arquivo de outro prefixo nao deve ser removido", unrelated.exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
