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
    override fun read(): Instant? = listOfNotNull(primeiro.read(), segundo.read()).maxOrNull()

    /** Basta um dos dois aceitar; o outro é tentado de novo na próxima anotação. */
    override fun write(value: Instant) {
        val gravouPrimeiro = runCatching { primeiro.write(value) }
        val gravouSegundo = runCatching { segundo.write(value) }
        if (gravouPrimeiro.isFailure && gravouSegundo.isFailure) gravouPrimeiro.getOrThrow()
    }

    override fun readPendingJump(): PendingClockJump? = primeiro.readPendingJump() ?: segundo.readPendingJump()

    /** Aqui os dois têm de aceitar: um salto velho que sobrasse num deles voltaria a ser lido. */
    override fun writePendingJump(jump: PendingClockJump?) {
        val gravouPrimeiro = runCatching { primeiro.writePendingJump(jump) }
        val gravouSegundo = runCatching { segundo.writePendingJump(jump) }
        gravouPrimeiro.getOrThrow()
        gravouSegundo.getOrThrow()
    }
}
