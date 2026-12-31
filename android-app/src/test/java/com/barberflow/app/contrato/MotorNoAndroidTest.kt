package com.barberflow.app.contrato

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.messaging.MessagingSettings
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * O lado Android do [ContratoDoMotor] (o arquivo do contrato fica em `computador/src/contratoDeTeste`). Se o computador e o
 * celular passarem nos mesmos cenários, o `withTransaction` de lá se comporta como o daqui.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class MotorNoAndroidTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: AppDatabase

    @Before fun abrir() {
        context.deleteDatabase("contrato.db")
        db = Room.databaseBuilder(context, AppDatabase::class.java, "contrato.db").build()
        runBlocking { ContratoDoMotor.cadastrarBarbearia(db) }
    }

    @After fun fechar() {
        db.close()
        context.deleteDatabase("contrato.db")
    }

    private fun contrato(bloco: suspend () -> Unit) = runBlocking { withTimeout(20_000) { bloco() } }

    private val relogio = ContratoDosFreios.Relogio()
    private fun ajustes() = MessagingSettings(context, { relogio.agora })

    @Test fun `desligado ou pausado nao responde`() =
        contrato { ContratoDosFreios.desligadoOuPausadoNaoResponde(db, ajustes(), relogio) }

    @Test fun `decima terceira resposta no minuto nao sai`() =
        contrato { ContratoDosFreios.treteiraNoMinutoNaoResponde(db, ajustes(), relogio) }

    @Test fun `limite global pausa e solta na hora`() =
        contrato { ContratoDosFreios.limiteGlobalPausaESoltaNaHora(db, ajustes(), relogio) }

    @Test fun `conversa inteira marca o horario`() = contrato {
        val cliente = ContratoDoMotor.Cliente(db)
        ContratoDoMotor.conversarAteMarcar(cliente)
        println(cliente.transcricao.joinToString("\n\n"))
        ContratoDoMotor.conferirHorarioGravado(db)
    }

    @Test fun `falha no meio da transacao nao grava nada`() =
        contrato { ContratoDoMotor.falhaNoMeioNaoGravaNada(db) { db.openHelper.writableDatabase.execSQL(it) } }

    @Test fun `mesma confirmacao ao mesmo tempo marca uma vez`() =
        contrato { ContratoDoMotor.mesmaConfirmacaoAoMesmoTempoMarcaUmaVez(db) }

    @Test fun `dois clientes no mesmo horario`() = contrato { ContratoDoMotor.doisClientesNoMesmoHorario(db) }

    @Test fun `excecao desfaz tudo`() = contrato { ContratoDoMotor.excecaoDesfazTudo(db) }

    @Test fun `transacao aninhada que da certo grava`() = contrato { ContratoDoMotor.aninhadaQueDaCertoGravaUmaVez(db) }

    @Test fun `transacao aninhada que falha condena a de fora`() = contrato { ContratoDoMotor.aninhadaQueFalhaCondenaADeFora(db) }

    @Test fun `uma escrita por vez`() = contrato { ContratoDoMotor.umaEscritaPorVez(db) }

    @Test fun `cancelada no meio desfaz`() = contrato { ContratoDoMotor.canceladaNoMeioDesfaz(db) }

    @Test fun `cancelada no fim grava e roda o pos-commit`() = contrato { ContratoDoMotor.canceladaNoFimGravaERodaOPosCommit(db) }

    @Test fun `chave estrangeira vale`() = contrato { ContratoDoMotor.chaveEstrangeiraVale(db) }
}
