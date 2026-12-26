package com.barberflow.app.ui

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Bundle
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.HealthPanel
import com.barberflow.app.activation.ActivationController
import com.barberflow.app.activation.ActivationRuntime
import com.barberflow.app.activation.MemoryActivationStore
import com.barberflow.app.activation.MemoryClockStore
import com.barberflow.app.activation.TestKeys
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.instalacao.RoboGuiaScreen
import com.barberflow.app.messaging.MessagingSettings
import com.barberflow.app.messaging.WHATSAPP_BUSINESS_PACKAGE
import com.barberflow.app.ui.theme.BarberTheme
import com.barberflow.licensing.DeviceCode
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

class HealthPanelHostActivity : ComponentActivity() {
    override fun getSystemService(name: String): Any? =
        if (returnNullPowerManager && name == Context.POWER_SERVICE) null else super.getSystemService(name)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val db = requireNotNull(database)
        setContent { BarberTheme { HealthPanel(db) } }
    }

    companion object {
        @Volatile var database: AppDatabase? = null
        @Volatile var returnNullPowerManager: Boolean = false
    }
}

class RoboGuiaHostActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { BarberTheme { RoboGuiaScreen(onBack = {}) } }
    }
}

@RunWith(FreshSandboxRunner::class)
@Config(
    sdk = [34],
    shadows = [
        FaultyPowerManagerShadow::class,
        FaultySettingsSecureShadow::class,
        RecordingNotificationManagerShadow::class,
    ],
)
class DiagnosticoEOuvinteUiTest {
    @get:Rule val temporary = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private var controller: ActivityController<out ComponentActivity>? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        FaultyPowerManagerShadow.resetState()
        FaultySettingsSecureShadow.resetState()
        RecordingNotificationManagerShadow.resetState()
        HealthPanelHostActivity.returnNullPowerManager = false
        Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ANDROID_ID, "0123456789abcdef")
        Settings.Secure.putString(
            context.contentResolver,
            "enabled_notification_listeners",
            "${context.packageName}/com.barberflow.app.messaging.WhatsAppNotificationService",
        )
        val deviceId = DeviceCode.deviceIdFor("0123456789abcdef", context.packageName)
        val keys = TestKeys(temporary.newFolder("vault-${System.nanoTime()}"))
        val token = keys.issuer().issue(deviceId)
        ActivationRuntime.setForTest(
            ActivationController(MemoryActivationStore(token), keys.verifier, { deviceId }, MemoryClockStore()),
        )
        context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("robot_watch", Context.MODE_PRIVATE).edit().clear().commit()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        db.openHelper.writableDatabase
        HealthPanelHostActivity.database = db
    }

    @After
    fun tearDown() {
        controller?.let { runCatching { it.pause().stop().destroy() } }
        HealthPanelHostActivity.database = null
        HealthPanelHostActivity.returnNullPowerManager = false
        FaultyPowerManagerShadow.resetState()
        FaultySettingsSecureShadow.resetState()
        RecordingNotificationManagerShadow.resetState()
        ActivationRuntime.resetForTest()
        MessagingSettings(context).setListenerConnected(false)
        db.close()
    }

    private fun <T : ComponentActivity> launch(activityClass: Class<T>): T {
        val started = Robolectric.buildActivity(activityClass).setup()
        controller = started
        settle()
        return started.get()
    }

    private fun settle() {
        repeat(3) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            flushPendingLayout()
        }
    }

    @OptIn(InternalComposeUiApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
    private fun flushPendingLayout() {
        val activity = controller?.get() ?: return
        val decor = activity.window.decorView
        if (decor.isAttachedToWindow) findRoot(decor)?.measureAndLayoutForTest()
    }

    @OptIn(InternalComposeUiApi::class)
    private fun findRoot(view: View): RootForTest? {
        if (view is RootForTest) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) findRoot(view.getChildAt(i))?.let { return it }
        }
        return null
    }

    @OptIn(InternalComposeUiApi::class)
    private fun SemanticsNode.walk(): Sequence<SemanticsNode> = sequence {
        yield(this@walk)
        children.forEach { yieldAll(it.walk()) }
    }

    @OptIn(InternalComposeUiApi::class)
    private fun texts(activity: ComponentActivity): List<String> =
        requireNotNull(findRoot(activity.window.decorView)?.semanticsOwner?.rootSemanticsNode)
            .walk()
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text } }
            .toList()

    private fun awaitCondition(description: String, condition: () -> Boolean) {
        var tries = 0
        while (!condition() && tries++ < 200) {
            Thread.sleep(25)
            settle()
        }
        assertTrue(description, condition())
    }

    private fun ComponentActivity.shows(vararg expected: String) {
        awaitCondition("esperava ${expected.toList()}; tem: ${texts(this)}") {
            val on = texts(this)
            expected.all { text -> on.any { it.contains(text) } }
        }
    }

    private fun ComponentActivity.doesNotShow(vararg unexpected: String) {
        val on = texts(this)
        for (text in unexpected) {
            assertFalse("não esperava '$text'; tem: $on", on.any { it.contains(text) })
        }
    }

    @Test
    fun `HealthPanel survives null PowerManager without destroying diagnostic snapshot`() {
        HealthPanelHostActivity.returnNullPowerManager = true

        val activity = launch(HealthPanelHostActivity::class.java)

        activity.shows(
            "Estado atualizado localmente.",
            "Automação:",
            "Bateria: estado não consultado",
        )
        activity.doesNotShow("Não foi possível consultar o diagnóstico. Tente atualizar.")
    }

    @Test
    fun `HealthPanel survives PowerManager SecurityException off main thread without destroying snapshot`() {
        FaultyPowerManagerShadow.throwOnBatteryCheck = true

        val activity = launch(HealthPanelHostActivity::class.java)

        activity.shows(
            "Estado atualizado localmente.",
            "Automação:",
            "Bateria: estado não consultado",
        )
        activity.doesNotShow("Não foi possível consultar o diagnóstico. Tente atualizar.")
        assertEquals(
            "PowerManager.isIgnoringBatteryOptimizations não pode rodar na thread principal",
            0,
            FaultyPowerManagerShadow.batteryCheckMainThreadCalls.get(),
        )
        assertTrue(
            "esperava ao menos uma chamada de bateria fora da thread principal",
            FaultyPowerManagerShadow.batteryCheckOffMainCalls.get() >= 1,
        )
    }

    @Test
    fun `HealthPanel survives listener permission SecurityException and shows permission pending`() {
        FaultySettingsSecureShadow.throwOnListenerPackages = true

        val activity = launch(HealthPanelHostActivity::class.java)

        activity.shows(
            "Estado atualizado localmente.",
            "Notificações: permissão pendente",
        )
        activity.doesNotShow(
            "permissão concedida",
            "Não foi possível consultar o diagnóstico. Tente atualizar.",
        )
    }

    @Test
    fun `RoboGuiaScreen survives listener permission SecurityException and stays on step 2`() {
        val info = PackageInfo().apply {
            packageName = WHATSAPP_BUSINESS_PACKAGE
            applicationInfo = ApplicationInfo().apply { packageName = WHATSAPP_BUSINESS_PACKAGE }
        }
        shadowOf(context.packageManager).installPackage(info)
        MessagingSettings(context).apply {
            operationalEnabled = true
            paused = false
            setListenerConnected(true)
        }
        FaultySettingsSecureShadow.throwOnListenerPackages = true

        val activity = launch(RoboGuiaHostActivity::class.java)

        activity.shows("Passo 2 de 3", "Liberar as notificações")
        activity.doesNotShow("Pronto! O robô está respondendo seus clientes.")
    }

    @Test
    fun `RoboGuiaScreen never checks listener access or alert state on main thread`() {
        // Sem acesso liberado, o guia permanece no passo 2 (evita o indicador infinito do passo 3 no Robolectric).
        Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", "")
        MessagingSettings(context).apply {
            operationalEnabled = true
            paused = true
            setListenerConnected(false)
        }

        val activity = launch(RoboGuiaHostActivity::class.java)
        activity.shows("Passo 2 de 3")
        awaitCondition("esperava leitura do ouvinte e dos avisos em IO") {
            FaultySettingsSecureShadow.listenerCheckOffMainCalls.get() >= 1 &&
                RecordingNotificationManagerShadow.areNotificationsEnabledOffMainCalls.get() >= 1
        }
        assertEquals(
            "getEnabledListenerPackages não pode rodar na thread principal durante abertura de RoboGuiaScreen",
            0,
            FaultySettingsSecureShadow.listenerCheckMainThreadCalls.get(),
        )
        assertEquals(
            "areNotificationsEnabled não pode rodar na thread principal durante abertura de RoboGuiaScreen",
            0,
            RecordingNotificationManagerShadow.areNotificationsEnabledMainThreadCalls.get(),
        )

        // Também valida a retomada (ON_RESUME -> scope.launch { atualizarEstados() }).
        val listenerOffBefore = FaultySettingsSecureShadow.listenerCheckOffMainCalls.get()
        val alertsOffBefore = RecordingNotificationManagerShadow.areNotificationsEnabledOffMainCalls.get()
        controller!!.pause(); settle()
        controller!!.resume(); settle()
        awaitCondition("esperava nova leitura em IO ao retomar RoboGuiaScreen") {
            FaultySettingsSecureShadow.listenerCheckOffMainCalls.get() > listenerOffBefore &&
                RecordingNotificationManagerShadow.areNotificationsEnabledOffMainCalls.get() > alertsOffBefore
        }
        assertEquals(
            "getEnabledListenerPackages não pode rodar na thread principal na retomada de RoboGuiaScreen",
            0,
            FaultySettingsSecureShadow.listenerCheckMainThreadCalls.get(),
        )
        assertEquals(
            "areNotificationsEnabled não pode rodar na thread principal na retomada de RoboGuiaScreen",
            0,
            RecordingNotificationManagerShadow.areNotificationsEnabledMainThreadCalls.get(),
        )
    }
}
