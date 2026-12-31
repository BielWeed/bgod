package com.barberflow.app.contrato

import android.content.Context
import android.content.SharedPreferences
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import plataforma.PreferenciasEmArquivo

/** O `SharedPreferences` do computador se comporta como o do Android onde o app depende disso. */
class PreferenciasNoComputadorTest {
    @get:Rule val pasta = TemporaryFolder()

    private fun abrir(contexto: Context = Context(pasta.root), nome: String = "p"): SharedPreferences =
        contexto.getSharedPreferences(nome, Context.MODE_PRIVATE)

    private fun reler(): SharedPreferences {
        Context(pasta.root).close()
        return abrir()
    }

    @Test fun `mesmo nome devolve a mesma instancia e outro nome outra`() {
        val contexto = Context(pasta.root)
        assertSame(abrir(contexto), abrir(contexto))
        assertSame("dois contextos da mesma pasta", abrir(contexto), abrir(Context(pasta.root)))
        assertNotSame(abrir(contexto), abrir(contexto, "q"))
        assertSame(contexto, contexto.applicationContext)
    }

    @Test fun `tipos continuam os mesmos depois de reabrir`() {
        assertTrue(
            abrir().edit()
                .putBoolean("b", true)
                .putInt("i", Int.MIN_VALUE)
                .putLong("l", Long.MAX_VALUE)
                .putString("s", "João \"aspas\" \\ / \n 💈 \u2028")
                .putStringSet("c", setOf("a", "b"))
                .commit(),
        )
        val lido = reler()
        assertEquals(true, lido.getBoolean("b", false))
        assertEquals(Int.MIN_VALUE, lido.getInt("i", 0))
        assertEquals(Long.MAX_VALUE, lido.getLong("l", 0))
        assertEquals("João \"aspas\" \\ / \n 💈 \u2028", lido.getString("s", null))
        assertEquals(setOf("a", "b"), lido.getStringSet("c", null))
        assertEquals(
            mapOf("b" to true, "i" to Int.MIN_VALUE, "l" to Long.MAX_VALUE, "s" to "João \"aspas\" \\ / \n 💈 \u2028", "c" to setOf("a", "b")),
            lido.all,
        )
        assertThrows(ClassCastException::class.java) { lido.getInt("l", 0) }
    }

    @Test fun `clear vale antes dos puts do mesmo editor e remove tira a chave`() {
        val preferencias = abrir()
        preferencias.edit().putInt("velho", 1).putInt("fica", 1).commit()
        preferencias.edit().putInt("novo", 2).clear().commit()
        assertEquals(mapOf("novo" to 2), reler().all)
        val depois = abrir()
        depois.edit().putInt("a", 1).putString("s", "x").commit()
        depois.edit().remove("a").putString("s", null).putInt("b", 1).remove("b").commit()
        assertEquals(mapOf("novo" to 2), reler().all)
    }

    @Test fun `editor ja gravado nao repete o que fez`() {
        val preferencias = abrir()
        val editor = preferencias.edit().putInt("a", 1)
        editor.commit()
        preferencias.edit().putInt("a", 2).commit()
        editor.commit()
        assertEquals(2, preferencias.getInt("a", 0))
    }

    @Test fun `mexer no que getAll devolveu nao muda o guardado`() {
        val preferencias = abrir()
        preferencias.edit().putInt("a", 1).commit()
        val copia = preferencias.all
        preferencias.edit().putInt("a", 2).commit()
        assertEquals(1, copia["a"])
        assertNull(preferencias.getString("nao-existe", null))
        assertFalse(preferencias.contains("nao-existe"))
    }

    /** Como no Android: a memória muda, o `commit` avisa que não foi para o disco, e a gravação seguinte leva tudo. */
    @Test fun `commit que falha devolve false e mantem o arquivo anterior`() {
        val preferencias = abrir()
        preferencias.edit().putInt("a", 1).commit()
        val arquivo = File(pasta.root, "p.json")
        val antes = arquivo.readText()
        val temporario = File(pasta.root, "p.json.novo")
        assertTrue(temporario.mkdir())
        assertFalse(preferencias.edit().putInt("a", 2).commit())
        assertEquals(antes, arquivo.readText())
        assertEquals(2, preferencias.getInt("a", 0))
        assertTrue(temporario.delete())
        assertTrue(preferencias.edit().putInt("b", 3).commit())
        assertEquals(mapOf("a" to 2, "b" to 3), reler().all)
    }

    @Test fun `quem ouve e avisado depois de gravar, dando certo ou nao, ate parar de ouvir`() {
        val preferencias = abrir() as PreferenciasEmArquivo
        val arquivo = File(pasta.root, "p.json")
        val vistos = mutableListOf<Pair<Int, String>>()
        val parar = preferencias.ouvir { vistos.add(preferencias.getInt("a", 0) to arquivo.readText()) }
        assertTrue(preferencias.edit().putInt("a", 1).commit())
        assertEquals(1, vistos.size)
        assertEquals(1, vistos[0].first)
        assertEquals("o disco já tinha mudado na hora do aviso", arquivo.readText(), vistos[0].second)

        val temporario = File(pasta.root, "p.json.novo")
        assertTrue(temporario.mkdir())
        assertFalse(preferencias.edit().putInt("a", 2).commit())
        assertEquals(2, vistos.size)
        assertEquals("disco recusou, a memória mudou: quem ouve precisa saber", 2, vistos[1].first)
        assertTrue(temporario.delete())

        preferencias.edit().putInt("a", 3).apply()
        assertEquals(3, vistos.size)
        parar()
        assertTrue(preferencias.edit().putInt("a", 4).commit())
        assertEquals(3, vistos.size)
    }

