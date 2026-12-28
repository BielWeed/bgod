package com.barberflow.app

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.InstallItem
import com.barberflow.app.ui.shell.MainTab
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var database: AppDatabase
    private var openUpdatesRequest by mutableIntStateOf(0)
    private var openActivationRequest by mutableIntStateOf(0)
    private var openRoboGuiaRequest by mutableIntStateOf(0)
    private var openBateriaRequest by mutableIntStateOf(0)
    private var openTabRequest by mutableIntStateOf(0)
    private var openTabName by mutableStateOf<String?>(null)
    private var nextNotificationRequestSeq = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Pedidos de aviso recebidos com o app aberto sobrevivem à recriação (ex.: giro durante gravação).
        if (savedInstanceState != null) {
            openUpdatesRequest = savedInstanceState.getInt(STATE_OPEN_UPDATES_REQUEST, 0)
            openActivationRequest = savedInstanceState.getInt(STATE_OPEN_ACTIVATION_REQUEST, 0)
            openRoboGuiaRequest = savedInstanceState.getInt(STATE_OPEN_ROBO_GUIA_REQUEST, 0)
            openBateriaRequest = savedInstanceState.getInt(STATE_OPEN_BATERIA_REQUEST, 0)
            openTabRequest = savedInstanceState.getInt(STATE_OPEN_TAB_REQUEST, 0)
            openTabName = savedInstanceState.getString(STATE_OPEN_TAB_NAME)
            nextNotificationRequestSeq = maxOf(
                savedInstanceState.getInt(STATE_NOTIFICATION_REQUEST_SEQ, 0),
                openUpdatesRequest,
                openActivationRequest,
                openRoboGuiaRequest,
                openBateriaRequest,
                openTabRequest,
            )
        }
        val launchedFromHistory =
            ((intent?.flags ?: 0) and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
        val handleInitialExtras = savedInstanceState == null && !launchedFromHistory
        val initialOpenUpdates = handleInitialExtras && wantsOpenUpdates(intent)
        if (initialOpenUpdates) {
            removeExtraSafely(intent, EXTRA_OPEN_UPDATES)
        }
        val initialOpenActivation = handleInitialExtras && wantsOpenActivation(intent)
        if (initialOpenActivation) {
            removeExtraSafely(intent, EXTRA_OPEN_ACTIVATION)
        }
        val initialOpenRoboGuia = handleInitialExtras && wantsOpenRoboGuia(intent)
        if (initialOpenRoboGuia) {
            removeExtraSafely(intent, EXTRA_OPEN_ROBO_GUIA)
        }
        val initialOpenBateria = handleInitialExtras && wantsOpenBateria(intent)
        if (initialOpenBateria) {
            removeExtraSafely(intent, EXTRA_OPEN_BATERIA)
        }
        val initialOpenTab = if (handleInitialExtras) requestedTab(intent) else null
        if (initialOpenTab != null) {
            removeExtraSafely(intent, EXTRA_OPEN_TAB)
        }
        addOnNewIntentListener { newIntent ->
            setIntent(newIntent)
            // Cada pedido recebe um número de sequência monotônico único para preservar a ordem exata de chegada
            // quando vários avisos chegam durante uma gravação (`busy == true`) em OperationalApp.
            // Em caso de vários extras no mesmo Intent, a ordem inversa mantém a prioridade de `onCreate`.
            val tab = requestedTab(newIntent)
            if (tab != null) {
                removeExtraSafely(newIntent, EXTRA_OPEN_TAB)
                openTabName = tab.name
                openTabRequest = nextRequestSeq()
            }
            if (wantsOpenBateria(newIntent)) {
                removeExtraSafely(newIntent, EXTRA_OPEN_BATERIA)
                openBateriaRequest = nextRequestSeq()
            }
            if (wantsOpenRoboGuia(newIntent)) {
                removeExtraSafely(newIntent, EXTRA_OPEN_ROBO_GUIA)
                openRoboGuiaRequest = nextRequestSeq()
            }
            if (wantsOpenActivation(newIntent)) {
                removeExtraSafely(newIntent, EXTRA_OPEN_ACTIVATION)
                openActivationRequest = nextRequestSeq()
            }
            if (wantsOpenUpdates(newIntent)) {
                removeExtraSafely(newIntent, EXTRA_OPEN_UPDATES)
                openUpdatesRequest = nextRequestSeq()
            }
        }
        // Android 15 já desenha sob as barras do sistema. O app só tem tema claro: ícones escuros nas duas barras.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        setContent {
            AppEntry(
                db = database,
                initialDestination = when {
                    initialOpenUpdates -> Destination.InstalacaoItem(InstallItem.ATUALIZACOES)
                    initialOpenActivation -> Destination.InstalacaoItem(InstallItem.ATIVACAO)
                    initialOpenRoboGuia -> Destination.RoboGuia
                    initialOpenBateria -> Destination.Bateria
                    initialOpenTab != null -> Destination.Tab(initialOpenTab)
                    else -> null
                },
                openUpdatesRequest = openUpdatesRequest,
                openActivationRequest = openActivationRequest,
                openTabRequest = openTabRequest,
                openTab = openTabName?.let { name -> MainTab.entries.firstOrNull { it.name == name } },
                openRoboGuiaRequest = openRoboGuiaRequest,
                openBateriaRequest = openBateriaRequest,
            )
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_OPEN_UPDATES_REQUEST, openUpdatesRequest)
        outState.putInt(STATE_OPEN_ACTIVATION_REQUEST, openActivationRequest)
        outState.putInt(STATE_OPEN_ROBO_GUIA_REQUEST, openRoboGuiaRequest)
        outState.putInt(STATE_OPEN_BATERIA_REQUEST, openBateriaRequest)
        outState.putInt(STATE_OPEN_TAB_REQUEST, openTabRequest)
        outState.putString(STATE_OPEN_TAB_NAME, openTabName)
        outState.putInt(STATE_NOTIFICATION_REQUEST_SEQ, nextNotificationRequestSeq)
    }

    private fun nextRequestSeq(): Int {
        nextNotificationRequestSeq += 1
        return nextNotificationRequestSeq
    }

    companion object {
        private const val STATE_OPEN_UPDATES_REQUEST = "open_updates_request"
        private const val STATE_OPEN_ACTIVATION_REQUEST = "open_activation_request"
        private const val STATE_OPEN_ROBO_GUIA_REQUEST = "open_robo_guia_request"
        private const val STATE_OPEN_BATERIA_REQUEST = "open_bateria_request"
        private const val STATE_OPEN_TAB_REQUEST = "open_tab_request"
        private const val STATE_OPEN_TAB_NAME = "open_tab_name"
        private const val STATE_NOTIFICATION_REQUEST_SEQ = "notification_request_seq"

        const val EXTRA_OPEN_UPDATES: String = "com.barberflow.app.EXTRA_OPEN_UPDATES"
        const val EXTRA_OPEN_ACTIVATION: String = "com.barberflow.app.EXTRA_OPEN_ACTIVATION"
        const val EXTRA_OPEN_ROBO_GUIA: String = "com.barberflow.app.EXTRA_OPEN_ROBO_GUIA"
        const val EXTRA_OPEN_BATERIA: String = "com.barberflow.app.EXTRA_OPEN_BATERIA"

        /** Nome de uma aba ([MainTab.name]) que a notificação quer abrir (Clientes para o pedido do barbeiro, Hoje para horários). */
        const val EXTRA_OPEN_TAB: String = "com.barberflow.app.EXTRA_OPEN_TAB"

        /** Abre o app numa aba. [data] só torna a intenção única por notificação (o Android compara por ela e não pelos extras). */
        fun openTabIntent(context: Context, tab: MainTab, data: Uri? = null): Intent =
            Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_OPEN_TAB, tab.name)
                .setData(data)
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP,
                )

        private fun Intent?.readBooleanExtraSafely(name: String): Boolean =
            if (this == null) {
                false
            } else {
                try {
                    getBooleanExtra(name, false)
                } catch (_: RuntimeException) {
                    false
                }
            }

        private fun Intent?.readStringExtraSafely(name: String): String? =
            if (this == null) {
                null
            } else {
                try {
                    getStringExtra(name)
                } catch (_: RuntimeException) {
                    null
                }
            }

        internal fun removeExtraSafely(intent: Intent?, name: String) {
            if (intent == null) return
            try {
                intent.removeExtra(name)
            } catch (_: RuntimeException) {
            }
        }

        internal fun requestedTab(intent: Intent?): MainTab? {
            val name = intent.readStringExtraSafely(EXTRA_OPEN_TAB) ?: return null
            return MainTab.entries.firstOrNull { it.name == name }
        }

        fun openUpdatesIntent(context: Context): Intent =
            Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_OPEN_UPDATES, true)
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP,
                )

        internal fun wantsOpenUpdates(intent: Intent?): Boolean =
            intent.readBooleanExtraSafely(EXTRA_OPEN_UPDATES)

        fun openActivationIntent(context: Context): Intent =
            Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_OPEN_ACTIVATION, true)
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP,
                )

        internal fun wantsOpenActivation(intent: Intent?): Boolean =
            intent.readBooleanExtraSafely(EXTRA_OPEN_ACTIVATION)

        fun openRoboGuiaIntent(context: Context): Intent =
            Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_OPEN_ROBO_GUIA, true)
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP,
                )

        internal fun wantsOpenRoboGuia(intent: Intent?): Boolean =
            intent.readBooleanExtraSafely(EXTRA_OPEN_ROBO_GUIA)

        fun openBateriaIntent(context: Context): Intent =
            Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_OPEN_BATERIA, true)
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP,
                )

        internal fun wantsOpenBateria(intent: Intent?): Boolean =
            intent.readBooleanExtraSafely(EXTRA_OPEN_BATERIA)
    }
}
