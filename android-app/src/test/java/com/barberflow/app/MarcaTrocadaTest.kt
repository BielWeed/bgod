package com.barberflow.app

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.data.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** As marcas `trocada:` e `nascida:` são gravadas só pelo computador; o código comum as guarda na limpeza e na cópia. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class MarcaTrocadaTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val marca = "trocada:wa:" + "a".repeat(64) + ":616e74696761:4d61726961"

    private val prova = "nascida:wa:" + "b".repeat(64) + ":616e74696761"

    private fun withDatabase(block: suspend (AppDatabase) -> Unit) = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try { block(db) } finally { db.close() }
    }

    private suspend fun semear(db: AppDatabase) {
        db.dao().saveService(ServiceEntity("cut", "Corte", 30, 3500))
        db.dao().saveProfessional(ProfessionalEntity("barber", "Barbeiro"))
        db.dao().saveClient(ClientEntity("antiga", "Pessoa fictícia", "+5511999999999"))
        db.dao().saveSettings(BotSettingsEntity())
    }

    private suspend fun exportar(db: AppDatabase) = JSONObject(LocalDataTransfer(db, context = context).exportJson())

    private fun chaves(copia: JSONObject): List<String> {
        val marcas = copia.getJSONArray("ownerMarks")
        return (0 until marcas.length()).map { marcas.getJSONObject(it).getString("key") }
    }

    @Test fun `a limpeza de eventos velhos guarda a marca trocada e so ela`() = withDatabase { db ->
        val dao = db.dao()
        for (chave in listOf(marca, "trocada;fora", "msg:velha")) dao.insertEvent(InboundEventEntity(chave, 100))

        assertEquals(2, dao.pruneOldInboundEvents(5_000))

        assertNotNull(dao.inboundEventAt(marca))
    }

    @Test fun `copia e restauracao guardam a marca trocada`() = withDatabase { db ->
        semear(db)
        db.dao().insertEvent(InboundEventEntity(marca, 4_000))

        val copia = exportar(db)
        assertEquals(listOf(marca), chaves(copia))
        db.dao().deleteInboundEvent(marca)
        LocalDataTransfer(db, context = context).restoreJson(copia.toString(), context)

        assertEquals(4_000L, db.dao().inboundEventAt(marca))
    }

    @Test fun `a prova de onde o cadastro nasceu sobrevive a limpeza, a copia e a restauracao`() = withDatabase { db ->
        semear(db)
        db.dao().insertEvent(InboundEventEntity(prova, 100))
        db.dao().pruneOldInboundEvents(5_000)

        val copia = exportar(db)
        assertEquals(listOf(prova), chaves(copia))
        db.dao().deleteInboundEvent(prova)
        LocalDataTransfer(db, context = context).restoreJson(copia.toString(), context)

        assertEquals(100L, db.dao().inboundEventAt(prova))
    }

    @Test fun `sem a marca a copia sai como antes`() = withDatabase { db ->
        semear(db)
        assertEquals(emptyList<String>(), chaves(exportar(db)))
    }

    /** "desconhecida:" é o que a marca trocada é para um app que não a conhece: ele a pula e restaura o resto. */
    @Test fun `marca desconhecida ou mal formada e pulada sem recusar a copia`() = withDatabase { db ->
        semear(db)
        val estranhas = listOf("desconhecida:qualquer", "trocada:mal-formada")
        val copia = exportar(db).put(
            "ownerMarks",
            JSONArray().apply { estranhas.forEach { put(JSONObject().put("key", it).put("at", 1)) } },
        )

        LocalDataTransfer(db, context = context).restoreJson(copia.toString(), context)

        assertEquals("Pessoa fictícia", db.dao().client("antiga")?.name)
        estranhas.forEach { assertNull(db.dao().inboundEventAt(it)) }
    }
}
