package ativacao

import com.barberflow.app.activation.ActivationClockStore
import com.barberflow.app.activation.PendingClockJump
import java.time.Instant

/**
 * O maior instante já visto, guardado duas vezes. Vale o MAIOR dos dois, então apagar um só arquivo (e voltar a data)
 * não devolve os dias do teste. Não tranca quem é honesto: o controlador nunca anota além do vencimento do código em
 * uso, então um código novo, que vence depois, sempre vale; e a venda permanente nem olha o relógio.
 *
 * Limites que sobram sem servidor: apagar as DUAS marcas e voltar a data revive o teste; e voltar a data menos de 6 h
 * depois de abrir o programa já vencido também revive, porque esse salto ainda não tinha sido confirmado (a mesma
 * regra que salva quem errou a data sem querer).
 */
internal class RelogioEmDoisLugares(
    private val primeiro: ActivationClockStore,
    private val segundo: ActivationClockStore,
) : ActivationClockStore {
    /**
     * A marca atrasada ou apagada é regravada já na leitura: depois do vencimento o controlador não anota mais nada, e ela
     * ficaria para trás para sempre.
     */
    override fun read(): Instant? {
        val doPrimeiro = primeiro.read()
        val doSegundo = segundo.read()
        val maior = listOfNotNull(doPrimeiro, doSegundo).maxOrNull() ?: return null
        if (doPrimeiro != maior) runCatching { primeiro.write(maior) }
        if (doSegundo != maior) runCatching { segundo.write(maior) }
        return maior
    }

    /**
     * Os dois têm de aceitar: com um recusando, o controlador não dá o instante por anotado e tenta os dois de novo na rodada
     * seguinte. O que aceitou já fica gravado.
     */
    override fun write(value: Instant) {
        val gravouPrimeiro = runCatching { primeiro.write(value) }
        val gravouSegundo = runCatching { segundo.write(value) }
        gravouPrimeiro.getOrThrow()
        gravouSegundo.getOrThrow()
    }

    /**
     * Salto que não passa do maior instante já visto foi confirmado e só sobrou porque um dos lugares não gravava: relido,
     * encurtaria a espera da próxima data errada.
     */
    override fun readPendingJump(): PendingClockJump? {
        val visto = listOfNotNull(primeiro.read(), segundo.read()).maxOfOrNull { it.toEpochMilli() } ?: Long.MIN_VALUE
        return listOfNotNull(primeiro.readPendingJump(), segundo.readPendingJump()).firstOrNull { it.wallMs > visto }
    }

    /** Aqui os dois têm de aceitar: um salto velho que sobrasse num deles voltaria a ser lido. */
    override fun writePendingJump(jump: PendingClockJump?) {
        val gravouPrimeiro = runCatching { primeiro.writePendingJump(jump) }
        val gravouSegundo = runCatching { segundo.writePendingJump(jump) }
        gravouPrimeiro.getOrThrow()
        gravouSegundo.getOrThrow()
    }
}
