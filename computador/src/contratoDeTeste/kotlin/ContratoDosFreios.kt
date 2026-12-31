package com.barberflow.app.contrato

import com.barberflow.app.data.AppDatabase
import com.barberflow.app.messaging.ConversationBinding
import com.barberflow.app.messaging.ConversationBindings
import com.barberflow.app.messaging.MessagingAdapter
import com.barberflow.app.messaging.MessagingSettings
import com.barberflow.app.messaging.OperationalBatch
import com.barberflow.app.messaging.OperationalEvent
import com.barberflow.app.messaging.OperationalIdentitySource
import com.barberflow.app.messaging.OperationalMessageProcessor
import com.barberflow.app.messaging.OperationalQuotaResult
import com.barberflow.app.messaging.SendResult
import com.barberflow.app.messaging.deliverOperationalReply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue

/**
 * Os freios do robô (ligado, pausa, cota por minuto e por hora) do jeito que o aparelho os liga: o processador consulta os
 * ajustes e a entrega conta a resposta em `deliverOperationalReply`. Roda no teste do app (Android) e no do computador.
 */
object ContratoDosFreios {
    class Relogio(var agora: Long = ContratoDoMotor.AGORA)

    fun ligar(ajustes: MessagingSettings) {
        ajustes.setListenerConnected(true)
        ajustes.operationalEnabled = true
        ajustes.paused = false
    }

    class Conversa(
        private val db: AppDatabase,
        private val ajustes: MessagingSettings,
        private val relogio: Relogio,
        val id: String = ContratoDoMotor.CONVERSA,
    ) {
        val enviadas = mutableListOf<String>()
        private var esperado: ConversationBinding? = null
        private var sequencia = 0
        private val adaptador = object : MessagingAdapter {
            override suspend fun send(conversationId: String, body: String): SendResult = deliverOperationalReply(
                bindings = ConversationBindings(db),
                settings = ajustes,
                expected = esperado,
                conversationId = conversationId,
                now = { relogio.agora },
                extraPermitted = { true },
                effect = {
                    enviadas += body
                    SendResult.Sent
                },
            )
        }

        /** Uma mensagem do cliente, um segundo depois da anterior. Devolve se o robô respondeu. */
        suspend fun diz(texto: String): Boolean {
            relogio.agora += 1_000
            val antes = enviadas.size
            OperationalMessageProcessor(
                db = db,
                adapter = adaptador,
                enabled = { ajustes.operationalEnabled && !ajustes.paused },
                now = { relogio.agora },
                onDispatch = { esperado = it },
                settings = ajustes,
                enabledInTransaction = { ajustes.operationalEnabled && !ajustes.isPausedAsStored() },
            ).process(
                OperationalBatch(
                    id,
                    OperationalIdentitySource.SHORTCUT,
                    "Maria",
                    listOf(OperationalEvent("${id.takeLast(4)}-${sequencia++}", texto, relogio.agora, own = false)),
                ),
            )
            return enviadas.size > antes
        }
    }

    suspend fun desligadoOuPausadoNaoResponde(db: AppDatabase, ajustes: MessagingSettings, relogio: Relogio) {
        val conversa = Conversa(db, ajustes, relogio)
        ajustes.setListenerConnected(true)
        assertFalse("robô novo nasce desligado", conversa.diz("oi"))
        ajustes.operationalEnabled = true
        assertFalse("ligado mas ainda pausado", conversa.diz("oi"))
        ajustes.paused = false
        assertTrue("ligado e sem pausa responde", conversa.diz("oi"))
        ajustes.paused = true
        assertFalse("pausado pelo dono", conversa.diz("Maria Silva"))
        ajustes.paused = false
        ajustes.operationalEnabled = false
        assertFalse("desligado pelo dono", conversa.diz("Maria Silva"))
        assertEquals(1, conversa.enviadas.size)
    }

    /** A 13ª resposta em menos de um minuto não sai, e só a conversa que abusou é pausada. */
    suspend fun treteiraNoMinutoNaoResponde(db: AppDatabase, ajustes: MessagingSettings, relogio: Relogio) {
        ligar(ajustes)
        val conversa = Conversa(db, ajustes, relogio)
        assertTrue(conversa.diz("oi"))
        assertTrue(conversa.diz("Maria Silva"))
        repeat(10) { assertTrue("resposta ${it + 3}", conversa.diz("menu")) }
        assertFalse("a 13ª no mesmo minuto", conversa.diz("menu"))
        assertEquals(12, conversa.enviadas.size)
        assertNotNull(ajustes.conversationPauseReason(conversa.id))
        assertEquals(true, db.dao().messagingBinding(conversa.id)?.paused)
        assertFalse("o robô segue ligado para os outros", ajustes.paused)
        assertTrue(Conversa(db, ajustes, relogio, "wa:" + "e".repeat(64)).diz("oi"))
    }

    /** 300 respostas na hora param o robô inteiro, e ele volta sozinho quando a hora termina. */
    suspend fun limiteGlobalPausaESoltaNaHora(db: AppDatabase, ajustes: MessagingSettings, relogio: Relogio) {
        ligar(ajustes)
        val inicio = relogio.agora
        repeat(25) { outra ->
            repeat(12) {
                assertEquals(OperationalQuotaResult.ALLOWED, ajustes.claimOperationalReplyOutcome("outra-$outra", inicio))
            }
        }
        val conversa = Conversa(db, ajustes, relogio)
        assertFalse("a 301ª da hora", conversa.diz("oi"))
        assertTrue(ajustes.paused)
        assertEquals(inicio + 3_600_000L, ajustes.hourlyLimitResumeAt())
        relogio.agora = inicio + 3_600_000L - 1
        assertTrue("um instante antes ainda está pausado", ajustes.paused)
        relogio.agora = inicio + 3_600_000L
        assertFalse(ajustes.paused)
        assertTrue(conversa.diz("oi"))
    }
}
