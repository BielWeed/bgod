// A Instalação do computador (desenho 3): os três passos para o robô responder daqui. A tela só mostra o que o
// [ControleDaInstalacao] informa e só pede o que ele sabe fazer.
package telas

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.Laptop
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.barberflow.app.ui.FeedbackBanner
import com.barberflow.app.ui.FeedbackKind
import com.barberflow.app.ui.theme.BarberColors
import plataforma.AoLigar

internal const val INSTALACAO_TITULO = "Ligar o robô neste computador"
internal const val PASSO_WHATSAPP = "WhatsApp do Windows"
internal const val PASSO_WHATSAPP_CONECTADO = "WhatsApp do Windows conectado"
internal const val PASSO_LIGAR = "Ligar o robô"
internal const val PASSO_LIGADO = "Robô ligado neste computador"
internal const val PASSO_DORMIR = "Manter o computador ligado"
internal const val NESTE_COMPUTADOR = "Neste computador"
internal const val NO_CELULAR = "No celular"
internal const val AVISO_DOS_DOIS = "O robô já está ligado no celular? Desligue lá primeiro."
internal const val BOTAO_INSTALAR_WHATSAPP = "Instalar o WhatsApp"
internal const val ABRIR_COM_O_WINDOWS = "Abrir o Barber junto com o Windows"
internal const val CHAVE_ABRIR_COM_O_WINDOWS = "abrir-com-o-windows"
internal const val BOTAO_LIGAR = "Ligar o robô neste computador"
internal const val BOTAO_DESLIGAR = "Desligar o robô deste computador"
internal const val BOTAO_NAO_DORMIR = "Não deixar este computador dormir"
internal const val FICA_NO_CELULAR = "O robô fica no celular. Este computador não responde ninguém."
internal const val DESLIGUE_ANTES = "Para o robô responder no celular, desligue o deste computador primeiro."
internal const val SELO_FEITO = "Feito"
internal const val SELO_LIGADO = "Ligado"
internal const val SELO_NAO_CONECTADO = "Não conectado"
internal const val SELO_NAO_VERIFICADO = "Não verificado"
internal const val NAO_DEU = "Não deu para fazer isso agora. Nada mudou."
internal const val LIGANDO = "Ligando o robô. Ele ainda não está respondendo."
internal const val DEIXE_ABERTA = "Deixe esta janela aberta. Pode minimizar. Se fechar, o robô para."
internal const val ACORDADO = "Ele não vai dormir sozinho enquanto o robô estiver ligado. Não feche a tampa."
internal const val AVISOS_DO_ROBO = "O robô avisou"
private const val AVISOS_A_MOSTRA = 5
internal const val JA_CONFERI = "Já conferi"

internal const val CAMPO_DO_CONTATO = "Nome exato do contato de teste"
internal const val AJUDA_DO_CONTATO = "Escreva igual aparece no aviso do WhatsApp. O robô não responde a nenhuma outra pessoa."
internal const val FAIXA_SEM_CONTATO = "VERSÃO DE TESTE. O robô só responde a um contato: escreva o nome dele em Instalação."
internal const val AVISOS_LIGADOS_TITULO = "Deixe os avisos ligados. Sem o aviso na tela, o robô não vê a mensagem."

/** O que o dono precisa deixar ligado no Windows e no WhatsApp; nada disto o programa consegue conferir daqui. */
internal val AVISOS_LIGADOS_PASSOS = listOf(
    "Windows, Configurações, Sistema, Notificações (no Windows 10, “Notificações e ações”): avisos do WhatsApp ligados, " +
        "com banner, e “Não incomodar” (no Windows 10, “Assistente de foco”) desligado.",
    "Windows, Configurações, Privacidade e segurança (no Windows 10, “Privacidade”), Notificações: acesso às " +
        "notificações permitido.",
    "WhatsApp do computador: avisos de mensagem ligados, mostrando o texto da mensagem.",
    "Tela destravada, e a conversa de quem vai escrever fechada.",
)

