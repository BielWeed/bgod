package com.barberflow.app.messaging

import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Bundle
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.activation.ActivationResult
import com.barberflow.app.activation.ActivationRuntime
import com.barberflow.app.activation.TestKeys
import com.barberflow.app.instalacao.AVISO_PERGUNTA_NOTIFICACAO
import com.barberflow.app.instalacao.RoboGuiaScreen
import com.barberflow.app.instalacao.WHATSAPP_BUSINESS_PACKAGE
import com.barberflow.app.ui.FreshSandboxRunner
import com.barberflow.app.ui.theme.BarberTheme
import com.barberflow.licensing.DeviceCode
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.time.Duration

class AlertsPermissionTestActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val content = requireNotNull(contentProvider)
        setContent { BarberTheme { content() } }
    }

    companion object {
        var contentProvider: (@Composable () -> Unit)? = null
    }
}

@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h900dp")
class AlertsPermissionUiTest {
    private var controller: ActivityController<AlertsPermissionTestActivity>? = null

    @After
    fun tearDown() {
        controller?.let { runCatching { it.pause().stop().destroy() } }
        shadowOf(Looper.getMainLooper()).idle()
        controller = null
        AlertsPermissionTestActivity.contentProvider = null
        ActivationRuntime.resetForTest()
    }

    private fun launch(content: @Composable () -> Unit): AlertsPermissionTestActivity {
        AlertsPermissionTestActivity.contentProvider = content
        val started = Robolectric.buildActivity(AlertsPermissionTestActivity::class.java).setup()
        controller = started
        settle()
        return started.get()
    }

    @OptIn(InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
    private fun settle() {
        repeat(3) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            val activity = controller?.get() ?: return@repeat
            val windows = listOf(activity.window.decorView) +
                ShadowDialog.getShownDialogs().filter { it.isShowing }.mapNotNull { it.window?.decorView }
            windows.filter { it.isAttachedToWindow }.mapNotNull { findRoot(it) }.forEach { it.measureAndLayoutForTest() }
        }
    }

    @OptIn(InternalComposeUiApi::class)
    private fun findRoot(view: View): RootForTest? {
        if (view is RootForTest) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findRoot(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    @OptIn(InternalComposeUiApi::class)
    private fun roots(activity: AlertsPermissionTestActivity): List<SemanticsNode> {
        val windows = listOf(activity.window.decorView) +
            ShadowDialog.getShownDialogs().filter { it.isShowing }.mapNotNull { it.window?.decorView }
        return windows.mapNotNull { findRoot(it)?.semanticsOwner?.rootSemanticsNode }
            .also { check(it.isNotEmpty()) { "Compose nao montou" } }
    }

    private fun SemanticsNode.walk(): Sequence<SemanticsNode> = sequence {
        yield(this@walk)
        children.forEach { yieldAll(it.walk()) }
    }

    private fun texts(activity: AlertsPermissionTestActivity): List<String> =
        roots(activity).flatMap { it.walk().toList() }
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text } }

    private fun AlertsPermissionTestActivity.shows(vararg expected: String) {
        var on = texts(this)
        var tries = 0
        while (expected.any { text -> on.none { it.contains(text) } } && tries++ < 80) {
            Thread.sleep(25)
            settle()
            on = texts(this)
        }
        for (text in expected) {
            assertTrue("esperava '$text' na tela; tem: $on", on.any { it.contains(text) })
        }
    }

    private fun AlertsPermissionTestActivity.clickEnabled(label: String) {
        for (attempt in 0 until 80) {
            val node = roots(this).asReversed().flatMap { it.walk().toList() }.firstOrNull { candidate ->
                candidate.config.contains(SemanticsActions.OnClick) &&
                    !candidate.config.contains(SemanticsProperties.Disabled) &&
                    candidate.walk().any { child ->
                        child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
                    }
            }
            if (node != null) {
                check(node.config[SemanticsActions.OnClick].action!!.invoke()) { "o botao '$label' recusou o toque" }
                settle()
                return
            }
            val scrollable = roots(this).first().walk().firstOrNull {
                it.config.contains(SemanticsProperties.VerticalScrollAxisRange) &&
                    it.config.contains(SemanticsActions.ScrollBy)
            }
            if (scrollable != null && attempt % 5 == 4) {
                scrollable.config[SemanticsActions.ScrollBy].action!!.invoke(0f, 300f)
            }
            Thread.sleep(25)
            settle()
        }
        error("nenhum botao habilitado '$label'; tem: ${texts(this)}")
    }

