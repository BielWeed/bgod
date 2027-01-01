// A Ativação do computador. Quem decide é o mesmo controlador do celular; esta tela só mostra o que ele informa. O
// ActivationPanel do celular não é compilado aqui: ele fala em "celular" e "Apps Duplos", oferece envio pelo WhatsApp do
// Android, não mostra os dias restantes e depende de peças (avisos, ViewModel, Intent) que o computador não tem.
package telas

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import ativacao.AtivacaoNoComputador
import com.barberflow.app.activation.ActivationPlan
import com.barberflow.app.activation.ActivationProblem
import com.barberflow.app.activation.ActivationResult
import com.barberflow.app.activation.ActivationView
import com.barberflow.app.activation.PAID_OVER_STATUS
import com.barberflow.app.activation.TRIAL_EXPIRED_MESSAGE
import com.barberflow.app.activation.TRIAL_OVER_STATUS
import com.barberflow.app.activation.formatTrialEndDay
import com.barberflow.app.activation.paidExpiredMessage
import com.barberflow.app.activation.paidStatusText
import com.barberflow.app.activation.trialStatusText
import com.barberflow.app.messaging.roboDaJanela
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ligacao.EstadoDoMotor
import ligacao.MotivoDoProblema

internal const val ATIVACAO_TITULO = "Ativação"
internal const val ATIVACAO_LENDO = "Lendo a ativação deste computador…"
internal const val AINDA_NAO_ATIVADO = "Ainda não ativado: o robô do WhatsApp fica desligado até ativar"
internal const val ATIVADO_SEM_PRAZO = "Ativado neste computador, sem prazo ✓"
internal const val CODIGO_DO_COMPUTADOR = "Código deste computador"
internal const val BOTAO_COPIAR = "Copiar"
internal const val CODIGO_COPIADO = "Código do computador copiado."
internal const val MANDE_ESTE_CODIGO =
    "Mande este código para quem te vendeu o Barber Flow. Ele devolve o código de ativação."
internal const val SEM_CODIGO_DO_COMPUTADOR = "Não deu para ler o código deste computador."
internal const val FECHE_E_ABRA = "Feche e abra o programa de novo."
internal const val CAMPO_DO_CODIGO = "Código de ativação"
internal const val BOTAO_COLAR = "Colar"
internal const val BOTAO_ATIVAR = "Ativar"
internal const val AGORA_LIGUE_O_ROBO = "Agora ligue o robô em Instalação."
internal const val AGORA_TENTE_DE_NOVO = "Agora abra Instalação e clique em “$BOTAO_TENTAR_DE_NOVO”."
internal const val AGORA_VEJA_A_INSTALACAO = "Agora veja o aviso do robô em Instalação."
internal const val ROBO_AINDA_NAO_LIBERADO = "O robô ainda não está liberado nesta versão de teste."
internal const val NADA_PARA_COLAR = "Nada para colar. Copie o código de ativação primeiro."
internal const val CONFIRA_A_DATA = "Confira se a data e a hora deste computador estão certas."
internal const val UM_COMPUTADOR_SO =
    "Cada código de ativação vale para um computador só. Código de outro aparelho não vale aqui."
internal const val SE_FORMATAR =
    "Se o Windows for formatado, o código deste computador muda: peça um código novo para quem te vendeu."

/** Dias de calendário até o último dia que vale, no fuso do negócio; no próprio dia é zero. */
internal fun diasRestantes(fim: Instant, agora: Instant, zona: ZoneId): Long =
    ChronoUnit.DAYS.between(agora.atZone(zona).toLocalDate(), fim.atZone(zona).toLocalDate()).coerceAtLeast(0)

internal fun textoDosDias(dias: Long): String = when (dias) {
    0L -> "Termina hoje."
    1L -> "Falta 1 dia."
    else -> "Faltam $dias dias."
}

internal fun linhaDaAtivacao(vista: ActivationView, zona: ZoneId): String {
    val fim = vista.expiresAt
    return when {
        vista.trialActive && fim != null -> trialStatusText(fim, zona)
        vista.paidActive && fim != null -> paidStatusText(fim, zona)
        vista.activated -> ATIVADO_SEM_PRAZO
        vista.trialExpired -> TRIAL_OVER_STATUS
        vista.paidExpired -> PAID_OVER_STATUS
        else -> AINDA_NAO_ATIVADO
    }
}

/** O aviso quando o que já está guardado não vale. */
internal fun problemaDaAtivacao(problema: ActivationProblem, fim: Instant?, zona: ZoneId): String = when (problema) {
    ActivationProblem.NO_DEVICE_ID -> SEM_CODIGO_DO_COMPUTADOR
    ActivationProblem.WRONG_DEVICE -> resultadoDaAtivacao(ActivationResult.WRONG_DEVICE)
    ActivationProblem.INVALID_CODE -> "O código guardado neste computador não vale. Cole o código de ativação de novo."
    ActivationProblem.STORAGE -> "Não deu para ler o código guardado neste computador. Cole o código de ativação de novo."
    ActivationProblem.TRIAL_EXPIRED -> TRIAL_EXPIRED_MESSAGE
    ActivationProblem.PAID_EXPIRED -> paidExpiredMessage(fim, zona)
}