internal fun faixaComContato(contato: String) = "VERSÃO DE TESTE. O robô só responde a “$contato”."

internal fun respondendoSo(contato: String) = "Só para “$contato”. Para trocar o contato, desligue primeiro."

internal const val BOTAO_TESTAR_AVISOS = "Testar os avisos"
internal const val BOTAO_ABRIR_AJUSTES = "Abrir as configurações de avisos"
internal const val AVISOS_NAO_TESTADOS = "Avisos ainda não testados. Teste antes de contar com o robô."
internal const val AVISOS_TESTANDO = "Testando os avisos. Se o Windows perguntar, responda Sim."
internal const val AVISOS_FUNCIONANDO = "Os avisos estão funcionando"
internal const val AVISOS_FUNCIONANDO_RESSALVA = "O teste usa um aviso do próprio Barber: os do WhatsApp também precisam estar ligados."
internal const val AVISOS_SEM_PERMISSAO = "O Windows ainda não deixa o Barber ler os avisos."
internal const val AVISOS_NAO_CHEGARAM = "O Barber mandou um aviso de teste e não conseguiu ler."
internal const val AVISOS_NAO_DEU = "Não deu para testar os avisos agora. Feche o programa, abra de novo e teste."
internal const val SEM_PROVA_DOS_AVISOS =
    "Os avisos ainda não foram testados: não dá para garantir que o robô vê as mensagens. Use “Testar os avisos” no passo 1."
internal const val DEIXE_O_WHATSAPP_MINIMIZADO =
    "Deixe o WhatsApp deste computador minimizado. Com a conversa aberta na tela, o Windows não avisa e o robô não vê a mensagem."
internal const val NAO_ABRIU_OS_AJUSTES = "Não deu para abrir as configurações. Abra o menu Iniciar, depois Configurações."

/** Os caminhos de cada Windows, também usados no cartão do problema. */
internal const val PERMISSAO_NO_WINDOWS_11 =
    "Configurações, Privacidade e segurança, Notificações. Ligue “Acesso à notificação” e " +
        "“Permita que os aplicativos acessem suas notificações”."
internal const val PERMISSAO_NO_WINDOWS_10 =
    "Configurações, Privacidade, Notificações. Clique em “Alterar”, ligue, e depois ligue " +
        "“Permitir que os aplicativos acessem suas notificações”."

internal val PASSOS_DA_PERMISSAO = listOf(
    "No Windows 11: $PERMISSAO_NO_WINDOWS_11",
    "No Windows 10: $PERMISSAO_NO_WINDOWS_10",
    "Depois de ligar, espere: o Barber confere sozinho por dois minutos. Passando disso, teste de novo.",
)

internal val PASSOS_SEM_CHEGAR = listOf(
    "Em Configurações, Sistema, Notificações (no Windows 10, “Notificações e ações”): deixe as notificações ligadas, " +
        "também as do Barber Flow.",
    "Reinicie o computador e teste de novo.",
)

/** A faixa que fica no alto da janela na versão de teste; nula nas outras. */
internal fun faixaDeTeste(soUmContato: Boolean, contato: String?): String? =
    if (!soUmContato) null else contato?.let(::faixaComContato) ?: FAIXA_SEM_CONTATO

/** Sem nome de ninguém, como os outros avisos. */
internal fun fraseDoMesmoNome(quantos: Int): String = if (quantos == 1) {
    "Um contato novo tem o mesmo nome de um cliente já cadastrado. Confira em Clientes."
} else {
    "$quantos contatos novos têm o mesmo nome de clientes já cadastrados. Confira em Clientes."
}

