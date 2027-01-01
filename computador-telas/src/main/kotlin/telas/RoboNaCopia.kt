// A ligação da cópia de segurança com o robô desta janela. Restaurar troca o banco por baixo dele: antes, o Ligar fica preso e
// o robô para de verdade. Parada que não se confirma cancela a restauração.
package telas

import java.io.File
import ligacao.RoboDaJanela

/** [RoboDaJanela.pararEEsperar] devolve falso quando não parou, e a [ParaORobo] só entende falha. */
internal fun paraORobo(robo: RoboDaJanela) = ParaORobo { check(robo.pararEEsperar()) { "o robô não parou" } }

/**
 * Restaura com o Ligar preso do começo ao fim: um clique em Ligar no meio não põe o robô sobre o banco que está sendo
 * trocado. Solta sempre, dê certo ou não. [robo] nulo: a janela não tem robô.
 */
internal suspend fun restaurarComORoboPreso(copia: CopiaDeSeguranca, robo: RoboDaJanela?, arquivo: File): RespostaDaCopia {
    val segura = robo?.segurarOLigar()
    return try {
        copia.restaurar(arquivo)
    } finally {
        segura?.close()
    }
}