internal fun resultadoDaAtivacao(resultado: ActivationResult): String = when (resultado) {
    ActivationResult.ACTIVATED -> "Pronto! Barber Flow ativado neste computador."
    ActivationResult.INVALID_CODE -> "Código inválido. Confira se copiou o código inteiro."
    ActivationResult.WRONG_DEVICE ->
        "Este código é de outro aparelho. Mande o código deste computador para quem te vendeu."
    ActivationResult.NO_DEVICE_ID -> SEM_CODIGO_DO_COMPUTADOR
    ActivationResult.STORAGE -> "Não deu para salvar. Tente de novo."
    // Com a data do computador adiantada um código bom parece vencido: sem a segunda frase o dono pediria outro sem fim.
    ActivationResult.TRIAL_EXPIRED -> "Este código de teste já venceu. Peça um novo para quem te vendeu. $CONFIRA_A_DATA"
    ActivationResult.ALREADY_PERMANENT ->
        "Este computador já está ativado para sempre; o código de teste não é necessário."
    ActivationResult.TRIAL_NOT_NEWER ->
        "Este computador já tem um teste grátis que dura o mesmo tempo ou mais. Nada foi mudado."
    ActivationResult.PAID_EXPIRED -> "Este código já venceu. Peça um novo para quem te vendeu. $CONFIRA_A_DATA"
    ActivationResult.PAID_NOT_NEWER ->
        "Este computador já tem um plano pago que dura o mesmo tempo ou mais. Nada foi mudado."
    ActivationResult.ALREADY_PAID -> "Este computador já tem plano pago; o código de teste não é necessário."
    ActivationResult.PAID_ALREADY_PERMANENT ->
        "Este computador já está ativado para sempre; este código não é necessário."
}

/**
 * O que ela precisa fazer, depois de ativar, para o robô deste computador voltar. A ativação nunca o liga sozinha: ela pode
 * ter passado a usar o do celular, e dois responderiam em dobro. Com o programa travado, não manda ligar. Nulo: nada a fazer, porque ele está respondendo, ligando ou
 * volta sozinho. [robo] nulo: a janela não tem robô.
 */
private fun lembreteDoRobo(robo: EstadoDoMotor?): String? {
    if (robo?.travado == true) return ROBO_AINDA_NAO_LIBERADO
    if (robo == null || !robo.pedido) return AGORA_LIGUE_O_ROBO
    val parada = robo.parada ?: return null
    return when (parada.motivo) {
        // O botão só é citado onde ele resolve: é o caso em que nada acontece sem o clique.
        MotivoDoProblema.NAO_LIGADO -> AGORA_TENTE_DE_NOVO.takeUnless { parada.voltaSozinho }
        MotivoDoProblema.LIMITE_DA_HORA -> null
        // Enquanto ele não desiste, continua tentando sozinho.
        MotivoDoProblema.SEM_VER_O_WHATSAPP -> AGORA_VEJA_A_INSTALACAO.takeIf { parada.desistiu }
        MotivoDoProblema.SEM_PERMISSAO, MotivoDoProblema.PAUSOU_SOZINHO, MotivoDoProblema.PONTE_RECUSOU ->
            AGORA_VEJA_A_INSTALACAO
    }
}

private data class Retorno(val texto: String, val erro: Boolean)

private data class Retrato(val vista: ActivationView, val dias: Long?, val conferirData: Boolean)

private fun retrato(ativacao: AtivacaoNoComputador, zona: ZoneId): Retrato {
    val controle = ativacao.controle
    val vista = controle.view()
    val fim = vista.expiresAt?.takeIf { vista.activated }
    val dias = fim?.let { diasRestantes(it, controle.effectiveNow(), zona) }
    // Faltar mais do que o código dura desde que saiu só acontece com a data do computador atrasada.
    val emissao = vista.licenseId?.takeIf { fim != null }?.let(ativacao::emitidoEm)
    val atrasada = fim != null && dias != null && emissao != null && dias > diasRestantes(fim, emissao, zona)
    return Retrato(vista, dias.takeUnless { atrasada }, atrasada || controle.expiredByUnconfirmedClock())
}

