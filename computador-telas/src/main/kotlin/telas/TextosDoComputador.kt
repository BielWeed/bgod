// As frases do celular que prometem o que o computador não faz (ele não lê os contatos). A troca é pela frase inteira, no
// mesmo ponto em que "toque" vira "clique" ([LocalTextoDoAparelho]); no celular nada disto existe.
package telas

import com.barberflow.app.clientesconversas.ClientesTextos

internal const val VAZIO_NO_COMPUTADOR =
    "Traga os clientes pela cópia de segurança do celular (em Instalação, no menu) ou cadastre à mão. " +
        "Quem escrever no WhatsApp, o robô cadastra sozinho."
internal const val VAZIO_COM_SEM_CADASTRO_NO_COMPUTADOR =
    "Traga os clientes pela cópia de segurança do celular (em Instalação, no menu) ou cadastre à mão."
internal const val RECONHECE_NO_COMPUTADOR =
    "O robô reconhece pelo nome que veio dos contatos do celular. Este computador não atualiza esse nome sozinho."
internal const val NOME_REPETIDO_NO_COMPUTADOR = "Para bloquear, espere essa pessoa escrever no WhatsApp."

private val SO_NO_COMPUTADOR = mapOf(
    ClientesTextos.VAZIO_TODOS_TEXTO to VAZIO_NO_COMPUTADOR,
    ClientesTextos.VAZIO_TODOS_TEXTO_COM_SEM_CADASTRO to VAZIO_COM_SEM_CADASTRO_NO_COMPUTADOR,
    ClientesTextos.RECONHECE_PELO_NOME to RECONHECE_NO_COMPUTADOR,
    ClientesTextos.DICA_NOME_REPETIDO to NOME_REPETIDO_NO_COMPUTADOR,
)

internal fun textoDoComputador(texto: String): String = SO_NO_COMPUTADOR[texto] ?: paraClique(texto)
