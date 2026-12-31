package com.barberflow.app.contrato

import androidx.room.useReaderConnection
import androidx.room.useWriterConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.barberflow.app.data.AppDatabase
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout

/** O motor real, com banco em arquivo, numa JVM comum. */
class MotorNoComputadorTest {
    @get:Rule val pasta = TemporaryFolder()
    /** Transação que não solta o cancelamento travaria o teste para sempre: melhor falhar. */
    @get:Rule val limite: Timeout = Timeout.seconds(60)
    private lateinit var arquivo: File
    private lateinit var db: AppDatabase

    @Before fun abrir() {
        arquivo = File(pasta.root, "barber-flow.db")
        db = AppDatabase.open(arquivo)
        runBlocking { ContratoDoMotor.cadastrarBarbearia(db) }
    }

    @After fun fechar() { db.close() }

    private suspend fun sql(comando: String) {
        db.useWriterConnection { conexao -> conexao.usePrepared(comando) { it.step() } }
    }

    private fun contrato(bloco: suspend () -> Unit) = runBlocking { withTimeout(20_000) { bloco() } }

    @Test fun `conversa inteira marca o horario e ele continua depois de fechar e abrir o banco`() = contrato {
        val cliente = ContratoDoMotor.Cliente(db)
        ContratoDoMotor.conversarAteMarcar(cliente)
        println(cliente.transcricao.joinToString("\n\n"))
        ContratoDoMotor.conferirHorarioGravado(db)
        db.close()
        assertTrue(arquivo.length() > 0)
        db = AppDatabase.open(arquivo)
        ContratoDoMotor.conferirHorarioGravado(db)
    }

    @Test fun `falha no meio da transacao nao grava nada`() =
        contrato { ContratoDoMotor.falhaNoMeioNaoGravaNada(db, ::sql) }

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

    /** 2 = FULL: horário confirmado ao cliente não pode sumir se faltar luz. */
    @Test fun `gravacao so segue depois do disco e continua assim ao reabrir`() = contrato {
        suspend fun modo() = db.useWriterConnection { c -> c.usePrepared("PRAGMA synchronous") { it.step(); it.getLong(0) } }
        suspend fun modoDeLeitura() = db.useReaderConnection { c -> c.usePrepared("PRAGMA synchronous") { it.step(); it.getLong(0) } }
        assertEquals(2L, modo())
        ContratoDoMotor.conversarAteMarcar(ContratoDoMotor.Cliente(db))
        assertEquals(2L, modo())
        assertEquals(2L, modoDeLeitura())
        db.close()
        db = AppDatabase.open(arquivo)
        assertEquals(2L, modo())
        ContratoDoMotor.conferirHorarioGravado(db)
    }

    /** Banco de outra versão sem migração: o computador recusa abrir e NÃO apaga o que já está gravado. */
    @Test fun `banco de outra versao nao abre nem perde dados`() = contrato {
        sql("PRAGMA user_version = 16")
        db.close()
        db = AppDatabase.open(arquivo)
        assertTrue(runCatching { db.dao().service("corte") }.isFailure)
        db.close()
        BundledSQLiteDriver().open(arquivo.absolutePath).use { conexao ->
            conexao.prepare("SELECT COUNT(*) FROM services").use { it.step(); assertEquals(1L, it.getLong(0)) }
            conexao.execSQL("PRAGMA user_version = 17")
        }
        db = AppDatabase.open(arquivo)
        assertEquals("Corte", db.dao().service("corte")?.name)
    }

    /** Entidade ou coluna diferente muda o `identityHash`: o computador não pode ter um esquema próprio. */
    @Test fun `esquema do computador e o mesmo do app`() {
        fun hash(raiz: String): Pair<String, String> {
            val ultimo = File(raiz, AppDatabase::class.java.name).listFiles()!!
                .maxBy { it.nameWithoutExtension.toInt() }
            val json = ultimo.readText()
            return ultimo.name to Regex("\"identityHash\":\\s*\"([0-9a-f]+)\"").find(json)!!.groupValues[1]
        }
        assertEquals(
            hash(System.getProperty("barberflow.esquemaDoApp")),
            hash(System.getProperty("barberflow.esquemaDoComputador")),
        )
    }
}
