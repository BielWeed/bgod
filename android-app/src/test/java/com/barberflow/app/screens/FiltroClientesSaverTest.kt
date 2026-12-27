package com.barberflow.app.screens

import androidx.compose.runtime.saveable.SaverScope
import com.barberflow.app.clientesconversas.FiltroClientes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class FiltroClientesSaverTest {

    private val allowAllScope = SaverScope { true }

    @Test
    fun `round-trip saves every FiltroClientes entry as String name and restores it`() {
        assertEquals(3, FiltroClientes.entries.size)
        for (filtro in FiltroClientes.entries) {
            val saved = with(FiltroClientesSaver) { allowAllScope.save(filtro) }
            assertTrue("valor salvo deve ser String para $filtro", saved is String)
            assertEquals(filtro.name, saved)
            assertEquals(filtro, FiltroClientesSaver.restore(saved!!))
        }
    }

    @Test
    fun `restore falls back to TODOS for unknown, blank, malformed or unexpected values`() {
        val invalidos: List<Any> = listOf(
            "",
            "   ",
            "INEXISTENTE",
            "todos",
            " COM_VOCE ",
            42,
            true,
            emptyList<String>(),
        )
        for (raw in invalidos) {
            assertEquals("para $raw", FiltroClientes.TODOS, FiltroClientesSaver.restore(raw))
        }
    }

    @Test
    fun `restore accepts legacy FiltroClientes instance from saved Bundle and re-saves as String`() {
        for (filtro in FiltroClientes.entries) {
            val restored = FiltroClientesSaver.restore(filtro)
            assertEquals(filtro, restored)
            val reSaved = with(FiltroClientesSaver) { allowAllScope.save(restored!!) }
            assertTrue("novo save apos migracao deve gravar String", reSaved is String)
            assertEquals(filtro.name, reSaved)
        }
    }

    @Test
    fun `proguard rules keep FiltroClientes alongside the persisted enums without duplicates`() {
        val moduleDir = listOf(File("."), File("android-app")).first { File(it, "proguard-rules.pro").isFile }
        val rules = File(moduleDir, "proguard-rules.pro").readText()
        val keepEnums = Regex("""(?m)^-keep\s+enum\s+([A-Za-z0-9_.$]+)\s*\{""")
            .findAll(rules)
            .map { it.groupValues[1] }
            .toList()
        assertEquals("nenhum -keep enum duplicado em proguard-rules.pro", keepEnums.size, keepEnums.distinct().size)
        assertTrue("proguard-rules.pro deve manter ao menos 15 enums persistidos", keepEnums.size >= 15)
        assertTrue(
            "proguard-rules.pro deve listar com.barberflow.app.clientesconversas.FiltroClientes",
            "com.barberflow.app.clientesconversas.FiltroClientes" in keepEnums,
        )
    }
}