    @Test fun `o aviso sai fora da trava e ouvinte que estoura nao derruba a gravacao`() {
        val preferencias = abrir() as PreferenciasEmArquivo
        var primeira = true
        var outroFioGravou = false
        preferencias.ouvir {
            if (primeira) {
                primeira = false
                // Se o aviso saísse com a trava presa, este outro fio ficaria esperando por ela.
                val outro = thread(isDaemon = true) { preferencias.edit().putInt("b", 2).commit() }
                outro.join(5_000)
                outroFioGravou = !outro.isAlive
            }
        }
        preferencias.ouvir { error("ouvinte estragado") }
        assertTrue(preferencias.edit().putInt("a", 1).commit())
        assertTrue(outroFioGravou)
        assertEquals(mapOf("a" to 1, "b" to 2), reler().all)
    }

    @Test fun `temporario que sobrou de uma queda e ignorado`() {
        abrir().edit().putInt("a", 1).commit()
        File(pasta.root, "p.json.novo").writeText("{lixo de gravação interrompida")
        assertEquals(1, reler().getInt("a", 0))
        assertTrue(abrir().edit().putInt("a", 2).commit())
        assertEquals(2, reler().getInt("a", 0))
    }

    @Test fun `arquivo estragado vira copia e o estado novo ja diz pausado no disco`() {
        val arquivo = File(pasta.root, "p.json")
        arquivo.writeText("""{"versao":1,"valores":{}} sobra""")
        assertTrue(abrir().getBoolean("paused", false))
        assertEquals("""{"versao":1,"valores":{}} sobra""", File(pasta.root, "p.json.corrompido-1").readText())
        assertTrue(reler().getBoolean("paused", false))
        arquivo.writeText("outra vez")
        reler()
        assertEquals("a segunda cópia não apaga a primeira", "outra vez", File(pasta.root, "p.json.corrompido-2").readText())
        assertTrue(File(pasta.root, "p.json.corrompido-1").exists())
    }

    @Test fun `depois de fechado nao grava por cima`() {
        val contexto = Context(pasta.root)
        val velha = abrir(contexto)
        velha.edit().putInt("a", 1).commit()
        contexto.close()
        abrir().edit().putInt("a", 2).commit()
        assertFalse(velha.edit().putInt("a", 99).commit())
        assertEquals(2, reler().getInt("a", 0))
        assertThrows(IllegalStateException::class.java) { abrir(contexto) }
    }

    /** No Windows o antivírus segura o arquivo por instantes e a troca é recusada: espera um pouco antes de desistir. */
    @Test fun `arquivo preso por um instante nao derruba a gravacao`() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val preferencias = abrir()
        preferencias.edit().putInt("a", 1).commit()
        val preso = RandomAccessFile(File(pasta.root, "p.json"), "r")
        val solta = thread { Thread.sleep(60); preso.close() }
        assertTrue(preferencias.edit().putInt("a", 2).commit())
        solta.join()
        assertEquals(2, reler().getInt("a", 0))
    }

    /** O antivírus lê o temporário recém-criado: a troca falha com `FileSystemException`, não com "acesso negado". */
    @Test fun `temporario preso por um instante nao derruba a gravacao`() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val preferencias = abrir()
        preferencias.edit().putInt("a", 1).commit()
        val temporario = File(pasta.root, "p.json.novo").apply { writeText("x") }
        val preso = RandomAccessFile(temporario, "r")
        val solta = thread { Thread.sleep(60); preso.close() }
        assertTrue(preferencias.edit().putInt("a", 2).commit())
        solta.join()
        assertEquals(2, reler().getInt("a", 0))
    }

    /** O temporário não abre por um instante (aqui, há uma pasta no lugar; no Windows real, outro programa o segura). */
    @Test fun `temporario que nao abre por um instante nao derruba a gravacao`() {
        val preferencias = abrir()
        preferencias.edit().putInt("a", 1).commit()
        val temporario = File(pasta.root, "p.json.novo")
        assertTrue(temporario.mkdir())
        val solta = thread { Thread.sleep(60); temporario.delete() }
        assertTrue(preferencias.edit().putInt("a", 2).commit())
        solta.join()
        assertEquals(2, reler().getInt("a", 0))
    }

    private fun prenderLeitura(arquivo: File) = FileChannel.open(
        arquivo.toPath(), StandardOpenOption.READ, com.sun.nio.file.ExtendedOpenOption.NOSHARE_READ,
    )

    @Test fun `arquivo preso por um instante na abertura e lido depois`() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        abrir().edit().putInt("a", 1).commit()
        Context(pasta.root).close()
        val preso = prenderLeitura(File(pasta.root, "p.json"))
        val solta = thread { Thread.sleep(60); preso.close() }
        assertEquals(1, abrir().getInt("a", 0))
        solta.join()
    }

    @Test fun `arquivo que nao se consegue ler derruba a abertura e fica como estava`() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        abrir().edit().putInt("a", 1).commit()
        Context(pasta.root).close()
        val arquivo = File(pasta.root, "p.json")
        val antes = arquivo.readText()
        prenderLeitura(arquivo).use { assertThrows(IOException::class.java) { abrir() } }
        assertEquals(antes, arquivo.readText())
        assertEquals(1, abrir().getInt("a", 0))
    }

    @Test fun `arquivo preso o tempo todo devolve false`() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val preferencias = abrir()
        preferencias.edit().putInt("a", 1).commit()
        RandomAccessFile(File(pasta.root, "p.json"), "r").use {
            assertFalse(preferencias.edit().putInt("a", 2).commit())
        }
        assertEquals(1, reler().getInt("a", 0))
    }
}