@Composable
internal fun TelaInstalacao(controle: ControleDaInstalacao, noFim: @Composable () -> Unit = {}) {
    val estado by remember(controle) { controle.estado }.collectAsState(null)
    // O clique roda no controle: sair desta tela não o corta, e a frase de erro espera a volta.
    val aviso by controle.acoes.aviso.collectAsState()
    fun fazer(acao: suspend () -> String?) = controle.acoes.fazer(acao)

    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 120.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Cabecalho()
            val atual = estado
            if (atual == null) {
                Text("Conferindo…", style = MaterialTheme.typography.bodyLarge)
            } else {
                atual.problema?.let { problema ->
                    CartaoDoProblema(
                        problema,
                        aoAbrirWhatsApp = { fazer(controle::abrirWhatsApp) },
                        aoTentarDeNovo = { fazer(controle::tentarDeNovo) },
                    )
                }
                // Com o problema à vista, o passo não pode continuar dizendo que está conectado.
                val whatsapp = if (atual.problema != null) SituacaoDoWhatsApp.NAO_CONECTADO else atual.whatsapp
                val daVez = when {
                    // Sem como conferir o WhatsApp, o robô respondendo não deixa o passo 1 como pendente.
                    whatsapp != SituacaoDoWhatsApp.CONECTADO &&
                        !(whatsapp == SituacaoDoWhatsApp.NAO_VERIFICADO && atual.roboLigado) -> 1
                    !atual.roboLigado -> 2
                    !atual.semDormir -> 3
                    else -> 0
                }
                // Com o cartão do problema à vista, o botão de abrir o WhatsApp é o dele.
                val abrirNoPasso: (() -> Unit)? = if (atual.problema == null) ({ fazer(controle::abrirWhatsApp) }) else null
                val instalar: (() -> Unit)? = if (atual.semWhatsApp) ({ fazer(controle::instalarWhatsApp) }) else null
                PassoDoWhatsApp(whatsapp, atual.notaDoWhatsApp, daVez == 1, abrirNoPasso, instalar) {
                    atual.avisosDoWindows?.let { situacao ->
                        TesteDosAvisos(
                            situacao,
                            testar = { fazer(controle::testarAvisos) },
                            abrirAjustes = { fazer(controle::abrirAjustesDosAvisos) },
                        )
                    }
                }
                PassoDoRobo(
                    ligado = atual.roboLigado,
                    tentando = atual.tentando,
                    comProblema = atual.problema != null,
                    daVez = daVez == 2,
                    soUmContato = atual.soUmContato,
                    contato = atual.contato,
                    semProva = atual.avisosDoWindows.let { it != null && it != SituacaoDosAvisos.FUNCIONANDO },
                    ligar = { nome -> fazer { if (atual.soUmContato) controle.ligarSo(nome) else controle.ligar() } },
                    desligar = { controle.acoes.fazerSempre(controle::desligar) },
                )
                PassoDeNaoDormir(atual.semDormir, daVez == 3) { fazer(controle::naoDeixarDormir) }
                atual.comOWindows?.let { CartaoDoInicio(it) { ligar -> fazer { controle.abrirComOWindows(ligar) } } }
                if (atual.avisos.isNotEmpty() || atual.mesmoNome.isNotEmpty()) {
                    AvisosDoRobo(atual.avisos.take(AVISOS_A_MOSTRA), atual.mesmoNome.size) {
                        fazer { controle.conferirMesmoNome(atual.mesmoNome) }
                    }
                }
            }
            noFim()
        }
        aviso?.let {
            FeedbackBanner(
                message = it,
                kind = FeedbackKind.WARNING,
                onDismiss = controle.acoes::dispensar,
                modifier = Modifier.align(Alignment.BottomCenter).padding(start = 24.dp, end = 24.dp, bottom = 16.dp),
            )
        }
    }
}

