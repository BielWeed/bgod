// Fechar com tudo junto: restauração de cópia em curso, robô ligado e o instalador pedindo para fechar.
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import telas.Fechamento
import telas.SituacaoDoFechamento

private fun esperarNoRelogio(oque: String, condicao: () -> Boolean) {
    val limite = System.nanoTime() + 10_000_000_000L
    while (!condicao()) {
        if (System.nanoTime() > limite) throw AssertionError("não aconteceu em 10 s: $oque")
        Thread.sleep(10)
    }
}

class JuncaoFechamentoTest {
    @get:Rule val teto = Timeout.seconds(60)

    @Test
    fun `a ordem e a restauracao acabar, o robo parar e so entao a janela fechar, uma vez`() {
        val escopo = CoroutineScope(Dispatchers.Default)
        val restaurando = AtomicBoolean(true)
        val passos = CopyOnWriteArrayList<String>()
        val fechamento = Fechamento(
            escopo,
            // A restauração roda dentro de uma gravação da tela.
            restaurando::get,
            { passos.add("fechar a janela") },
            limiteMs = 100,
            encerramento = {
                {
                    passos.add(if (restaurando.get()) "parar o robô no meio da troca" else "parar o robô")
                    true
                }
            },
            semPrazo = restaurando::get,
        )

        fechamento.pedirDeFora()
        // O instalador insiste e a pessoa clica no X: nada muda durante a espera.
        fechamento.pedirDeFora()
        fechamento.pedir()
        Thread.sleep(500)
        assertEquals(emptyList<String>(), passos.toList(), "passou do prazo comum e cortou a restauração")
        assertEquals(SituacaoDoFechamento.SALVANDO, fechamento.situacao)

        restaurando.set(false)
        esperarNoRelogio("fechar") { passos.size == 2 }
        Thread.sleep(200)
        assertEquals(listOf("parar o robô", "fechar a janela"), passos.toList())
        escopo.cancel()
    }

    @Test
    fun `o pedido do instalador nao conta como o segundo clique no aviso de que talvez nao salvou`() {
        val escopo = CoroutineScope(Dispatchers.Default)
        val fechou = AtomicInteger()
        val fechamento = Fechamento(escopo, { true }, { fechou.incrementAndGet() }, limiteMs = 100)
        fechamento.pedirDeFora()
        esperarNoRelogio("o aviso") { fechamento.situacao == SituacaoDoFechamento.TALVEZ_NAO_SALVOU }

        fechamento.pedirDeFora()

        assertEquals(0, fechou.get(), "o instalador dispensou o aviso pela pessoa")
        assertEquals(SituacaoDoFechamento.TALVEZ_NAO_SALVOU, fechamento.situacao)
        // A pessoa, sim.
        fechamento.pedir()
        assertEquals(1, fechou.get())
        escopo.cancel()
    }

    @Test
    fun `sem nada em curso o pedido do instalador fecha na hora`() {
        val escopo = CoroutineScope(Dispatchers.Default)
        val fechou = AtomicInteger()
        Fechamento(escopo, { false }, { fechou.incrementAndGet() }).pedirDeFora()
        assertEquals(1, fechou.get())
        escopo.cancel()
    }
}
