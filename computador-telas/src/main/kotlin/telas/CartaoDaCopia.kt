// O cartão "Cópia de segurança", no fim da Instalação (no celular ela também fica lá).
package telas

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.barberflow.app.messaging.roboDaJanela
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val COPIA_TITULO = "Cópia de segurança"
internal const val COPIA_O_QUE_E =
    "Serviços, equipe, horários, folgas, clientes e agendamentos num arquivo só, no mesmo formato do celular. " +
        "Ele tem os dados dos seus clientes: guarde em lugar seguro."
internal const val BOTAO_FAZER_COPIA = "Fazer cópia"
internal const val BOTAO_RESTAURAR_COPIA = "Restaurar cópia"
internal const val BOTAO_RESTAURAR = "Restaurar"
internal const val BOTAO_CANCELAR = "Cancelar"
internal const val COPIA_RESTAURANDO = "Restaurando… espere terminar."
internal const val COPIA_AUTOMATICA_FALHOU = "A cópia automática de hoje não deu certo."

private const val DE_QUANTO_EM_QUANTO_OLHAR_MS = 60 * 60 * 1000L

internal fun textoDaCopiaAutomatica(pasta: String) =
    "Com o programa aberto, ele também guarda sozinho uma cópia por dia e mantém as 7 últimas. Ficam neste computador, em: $pasta"

internal fun textoDeConfirmar(nome: String) =
    "Restaurar troca a agenda, os clientes, os serviços e a equipe deste computador pelo que está em $nome. Lembretes, " +
        "histórico e conversas de agora são apagados. O robô fica desligado e não volta sozinho. Antes de trocar, o programa " +
        "guarda uma cópia do que há agora."

/** A cópia ligada a uma janela: o que o cartão mostra vive aqui para não se perder ao trocar de tela. */
internal class CopiasNaJanela(val copia: CopiaDeSeguranca, val arquivos: EscolhaDeArquivo) {
    var mensagem by mutableStateOf<String?>(null)
    var paraConfirmar by mutableStateOf<File?>(null)
    var escolhendo by mutableStateOf(false)
    var trocando by mutableStateOf(false)
    var automaticaFalhou by mutableStateOf(false)

    /** Sobe a cada restauração feita: a casca relê tudo. */
    var restauracoes by mutableIntStateOf(0)
}

/** Faz a cópia do dia ao abrir e confere de hora em hora, para a janela que fica aberta virar o dia. */
@Composable
internal fun CopiaAutomatica(copias: CopiasNaJanela) {
    LaunchedEffect(copias) {
        while (true) {
            copias.automaticaFalhou = try {
                copias.copia.copiaDoDia()
                false
            } catch (cancelada: CancellationException) {
                throw cancelada
            } catch (_: Exception) {
                true
            }
            withContext(Dispatchers.Main.immediate) { delay(DE_QUANTO_EM_QUANTO_OLHAR_MS) }
        }
    }
}

/** [executar] é o mesmo das gravações das telas: uma por vez, e o X espera. */
@Composable
internal fun CartaoDaCopia(copias: CopiasNaJanela, ocupado: Boolean, executar: (suspend () -> String) -> Unit) {
    val escopo = rememberCoroutineScope()
    val context = LocalContext.current
    var pasta by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(copias) {
        pasta = withContext(Dispatchers.IO) { runCatching { copias.copia.pastaDasCopias.path }.getOrNull() }
    }
    val livre = !ocupado && !copias.escolhendo

    fun escolher(escolha: suspend () -> File?, depois: (File) -> Unit) {
        if (copias.escolhendo) return
        copias.escolhendo = true
        copias.mensagem = null
        copias.paraConfirmar = null
        escopo.launch {
            try {
                escolha()?.let(depois)
            } catch (cancelada: CancellationException) {
                throw cancelada
            } catch (_: Exception) {
                copias.mensagem = NAO_DEU
            } finally {
                copias.escolhendo = false
            }
        }
    }

    val cores = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = cores.surface,
        border = BorderStroke(1.dp, cores.outlineVariant),
    ) {
        Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                COPIA_TITULO,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                modifier = Modifier.semantics { heading() },
            )
            Text(COPIA_O_QUE_E, style = MaterialTheme.typography.bodyMedium, color = cores.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    enabled = livre,
                    modifier = Modifier.heightIn(min = 50.dp),
                    onClick = {
                        escolher({ copias.arquivos.ondeSalvar(NOME_DA_COPIA) }) { destino ->
                            executar {
                                copias.mensagem = copias.copia.fazerCopia(destino).mensagem
                                ""
                            }
                        }
                    },
                ) { Text(BOTAO_FAZER_COPIA, style = MaterialTheme.typography.titleMedium) }
                OutlinedButton(
                    enabled = livre,
                    modifier = Modifier.heightIn(min = 50.dp),
                    onClick = {
                        escolher({ copias.arquivos.qualAbrir() }) { arquivo ->
                            executar {
                                // Arquivo que não serve diz o motivo antes de qualquer pergunta.
                                val motivo = copias.copia.conferir(arquivo)
                                if (motivo != null) copias.mensagem = motivo else copias.paraConfirmar = arquivo
                                ""
                            }
                        }
                    },
                ) { Text(BOTAO_RESTAURAR_COPIA, style = MaterialTheme.typography.titleMedium, color = cores.onSurface) }
            }
            copias.paraConfirmar?.let { arquivo ->
                Text(textoDeConfirmar(arquivo.name), style = MaterialTheme.typography.bodyLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(
                        enabled = livre,
                        onClick = {
                            executar {
                                copias.paraConfirmar = null
                                copias.trocando = true
                                try {
                                    val resposta = restaurarComORoboPreso(copias.copia, roboDaJanela(context), arquivo)
                                    copias.mensagem = resposta.mensagem
                                    if (resposta.deuCerto) copias.restauracoes++
                                } finally {
                                    copias.trocando = false
                                }
                                ""
                            }
                        },
                    ) { Text(BOTAO_RESTAURAR) }
                    OutlinedButton(enabled = livre, onClick = { copias.paraConfirmar = null }) {
                        Text(BOTAO_CANCELAR, color = cores.onSurface)
                    }
                }
            }
            if (copias.trocando) Text(COPIA_RESTAURANDO, style = MaterialTheme.typography.bodyLarge)
            copias.mensagem?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
            if (copias.automaticaFalhou) Text(COPIA_AUTOMATICA_FALHOU, style = MaterialTheme.typography.bodyMedium, color = cores.error)
            pasta?.let { Text(textoDaCopiaAutomatica(it), style = MaterialTheme.typography.bodySmall, color = cores.onSurfaceVariant) }
        }
    }
}