@Composable
internal fun TelaAtivacao(ativacao: AtivacaoNoComputador, zona: ZoneId) {
    val areaDeTransferencia = LocalClipboardManager.current
    val context = LocalContext.current
    val escopo = rememberCoroutineScope()
    var lido by remember(ativacao) { mutableStateOf<Retrato?>(null) }
    var codigo by rememberSaveable { mutableStateOf("") }
    var retorno by remember { mutableStateOf<Retorno?>(null) }
    var ativando by remember { mutableStateOf(false) }

    LaunchedEffect(ativacao, zona) {
        withContext(Dispatchers.IO) { ativacao.controle.initialize() }
        while (true) {
            // Fora da linha que desenha a tela: o retrato lê o arquivo, e um arquivo preso faz a leitura esperar.
            lido = withContext(Dispatchers.IO) { retrato(ativacao, zona) }
            withContext(Dispatchers.Main.immediate) { delay(1000) }
        }
    }

    fun ativar() {
        if (ativando) return
        ativando = true
        retorno = null
        escopo.launch {
            try {
                // Conferir a assinatura não é trabalho para a linha que desenha a tela.
                val resultado = withContext(Dispatchers.Default) { ativacao.controle.activate(codigo) }
                val novo = withContext(Dispatchers.IO) { retrato(ativacao, zona) }
                lido = novo
                val certo = resultado == ActivationResult.ACTIVATED
                val fim = novo.vista.expiresAt
                val texto = when {
                    certo && novo.vista.plan == ActivationPlan.TRIAL && fim != null ->
                        "Pronto! Teste grátis ativado até ${formatTrialEndDay(fim, zona)}."
                    certo && novo.vista.plan == ActivationPlan.PAID && fim != null ->
                        "Pronto! Plano pago ativado até ${formatTrialEndDay(fim, zona)}."
                    else -> resultadoDaAtivacao(resultado)
                }
                val lembrete = if (certo) lembreteDoRobo(roboDaJanela(context)?.estado?.value) else null
                retorno = Retorno(listOfNotNull(texto, lembrete).joinToString(" "), erro = !certo)
                if (certo) codigo = ""
            } finally {
                ativando = false
            }
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(ATIVACAO_TITULO, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
        val atual = lido
        if (atual == null || !atual.vista.initialized) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(ATIVACAO_LENDO)
            return@Column
        }
        val vista = atual.vista
        Text(linhaDaAtivacao(vista, zona), style = MaterialTheme.typography.titleMedium)
        atual.dias?.let { Text(textoDosDias(it), style = MaterialTheme.typography.bodyLarge) }
        val codigoDoAparelho = vista.deviceCode
        vista.problem
            // Sem código do computador o aviso já aparece logo abaixo.
            ?.takeUnless { it == ActivationProblem.NO_DEVICE_ID }
            ?.let { Text(problemaDaAtivacao(it, vista.expiresAt, zona), color = MaterialTheme.colorScheme.error) }
        if (atual.conferirData) Text(CONFIRA_A_DATA)

        Text(CODIGO_DO_COMPUTADOR, style = MaterialTheme.typography.titleMedium)
        if (codigoDoAparelho == null) {
            Text(SEM_CODIGO_DO_COMPUTADOR, color = MaterialTheme.colorScheme.error)
            Text(FECHE_E_ABRA)
        } else {
            SelectionContainer {
                Text(codigoDoAparelho, style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Monospace)
            }
            OutlinedButton(
                modifier = Modifier.heightIn(min = 48.dp),
                onClick = {
                    areaDeTransferencia.setText(AnnotatedString(codigoDoAparelho))
                    retorno = Retorno(CODIGO_COPIADO, erro = false)
                },
            ) { Text(BOTAO_COPIAR) }
            Text(MANDE_ESTE_CODIGO)
        }

        // Durante o teste ou o plano pago o campo continua: é por ele que se renova ou se passa ao permanente.
        val permanente = vista.activated && vista.plan == ActivationPlan.LIFETIME
        if (!permanente && codigoDoAparelho != null) {
            OutlinedTextField(
                value = codigo,
                onValueChange = { codigo = it },
                label = { Text(CAMPO_DO_CODIGO) },
                minLines = 3,
                maxLines = 6,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    enabled = !ativando,
                    modifier = Modifier.heightIn(min = 48.dp),
                    onClick = {
                        val colado = areaDeTransferencia.getText()?.text.orEmpty()
                        if (colado.isBlank()) {
                            retorno = Retorno(NADA_PARA_COLAR, erro = true)
                        } else {
                            codigo = colado
                            retorno = null
                        }
                    },
                ) { Text(BOTAO_COLAR) }
                Button(
                    enabled = !ativando && codigo.isNotBlank(),
                    modifier = Modifier.heightIn(min = 48.dp),
                    onClick = ::ativar,
                ) { Text(BOTAO_ATIVAR) }
            }
        }
        retorno?.let {
            Text(it.texto, color = if (it.erro) MaterialTheme.colorScheme.error else Color.Unspecified)
        }
        Text(UM_COMPUTADOR_SO, style = MaterialTheme.typography.bodyMedium)
        Text(SE_FORMATAR, style = MaterialTheme.typography.bodyMedium)
    }
}