@Composable
private fun Cabecalho() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFF00695C)), contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.ContentCut, contentDescription = null, tint = Color.White)
        }
        Spacer(Modifier.width(16.dp))
        Column {
            Text(
                INSTALACAO_TITULO,
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.semantics { heading() },
            )
            Text("3 passos rápidos.", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PassoDoWhatsApp(
    situacao: SituacaoDoWhatsApp,
    nota: String?,
    daVez: Boolean,
    abrir: (() -> Unit)?,
    instalar: (() -> Unit)?,
    teste: @Composable () -> Unit,
) {
    val conectado = situacao == SituacaoDoWhatsApp.CONECTADO
    val (selo, frase) = when (situacao) {
        SituacaoDoWhatsApp.CONECTADO -> SELO_FEITO to "As conversas da barbearia aparecem no WhatsApp deste computador."
        SituacaoDoWhatsApp.NAO_CONECTADO ->
            SELO_NAO_CONECTADO to "Abra o WhatsApp deste computador e conecte com o celular da barbearia."
        SituacaoDoWhatsApp.NAO_VERIFICADO -> SELO_NAO_VERIFICADO to "Ainda não foi verificado."
    }
    CartaoDoPasso(
        numero = 1,
        titulo = if (conectado) PASSO_WHATSAPP_CONECTADO else PASSO_WHATSAPP,
        frase = nota ?: frase,
        daVez = daVez,
        feito = conectado,
        selo = selo,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(AVISOS_LIGADOS_TITULO, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold))
            AVISOS_LIGADOS_PASSOS.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
        }
        teste()
        if (!conectado) {
            if (abrir != null) BotaoDeContorno(BOTAO_ABRIR_WHATSAPP, abrir)
            if (instalar != null) BotaoDeContorno(BOTAO_INSTALAR_WHATSAPP, instalar)
        }
    }
}

