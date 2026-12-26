package com.barberflow.app.messaging

import android.app.Application
import android.app.Notification
import android.app.Person
import android.content.Context
import android.content.SharedPreferences
import android.os.Process
import android.service.notification.StatusBarNotification
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Application de teste que injeta falhas controladas apenas em `messaging_safety`
 * para exercitar caminhos de disco cheio / erro de leitura na thread principal de `handlePosted`.
 */
class FailingSafetyPrefsApp : Application() {
    override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
        if (name == "messaging_safety" && failGetSafetyPrefs) {
            throw IllegalStateException("falha simulada ao abrir messaging_safety")
        }
        val delegate = super.getSharedPreferences(name, mode)
        return when (name) {
            "messaging_safety" -> ControllableSafetyPreferences(delegate)
            "robot_watch" -> if (failRobotWatchEdit) FailingEditPreferences(delegate) else delegate
            else -> delegate
        }
    }

    private class FailingEditPreferences(
        private val delegate: SharedPreferences,
    ) : SharedPreferences by delegate {
        override fun edit(): SharedPreferences.Editor {
            throw IllegalStateException("falha simulada em robot_watch")
        }
    }

    private class ControllableSafetyPreferences(
        private val delegate: SharedPreferences,
    ) : SharedPreferences by delegate {
        override fun getBoolean(key: String?, defValue: Boolean): Boolean {
            if (key == "operational" && failOperationalRead) {
                throw IllegalStateException("falha simulada ao ler operational")
            }
            return delegate.getBoolean(key, defValue)
        }

        override fun edit(): SharedPreferences.Editor = ControllableEditor(delegate.edit())

        private class ControllableEditor(
            private val delegate: SharedPreferences.Editor,
        ) : SharedPreferences.Editor {
            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key == "diagnostic" && failDiagnosticPut) {
                    throw IllegalStateException("falha simulada ao gravar diagnostic")
                }
                delegate.putString(key, value)
            }

            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor =
                apply { delegate.putStringSet(key, values) }

            override fun putInt(key: String?, value: Int): SharedPreferences.Editor =
                apply { delegate.putInt(key, value) }

            override fun putLong(key: String?, value: Long): SharedPreferences.Editor =
                apply { delegate.putLong(key, value) }

            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor =
                apply { delegate.putFloat(key, value) }

            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor =
                apply { delegate.putBoolean(key, value) }

            override fun remove(key: String?): SharedPreferences.Editor =
                apply { delegate.remove(key) }

            override fun clear(): SharedPreferences.Editor =
                apply { delegate.clear() }

            override fun commit(): Boolean = if (failCommits) false else delegate.commit()

            override fun apply() {
                delegate.apply()
            }
        }
    }

    companion object {
        @Volatile var failCommits: Boolean = false
        @Volatile var failDiagnosticPut: Boolean = false
        @Volatile var failOperationalRead: Boolean = false
        @Volatile var failRobotWatchEdit: Boolean = false
        @Volatile var failGetSafetyPrefs: Boolean = false

        fun resetFlags() {
            failCommits = false
            failDiagnosticPut = false
            failOperationalRead = false
            failRobotWatchEdit = false
            failGetSafetyPrefs = false
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = FailingSafetyPrefsApp::class)
class WhatsAppNotificationServiceFailureTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val settings: MessagingSettings get() = MessagingSettings(context)

    private fun sbn(id: Int, body: String, at: Long): StatusBarNotification {
        val self = Person.Builder().setName("Loja").setKey("self").build()
        val peer = Person.Builder().setName("Cliente $id").setKey("peer-$id").build()
        val style = Notification.MessagingStyle(self)
            .setGroupConversation(false)
            .addMessage(Notification.MessagingStyle.Message(body, at, peer))
        val value = Notification.Builder(context, "test")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setShortcutId("chat-$id")
            .setStyle(style)
            .build()
        return StatusBarNotification(
            "com.whatsapp.w4b",
            "com.whatsapp.w4b",
            id,
            null,
            0,
            0,
            0,
            value,
            Process.myUserHandle(),
            at,
        )
    }

    @Before
    fun setUp() {
        FailingSafetyPrefsApp.resetFlags()
        context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("robot_watch", Context.MODE_PRIVATE).edit().clear().commit()
        settings.apply {
            setListenerConnected(false)
            operationalEnabled = true
            paused = false
            setListenerConnected(true)
        }
    }

    @After
    fun tearDown() {
        FailingSafetyPrefsApp.resetFlags()
        settings.setListenerConnected(false)
        context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test(timeout = 30_000)
    fun `queue unavailable with failing pauseForSafety commit clears listener without crashing main thread`() {
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            val service = controller.get()
            service.profileSerialProvider = { 7L }
            service.closeOperationalDispatcherForTest()
            FailingSafetyPrefsApp.failCommits = true

            service.onNotificationPosted(sbn(10, "oi", System.currentTimeMillis()))

            assertFalse("falha ao pausar deve limpar listenerConnected", settings.listenerConnected)
        } finally {
            FailingSafetyPrefsApp.resetFlags()
            controller.destroy()
        }
    }

    @Test(timeout = 30_000)
    fun `queue unavailable with failing diagnostic write clears listener without crashing main thread`() {
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            val service = controller.get()
            service.profileSerialProvider = { 7L }
            service.closeOperationalDispatcherForTest()
            FailingSafetyPrefsApp.failDiagnosticPut = true

            service.onNotificationPosted(sbn(11, "oi", System.currentTimeMillis()))

            assertFalse("falha ao gravar diagnostic deve limpar listenerConnected", settings.listenerConnected)
        } finally {
            FailingSafetyPrefsApp.resetFlags()
            controller.destroy()
        }
    }

    @Test(timeout = 30_000)
    fun `non-operational notification with failing observation commit clears listener without crashing main thread`() {
        settings.operationalEnabled = false
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            val service = controller.get()
            service.profileSerialProvider = { 7L }
            FailingSafetyPrefsApp.failCommits = true

            service.onNotificationPosted(sbn(12, "teste", System.currentTimeMillis()))

            assertFalse("falha ao registrar observação deve limpar listenerConnected", settings.listenerConnected)
        } finally {
            FailingSafetyPrefsApp.resetFlags()
            controller.destroy()
        }
    }

    @Test(timeout = 30_000)
    fun `failing operational flag read in handlePosted clears listener without crashing main thread`() {
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            val service = controller.get()
            service.profileSerialProvider = { 7L }
            FailingSafetyPrefsApp.failOperationalRead = true

            service.onNotificationPosted(sbn(13, "oi", System.currentTimeMillis()))

            assertFalse("falha ao ler operationalEnabled deve limpar listenerConnected", settings.listenerConnected)
        } finally {
            FailingSafetyPrefsApp.resetFlags()
            controller.destroy()
        }
    }

    @Test(timeout = 30_000)
    fun `robot_watch failure while clearing listener in handlePosted catch does not crash main thread`() {
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            val service = controller.get()
            service.profileSerialProvider = { 7L }
            service.closeOperationalDispatcherForTest()
            FailingSafetyPrefsApp.failCommits = true
            FailingSafetyPrefsApp.failRobotWatchEdit = true

            service.onNotificationPosted(sbn(14, "oi", System.currentTimeMillis()))

            assertFalse("mesmo com falha em robot_watch, connected em memória deve virar false", settings.listenerConnected)
            assertFalse(WhatsAppNotificationService.isLiveListenerConnected())
        } finally {
            FailingSafetyPrefsApp.resetFlags()
            controller.destroy()
        }
    }

    @Test(timeout = 30_000)
    fun `lazy settings initialization failure in handlePosted does not crash main thread`() {
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            val service = controller.get()
            service.profileSerialProvider = { 7L }
            FailingSafetyPrefsApp.failGetSafetyPrefs = true

            service.onNotificationPosted(sbn(15, "oi", System.currentTimeMillis()))

            assertFalse(WhatsAppNotificationService.isLiveListenerConnected())
        } finally {
            FailingSafetyPrefsApp.resetFlags()
            controller.destroy()
        }
    }

    @Test(timeout = 30_000)
    fun `unparseable notification with expired hourly pause does not commit or disconnect listener on main thread`() {
        val safetyPrefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        safetyPrefs.edit()
            .putBoolean("operational", true)
            .putBoolean("paused", true)
            .putBoolean("op_hourly_limit_paused", true)
            .putLong("op_hourly_limit_resume_at", now - 60_000L)
            .commit()
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            val service = controller.get()
            service.profileSerialProvider = { 7L }
            val unsafeChat = Notification.Builder(context, "test")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setStyle(
                    Notification.MessagingStyle(Person.Builder().setName("Loja").build())
                        .addMessage(
                            Notification.MessagingStyle.Message(
                                "Oi sem atalho",
                                now,
                                Person.Builder().setName("Anônimo").build(),
                            ),
                        ),
                )
                .build()
            val unsafeSbn = StatusBarNotification(
                "com.whatsapp.w4b",
                "com.whatsapp.w4b",
                16,
                null,
                0,
                0,
                0,
                unsafeChat,
                Process.myUserHandle(),
                now,
            )
            FailingSafetyPrefsApp.failCommits = true

            service.onNotificationPosted(unsafeSbn)

            assertTrue("handlePosted não deve derrubar ouvinte tentando liberar pausa vencida na main thread", settings.listenerConnected)
            assertTrue(safetyPrefs.getBoolean("paused", false))
            assertTrue(safetyPrefs.getBoolean("op_hourly_limit_paused", false))
        } finally {
            FailingSafetyPrefsApp.resetFlags()
            controller.destroy()
        }
    }
}