    private fun registryOwner(onLaunchAction: (ActivityResultRegistry, Int) -> Unit): ActivityResultRegistryOwner =
        object : ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<I, O>,
                    input: I,
                    options: ActivityOptionsCompat?,
                ) {
                    onLaunchAction(this, requestCode)
                }
            }
        }

    private fun installWhatsAppBusiness(context: Context) {
        val info = PackageInfo().apply {
            packageName = WHATSAPP_BUSINESS_PACKAGE
            applicationInfo = ApplicationInfo().apply {
                packageName = WHATSAPP_BUSINESS_PACKAGE
                enabled = true
            }
        }
        shadowOf(context.packageManager).installPackage(info)
    }

    @Test
    fun `rememberAskAlertsPermission returns false without incrementing requests on launch failures`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val watchState = RobotWatchState(context)
        watchState.permissionRequests = 0

        var shouldFailWith: RuntimeException? = ActivityNotFoundException("sem tela de permissao")
        var answered = 0
        var ask: (() -> Boolean)? = null
        val owner = registryOwner { _, _ ->
            shouldFailWith?.let { throw it }
        }
        launch {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                ask = rememberAskAlertsPermission { answered += 1 }
            }
        }
        val trigger = requireNotNull(ask)

        assertFalse(trigger())
        assertEquals(0, watchState.permissionRequests)
        assertEquals(0, answered)

        shouldFailWith = SecurityException("negado pela ROM")
        assertFalse(trigger())
        assertEquals(0, watchState.permissionRequests)
        assertEquals(0, answered)

        shouldFailWith = null
        assertTrue(trigger())
        assertEquals(1, watchState.permissionRequests)
    }

    private fun assertRoboGuiaLinksWhenAlertsPermissionThrows(failure: () -> RuntimeException) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        shadowOf(context.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(false)
        val settings = MessagingSettings(context)
        val watchState = RobotWatchState(context)
        watchState.permissionRequests = 0
        var keysDir: File? = null
        try {
            Settings.Secure.putString(context.contentResolver, Settings.Secure.ANDROID_ID, "0123456789abcdef")
            keysDir = File(context.cacheDir, "test-keys-${System.nanoTime()}").apply { mkdirs() }
            val keys = TestKeys(keysDir)
            val deviceId = DeviceCode.deviceIdFor("0123456789abcdef", context.packageName)
            val activationController = ActivationRuntime.newController(context, keys.verifier)
            runBlocking {
                activationController.initialize()
                assertEquals(ActivationResult.ACTIVATED, activationController.activate(keys.issuer().issue(deviceId)))
            }
            ActivationRuntime.setForTest(activationController)
            Settings.Secure.putString(
                context.contentResolver,
                "enabled_notification_listeners",
                "${context.packageName}/com.barberflow.app.messaging.WhatsAppNotificationService",
            )
            installWhatsAppBusiness(context)
            settings.operationalEnabled = true
            settings.paused = true
            settings.setListenerConnected(true)

            val owner = registryOwner { _, _ -> throw failure() }
            val activity = launch {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                    RoboGuiaScreen(onBack = {})
                }
            }
            activity.shows(AVISO_PERGUNTA_NOTIFICACAO, "Ligar o robô agora")

            activity.clickEnabled("Ligar o robô agora")

            assertFalse(activity.isFinishing)
            activity.shows("Pronto! O robô está respondendo seus clientes.")
            assertEquals(0, watchState.permissionRequests)
            assertFalse(settings.paused)
        } finally {
            ActivationRuntime.resetForTest()
            settings.setListenerConnected(false)
            keysDir?.deleteRecursively()
        }
    }

    @Test
    fun `RoboGuiaScreen turns robot on when alerts permission throws ActivityNotFoundException`() {
        assertRoboGuiaLinksWhenAlertsPermissionThrows { ActivityNotFoundException("sem tela") }
    }

    @Test
    fun `RoboGuiaScreen turns robot on when alerts permission throws SecurityException`() {
        assertRoboGuiaLinksWhenAlertsPermissionThrows { SecurityException("negado") }
    }
}