/** Só afirma que os avisos funcionam depois de a ponte mandar um e ler de volta. */
@Composable
private fun TesteDosAvisos(situacao: SituacaoDosAvisos, testar: () -> Unit, abrirAjustes: () -> Unit) {
    val (frase, passos) = when (situacao) {
        SituacaoDosAvisos.NAO_TESTADOS -> AVISOS_NAO_TESTADOS to emptyList<String>()
        SituacaoDosAvisos.TESTANDO -> AVISOS_TESTANDO to emptyList<String>()
        SituacaoDosAvisos.FUNCIONANDO -> AVISOS_FUNCIONANDO to listOf(AVISOS_FUNCIONANDO_RESSALVA)
        SituacaoDosAvisos.FALTA_PERMISSAO -> AVISOS_SEM_PERMISSAO to PASSOS_DA_PERMISSAO
        SituacaoDosAvisos.NAO_CHEGOU -> AVISOS_NAO_CHEGARAM to PASSOS_SEM_CHEGAR
        SituacaoDosAvisos.NAO_DEU -> AVISOS_NAO_DEU to emptyList<String>()
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(frase, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Bold))
        passos.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
    }
    if (situacao == SituacaoDosAvisos.FALTA_PERMISSAO) BotaoDeContorno(BOTAO_ABRIR_AJUSTES, abrirAjustes)
    OutlinedButton(
        onClick = testar,
        enabled = situacao != SituacaoDosAvisos.TESTANDO,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
    ) {
        Text(BOTAO_TESTAR_AVISOS, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun PassoDoRobo(
    ligado: Boolean,
    tentando: Boolean,
    comProblema: Boolean,
    daVez: Boolean,
    soUmContato: Boolean,
    contato: String?,
    semProva: Boolean,
    ligar: (String) -> Unit,
    desligar: () -> Unit,
) {
    var noComputador by rememberSaveable { mutableStateOf(true) }
    var nome by rememberSaveable { mutableStateOf(contato.orEmpty()) }
    // Com problema à vista o passo não afirma que está ligado; o Desligar continua.
    val respondendo = ligado && !comProblema
    CartaoDoPasso(
        numero = 2,
        titulo = if (respondendo) PASSO_LIGADO else PASSO_LIGAR,
        frase = "Onde o robô vai responder os clientes? Escolha um aparelho só.",
        daVez = daVez,
        feito = respondendo,
        selo = if (respondendo) SELO_LIGADO else null,
    ) {
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Aparelho(Icons.Outlined.Laptop, NESTE_COMPUTADOR, "O celular não responde", noComputador, Modifier.weight(1f)) {
                noComputador = true
            }
            Aparelho(Icons.Outlined.Smartphone, NO_CELULAR, "O computador não responde", !noComputador, Modifier.weight(1f)) {
                noComputador = false
            }
        }
        AvisoDosDois()
        if (noComputador || ligado || tentando) {
            Text(DEIXE_O_WHATSAPP_MINIMIZADO, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Bold))
            if (semProva) Text(SEM_PROVA_DOS_AVISOS, style = MaterialTheme.typography.bodyLarge)
        }
        when {
            // Ligando ou com problema também dá para desligar: senão ele volta a responder junto com o celular.
            ligado || tentando -> {
                if (soUmContato && contato != null) Text(respondendoSo(contato), style = MaterialTheme.typography.bodyLarge)
                if (respondendo) Text(DEIXE_ABERTA, style = MaterialTheme.typography.bodyLarge)
                if (!ligado && !comProblema) Text(LIGANDO, style = MaterialTheme.typography.bodyLarge)
                if (!noComputador) Text(DESLIGUE_ANTES, style = MaterialTheme.typography.bodyLarge)
                OutlinedButton(onClick = desligar, modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp)) {
                    Text(BOTAO_DESLIGAR, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                }
            }
            noComputador -> {
                if (soUmContato) {
                    OutlinedTextField(
                        value = nome,
                        onValueChange = { nome = it },
                        label = { Text(CAMPO_DO_CONTATO) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(AJUDA_DO_CONTATO, style = MaterialTheme.typography.bodyMedium)
                }
                Button(
                    onClick = { ligar(nome) },
                    // Sem o nome não há a quem responder.
                    enabled = !soUmContato || nome.isNotBlank(),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp),
                ) {
                    Text(BOTAO_LIGAR, style = MaterialTheme.typography.titleMedium)
                }
            }
            else -> Text(FICA_NO_CELULAR, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun PassoDeNaoDormir(semDormir: Boolean, daVez: Boolean, pedir: () -> Unit) {
    CartaoDoPasso(
        numero = 3,
        titulo = PASSO_DORMIR,
        frase = if (semDormir) ACORDADO else "Se ele for desligado ou dormir, o robô não responde ninguém.",
        daVez = daVez,
        feito = semDormir,
        selo = if (semDormir) SELO_FEITO else null,
    ) {
        if (!semDormir) BotaoDeContorno(BOTAO_NAO_DORMIR, pedir)
    }
}

/** Vem desligado; a chave mostra o que o Windows diz que está valendo, não o último clique. */
@Composable
private fun CartaoDoInicio(estado: AoLigar, mudar: (Boolean) -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(Modifier.padding(22.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(ABRIR_COM_O_WINDOWS, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                if (estado == AoLigar.DESLIGADO_PELO_WINDOWS) {
                    Text(DESLIGADO_NO_GERENCIADOR, style = MaterialTheme.typography.bodyMedium)
                }
            }
            Switch(
                checked = estado == AoLigar.LIGADO,
                onCheckedChange = mudar,
                modifier = Modifier.testTag(CHAVE_ABRIR_COM_O_WINDOWS).semantics { contentDescription = ABRIR_COM_O_WINDOWS },
            )
        }
    }
}

@Composable
private fun AvisosDoRobo(avisos: List<String>, mesmoNome: Int, jaConferi: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                AVISOS_DO_ROBO,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                modifier = Modifier.semantics { heading() },
            )
            // Fica em cima e fora do limite dos outros: vale até o dono resolver ou dizer que já conferiu.
            if (mesmoNome > 0) {
                Text(fraseDoMesmoNome(mesmoNome), style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = jaConferi) { Text(JA_CONFERI) }
            }
            avisos.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

@Composable
private fun CartaoDoPasso(
    numero: Int,
    titulo: String,
    frase: String,
    daVez: Boolean,
    feito: Boolean,
    selo: String?,
    conteudo: @Composable ColumnScope.() -> Unit,
) {
    val cores = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = cores.surface,
        border = if (daVez) BorderStroke(2.dp, cores.primary) else BorderStroke(1.dp, cores.outlineVariant),
    ) {
        Row(Modifier.padding(22.dp)) {
            val fundo = when {
                feito -> cores.tertiaryContainer
                daVez -> cores.primary
                else -> cores.surfaceVariant
            }
            Box(Modifier.size(36.dp).clip(CircleShape).background(fundo), contentAlignment = Alignment.Center) {
                if (feito) {
                    Icon(Icons.Outlined.Check, contentDescription = null, tint = BarberColors.OkText)
                } else {
                    Text("$numero", style = MaterialTheme.typography.titleMedium, color = if (daVez) cores.onPrimary else cores.onSurfaceVariant)
                }
            }
            Spacer(Modifier.width(18.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            titulo,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(frase, style = MaterialTheme.typography.bodyMedium, color = cores.onSurfaceVariant)
                    }
                    selo?.let {
                        Spacer(Modifier.width(12.dp))
                        Selo(it, feito)
                    }
                }
                conteudo()
            }
        }
    }
}

@Composable
private fun Selo(texto: String, feito: Boolean) {
    val cores = MaterialTheme.colorScheme
    Surface(shape = CircleShape, color = if (feito) cores.tertiaryContainer else cores.surfaceVariant) {
        Text(
            texto,
            style = MaterialTheme.typography.labelLarge,
            color = if (feito) BarberColors.OkText else cores.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun Aparelho(
    icone: ImageVector,
    nome: String,
    efeito: String,
    escolhido: Boolean,
    modifier: Modifier,
    escolher: () -> Unit,
) {
    val cores = MaterialTheme.colorScheme
    val tinta = if (escolhido) cores.onPrimaryContainer else cores.onSurface
    Surface(
        modifier = modifier.fillMaxHeight(),
        shape = RoundedCornerShape(16.dp),
        color = if (escolhido) cores.primaryContainer else cores.surface,
        border = if (escolhido) BorderStroke(2.dp, cores.primary) else BorderStroke(1.dp, cores.outline),
    ) {
        Row(
            Modifier.selectable(selected = escolhido, role = Role.RadioButton, onClick = escolher).padding(18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icone, contentDescription = null, tint = tinta)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(nome, style = MaterialTheme.typography.titleMedium, color = tinta)
                Text(efeito, style = MaterialTheme.typography.bodySmall, color = cores.onSurfaceVariant)
            }
            RadioButton(selected = escolhido, onClick = null)
        }
    }
}

@Composable
private fun AvisoDosDois() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = BarberColors.WaitingCard,
        border = BorderStroke(1.dp, BarberColors.WaitingBorder),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = BarberColors.WaitingTitle)
            Spacer(Modifier.width(14.dp))
            Column {
                Text(
                    AVISO_DOS_DOIS,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                    color = BarberColors.WaitingTitle,
                )
                Text(
                    "Com os dois ligados, o cliente recebe resposta em dobro.",
                    style = MaterialTheme.typography.bodySmall,
                    color = BarberColors.WaitingHelp,
                )
            }
        }
    }
}

@Composable
private fun BotaoDeContorno(rotulo: String, clicar: () -> Unit) {
    OutlinedButton(onClick = clicar, modifier = Modifier.widthIn(min = 376.dp).heightIn(min = 50.dp)) {
        Text(rotulo, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
    }
}
