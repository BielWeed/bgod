package com.barberflow.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import androidx.core.graphics.ColorUtils
import com.barberflow.app.contatos.ContatoCelular
import com.barberflow.app.contatos.ContatosListaTela
import com.barberflow.app.contatos.LeituraContatos
import com.barberflow.app.contatos.NumeroContato
import com.barberflow.app.contatos.rememberContatosListaEstado
import com.barberflow.app.data.ClientEntity
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.max
import kotlin.math.min

/** Item 2: o par Cliente|Bloquear inteiro em qualquer letra; quando não cabe ao lado do nome, desce. */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class ContatosSeletorLetraTest : ClientesHarness() {
    private val elenco = listOf(
        ContatoCelular(1L, "k-andre", "André Souza", listOf(NumeroContato("(34) 99811-2020", null, 2, null))),
        ContatoCelular(2L, "k-carlos", "Carlos Mendes", listOf(NumeroContato("(34) 99321-4455", null, 2, null))),
    )

    private fun abrirContatos(escala: Float) {
        mostrar(fontScale = escala) {
            ContatosListaTela(
                estado = rememberContatosListaEstado(),
                leitura = LeituraContatos.Lidos(elenco, false),
                clientes = listOf(ClientEntity("c-andre", "André Souza", "(34) 99811-2020", null, true)),
                conversas = emptyList(),
                onSalvar = {},
                onFechar = {},
            )
        }
    }

    /** A lista é preguiçosa e em letra grande a primeira linha a enche: rola até a linha do Carlos existir. */
    private fun ateOCarlos() {
        repeat(20) { if (nodeWithDescriptionOrNull("Cliente, Carlos Mendes") == null) rolarLista(40f * density) }
    }

    @Test
    fun `selector labels stay whole at 1_0x`() = confere(1.0f)

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi")
    fun `selector labels stay whole at 1_0x on a narrow screen`() = confere(1.0f, exigeAoLado = false)

    @Test
    fun `selector labels stay whole at 1_3x`() = confere(1.3f)

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi")
    fun `selector labels stay whole at 1_3x on a narrow screen`() = confere(1.3f)

    @Test
    fun `selector labels stay whole at 2_0x`() = confere(2.0f)

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi")
    fun `selector labels stay whole at 2_0x on a narrow screen`() = confere(2.0f)

    private fun confere(escala: Float, exigeAoLado: Boolean = true) {
        abrirContatos(escala)
        ateOCarlos()
        val onde = "seletor ${escala}x"
        for (rotulo in listOf("Cliente", "Bloquear")) {
            val no = nodeWithDescription("$rotulo, Carlos Mendes")
            assertTrue("$onde: $rotulo tem ${no.heightDp()}dp", no.size.height / density >= 47.5f && no.size.width / density >= 47.5f)
            confereInteiro(textoSolto(rotulo), onde)
        }
        confereInteiro(textoSolto("Carlos Mendes"), onde)
        if (escala == 1f) {
            val cliente = nodeWithDescription("Cliente, Carlos Mendes").boundsInRoot
            if (exigeAoLado) {
                val nome = textoSolto("Carlos Mendes").boundsInRoot
                assertTrue("em letra normal o seletor fica ao lado do nome", cliente.left >= nome.right && cliente.top < nome.bottom)
            } else {
                val telefone = textoSolto("(34) 99321-4455").boundsInRoot
                assertTrue(
                    "em 320dp/1.0x o seletor desce abaixo do telefone: telefone=$telefone, cliente=$cliente",
                    cliente.top >= telefone.bottom - 1f,
                )
            }
            val largura = nodeWithDescription("Bloquear, Carlos Mendes").widthDp()
            assertTrue("em letra normal cada metade segue com 68dp: $largura", kotlin.math.abs(largura - 68f) < 1f)
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi")
    fun `long phone number in 320dp at 1_0x drops selector below instead of squeezing`() {
        val contatos = listOf(
            ContatoCelular(1L, "k-carlos", "Carlos Mendes", listOf(NumeroContato("+55 (34) 99321-4455", null, 2, null))),
        )
        mostrar(fontScale = 1.0f) {
            ContatosListaTela(
                estado = rememberContatosListaEstado(),
                leitura = LeituraContatos.Lidos(contatos, false),
                clientes = emptyList(),
                conversas = emptyList(),
                onSalvar = {},
                onFechar = {},
            )
        }
        val telefone = textoSolto("+55 (34) 99321-4455")
        val seletor = nodeWithDescription("Cliente, Carlos Mendes").boundsInRoot
        assertTrue(
            "com telefone longo em 320dp/1.0x o seletor deve descer: telefone=${telefone.boundsInRoot}, seletor=$seletor",
            seletor.top >= telefone.boundsInRoot.bottom - 1f,
        )
        confereInteiro(telefone, "telefone longo 320dp 1.0x")
    }

    @Test
    fun `disabled Bloquear segment has WCAG AA contrast on disabled background`() {
        val repetidos = listOf(
            ContatoCelular(1L, "k-p1", "Pedro Alves", listOf(NumeroContato("(34) 99111-1111", null, 2, null))),
            ContatoCelular(2L, "k-p2", "Pedro Alves", listOf(NumeroContato("(34) 99222-2222", null, 2, null))),
        )
        mostrar(fontScale = 1.0f) {
            ContatosListaTela(
                estado = rememberContatosListaEstado(),
                leitura = LeituraContatos.Lidos(repetidos, false),
                clientes = emptyList(),
                conversas = emptyList(),
                onSalvar = {},
                onFechar = {},
            )
        }
        val bloquear = textoSolto("Bloquear").boundsInRoot
        val decor = activity.window.decorView
        val bitmap = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bitmap))
        val left = max(0, bloquear.left.toInt())
        val top = max(0, bloquear.top.toInt())
        val right = min(bitmap.width, bloquear.right.toInt())
        val bottom = min(bitmap.height, bloquear.bottom.toInt())
        var darkestLum = 1.0
        for (y in top until bottom) {
            for (x in left until right) {
                val lum = ColorUtils.calculateLuminance(bitmap.getPixel(x, y))
                if (lum < darkestLum) darkestLum = lum
            }
        }
        val bgLum = ColorUtils.calculateLuminance(AndroidColor.rgb(0xF1, 0xED, 0xE6))
        val contrast = (max(bgLum, darkestLum) + 0.05) / (min(bgLum, darkestLum) + 0.05)
        assertTrue(
            "contraste do texto 'Bloquear' desabilitado sobre #F1EDE6 deve ser >= 4.5:1; medido=$contrast (darkestLum=$darkestLum, bgLum=$bgLum)",
            contrast >= 4.5,
        )
    }
}
