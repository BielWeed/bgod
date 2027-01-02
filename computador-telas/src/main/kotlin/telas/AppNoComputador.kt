// A casca do computador: menu à esquerda e, à direita, as mesmas telas do celular. Faz o que o OperationalApp faz no
// celular para as telas ligadas: lê os dados, grava com aviso de resultado e guarda onde a pessoa está.
package telas

import android.content.Context
import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalPilhaDeVoltar
import androidx.activity.compose.PilhaDeVoltar
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import ativacao.AtivacaoNoComputador
import com.barberflow.app.CONVERSATIONS_RETRY_MIN_MS
import com.barberflow.app.LocalOperationalExecutionState
import com.barberflow.app.LocalStoreZoneLoaded
import com.barberflow.app.OperationalDataFlows
import com.barberflow.app.OperationalExecutionState
import com.barberflow.app.agenda.AGENDA_LOCALE
import com.barberflow.app.agenda.NovoAgendamentoScreen
import com.barberflow.app.agenda.RemarcarSheet
import com.barberflow.app.clientesconversas.LocalLigacaoComConfirmacao
import com.barberflow.app.clientesconversas.LocalTextoDoRoboDesligado
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.DEFAULT_STORE_ZONE
import com.barberflow.app.distinctSafeDatabaseFlow
import com.barberflow.app.isBackBlocked
import com.barberflow.app.novoAgendamentoBackTarget
import com.barberflow.app.safeDatabaseFlow
import com.barberflow.app.screens.AgendaScreen
import com.barberflow.app.screens.AppData
import com.barberflow.app.screens.BarbeariaScreen
import com.barberflow.app.screens.ClientesScreen
import com.barberflow.app.screens.HojeScreen
import com.barberflow.app.screens.ScreenHost
import com.barberflow.app.ui.FeedbackBanner
import com.barberflow.app.ui.FeedbackKind
import com.barberflow.app.ui.LocalFeedbackBottomReserve
import com.barberflow.app.ui.feedbackAutoDismissMs
import com.barberflow.app.ui.operationalExecute
import com.barberflow.app.ui.shell.AppNavigationState
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.InstallItem
import com.barberflow.app.ui.shell.LocalDestinoDoLigar
import com.barberflow.app.ui.shell.LocalTelaLarga
import com.barberflow.app.ui.shell.LocalTextoDoAparelho
import com.barberflow.app.ui.shell.MainTab
import com.barberflow.app.ui.theme.BarberColors
import com.barberflow.app.ui.theme.BarberTheme
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

internal const val DADOS_ILEGIVEIS = "Não deu para ler os dados deste computador."

/** Só os pedidos de toque que as telas escrevem; o resto da frase, inclusive nome de gente, fica como está. */
private val PEDIDO_DE_TOQUE = Regex("\\b([Tt])oque (?=(?:em|nele|nela|nessa|de novo)\\b)")

/** No computador quem as telas mandam "tocar" é mandado "clicar". */
internal fun paraClique(texto: String): String =
    PEDIDO_DE_TOQUE.replace(texto) { if (it.groupValues[1] == "T") "Clique " else "clique " }

/** Um valor só, para o [LocalTextoDoAparelho] não parecer outro a cada desenho. */
private val TEXTO_DO_COMPUTADOR: (String) -> String = ::textoDoComputador

private const val INTERVALO_DO_RELOGIO_MS = 60_000L

/** Largura em que as telas, feitas para o celular, ainda leem bem; a sobra da janela vira margem. */
private val LARGURA_DA_TELA = 760.dp

@Composable
internal fun AppNoComputador(
    db: AppDatabase,
    context: Context,
    pilha: PilhaDeVoltar,
    fluxos: OperationalDataFlows = remember(db) { OperationalDataFlows.from(db) },
    minimizada: Boolean = false,
    // Sem valor de fábrica: quem abre a janela entrega o MESMO estado que o X consulta, e o compilador cobra isso.
    estado: OperationalExecutionState,
    instalacao: ControleDaInstalacao = remember { InstalacaoDeExemplo() },
    // Nulo: a janela abre sem a tela de Ativação (testes que não tratam dela).
    ativacao: AtivacaoNoComputador? = null,
    // Nulo = sem o cartão de cópia e sem a cópia automática (os testes das outras telas).
    copias: CopiasNaJanela? = null,
) {
    // O seletor de data usa o idioma do programa, e o programa inteiro é em português.
    remember { Locale.setDefault(AGENDA_LOCALE) }
    CompositionLocalProvider(
        LocalContext provides context,
        LocalPilhaDeVoltar provides pilha,
        LocalTextoDoAparelho provides TEXTO_DO_COMPUTADOR,
    ) {
        // Com a janela aberta o relógio vai sendo anotado, mesmo sem ninguém na tela de Ativação.
        LaunchedEffect(ativacao) {
            while (ativacao != null) {
                ativacao.anotarRelogio()
                withContext(Dispatchers.Main.immediate) { delay(INTERVALO_DO_RELOGIO_MS) }
            }
        }
        CicloDaJanela(minimizada) {
            BarberTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Casca(db, fluxos, estado, instalacao, ativacao, copias)
                }
            }
        }
    }
}

@Composable
private fun Casca(
    db: AppDatabase,
    fluxos: OperationalDataFlows,
    estado: OperationalExecutionState,
    instalacao: ControleDaInstalacao,
    ativacao: AtivacaoNoComputador?,
    copias: CopiasNaJanela?,
) {
    var nav by rememberSaveable(stateSaver = AppNavigationState.Saver) { mutableStateOf(AppNavigationState()) }
    // O horário tocado na Hoje ou na Agenda: a folha de remarcar e cancelar fica por cima da tela.
    var horarioAberto by rememberSaveable { mutableStateOf<String?>(null) }
    // Gravações: o mesmo `operationalExecute` do celular (uma por vez, com o aviso do resultado), contadas em [estado].
    var aviso by remember { mutableStateOf("") }
    // Sair de onde se está leva o aviso junto, pelo menu, pelos botões ou pelo Esc (o `go` do celular).
    fun ir(destino: AppNavigationState) {
        nav = destino
        aviso = ""
    }
    // Como no celular: gravando um horário novo, nem o Esc nem o menu tiram a tela no meio.
    val voltar = nav.onBack()
    BackHandler(enabled = voltar != null) {
        if (!isBackBlocked(estado.busy, nav.destination)) voltar?.let { ir(it) }
    }

    var falhou by remember { mutableStateOf(false) }
    var tentativa by remember { mutableIntStateOf(0) }
    val aoFalhar = { falhou = true }
    val servicos by remember(fluxos, tentativa) { distinctSafeDatabaseFlow(fluxos.services, aoFalhar) }.collectAsState(null)
    val profissionais by remember(fluxos, tentativa) { distinctSafeDatabaseFlow(fluxos.professionals, aoFalhar) }.collectAsState(null)
    val clientes by remember(fluxos, tentativa) { distinctSafeDatabaseFlow(fluxos.clients, aoFalhar) }.collectAsState(null)
    val horarios by remember(fluxos, tentativa) { distinctSafeDatabaseFlow(fluxos.appointments, aoFalhar) }.collectAsState(null)
    val jornadas by remember(fluxos, tentativa) { distinctSafeDatabaseFlow(fluxos.workingHours, aoFalhar) }.collectAsState(null)
    val bloqueios by remember(fluxos, tentativa) { distinctSafeDatabaseFlow(fluxos.timeBlocks, aoFalhar) }.collectAsState(null)
    val vinculos by remember(fluxos, tentativa) { distinctSafeDatabaseFlow(fluxos.messagingBindings, aoFalhar) }.collectAsState(null)
    // Como no celular: o aviso de falha não zera no "Tentar de novo" (a lista guardada piscaria como se fosse a de agora); só
    // sai quando uma leitura nova responde. "Tentando…" fica pelo menos um instante, senão o botão pareceria morto.
    var conversasFalharam by remember { mutableStateOf(false) }
    var pedidos by remember { mutableIntStateOf(0) }
    var respondidos by remember { mutableIntStateOf(0) }
    var mostrados by remember { mutableIntStateOf(0) }
    fun tentandoConversas(): Boolean = minOf(respondidos, mostrados) < pedidos
    LaunchedEffect(pedidos) {
        val pedido = pedidos
        withContext(Dispatchers.Main.immediate) { delay(CONVERSATIONS_RETRY_MIN_MS) }
        mostrados = pedido
    }
    val conversas by remember(fluxos, tentativa) {
        val pedido = pedidos
        safeDatabaseFlow(
            create = { fluxos.conversations().distinctUntilChanged().onEach { conversasFalharam = false; respondidos = pedido } },
            onFailure = { conversasFalharam = true; respondidos = pedido },
        )
    }.collectAsState(null)
    // "Ainda não li os ajustes" é diferente de "não há ajustes": sem o fuso lido, o novo agendamento não descarta o dia escolhido.
    val ajustesLidos by remember(fluxos, tentativa) {
        distinctSafeDatabaseFlow(fluxos.settings, aoFalhar).map { AjustesLidos(it) }
    }.collectAsState(null)
    val ajustes = ajustesLidos?.ajustes

    var tipoDoAviso by remember { mutableStateOf(FeedbackKind.SUCCESS) }
    var avisoNumero by remember { mutableIntStateOf(0) }
    val ficha = remember { Any() }
    DisposableEffect(estado) {
        estado.attach(ficha) { mensagem, tipo ->
            aviso = mensagem
            tipoDoAviso = tipo
            avisoNumero++
        }
        onDispose { estado.detach(ficha) }
    }
    LaunchedEffect(aviso, avisoNumero) {
        val tempo = feedbackAutoDismissMs(tipoDoAviso)
        if (aviso.isNotEmpty() && tempo != null) {
            withContext(Dispatchers.Main.immediate) { delay(tempo) }
            aviso = ""
        }
    }
    val escopo = rememberCoroutineScope()
    val execute = remember(estado, escopo) {
        operationalExecute(
            scope = escopo,
            onBusyChange = estado::onBusyChange,
            onFeedback = { mensagem, tipo -> estado.deliverFeedback(ficha, mensagem, tipo) },
            inFlight = estado.inFlight,
        )
    }

    val host = ScreenHost(
        busy = estado.busy,
        execute = execute,
        navigate = { ir(nav.navigate(it)) },
        onOpenAppointment = { horarioAberto = it },
        openClientesComVoce = { ir(nav.openClientesComVoce()) },
    )
    val data = AppData(
        services = servicos.orEmpty(),
        professionals = profissionais.orEmpty(),
        clients = clientes.orEmpty(),
        appointments = horarios.orEmpty(),
        workingHours = jornadas.orEmpty(),
        timeBlocks = bloqueios.orEmpty(),
        messagingBindings = vinculos.orEmpty(),
        botSettings = ajustes,
        zone = runCatching { ZoneId.of(ajustes?.timezone ?: DEFAULT_STORE_ZONE.id) }.getOrDefault(DEFAULT_STORE_ZONE),
        servicesLoaded = servicos != null,
        professionalsLoaded = profissionais != null,
        clientsLoaded = clientes != null,
        appointmentsLoaded = horarios != null,
        workingHoursLoaded = jornadas != null,
        timeBlocksLoaded = bloqueios != null,
        messagingBindingsLoaded = vinculos != null,
        conversations = conversas.orEmpty(),
        conversationsLoaded = conversas != null,
        conversationsFailed = conversasFalharam,
        conversationsRetrying = tentandoConversas(),
    )

    val abas = rememberSaveableStateHolder()
    val reservaDoPe = remember { mutableStateOf(0.dp) }
    if (copias != null) {
        CopiaAutomatica(copias)
        // Dados restaurados: relê tudo e esquece o que cada aba guardava sobre os dados antigos.
        LaunchedEffect(copias.restauracoes) {
            if (copias.restauracoes == 0) return@LaunchedEffect
            horarioAberto = null
            MainTab.entries.forEach { abas.removeState(it.name) }
            tentativa++
        }
    }
    // Na versão de teste, em todas as telas: que é teste e para quem o robô responde.
    val faixa by remember(instalacao) { instalacao.faixa }.collectAsState(null)
    val desligado by remember(instalacao) { instalacao.cartaoDeDesligado }.collectAsState(null)
    Column(Modifier.fillMaxSize()) {
    faixa?.let { FaixaDeTeste(it) }
    desligado?.let { CartaoDeDesligado(it) }
        Row(Modifier.weight(1f).fillMaxWidth()) {
            MenuLateral(nav, comAtivacao = ativacao != null, onIr = { if (!isBackBlocked(estado.busy, nav.destination)) ir(nav.navigate(it)) })
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
                BoxWithConstraints(Modifier.widthIn(max = LARGURA_DA_TELA).fillMaxSize()) {
                    CompositionLocalProvider(
                        LocalConfiguration provides Configuration(maxWidth.value.toInt(), maxHeight.value.toInt()),
                        LocalTelaLarga provides true,
                        LocalDestinoDoLigar provides Destination.Instalacao,
                        LocalOperationalExecutionState provides estado,
                        LocalTextoDoRoboDesligado provides instalacao.textoDoRoboDesligado,
                        LocalLigacaoComConfirmacao provides ligacaoComConfirmacao(db, LocalContext.current),
                        LocalStoreZoneLoaded provides (ajustesLidos != null),
                        LocalFeedbackBottomReserve provides reservaDoPe,
                    ) {
                        val destino = nav.destination
                        when {
                            falhou -> Falha {
                                falhou = false
                                tentativa++
                            }
                            destino is Destination.Tab -> abas.SaveableStateProvider(destino.tab.name) {
                                when (destino.tab) {
                                    MainTab.HOJE -> HojeScreen(db, data, host)
                                    MainTab.CLIENTES -> ClientesScreen(
                                        db, data, host,
                                        abrirComVoce = nav.clientesComVoce,
                                        onComVoceAtendido = { nav = nav.consumeClientesComVoce() },
                                        onTentarDeNovo = {
                                            if (!tentandoConversas()) {
                                                pedidos++
                                                tentativa++
                                            }
                                        },
                                    )
                                    MainTab.AGENDA -> AgendaScreen(db, data, host)
                                    MainTab.BARBEARIA -> BarbeariaScreen(db, data, host, nav.barbeariaSection)
                                }
                            }
                            destino is Destination.NovoAgendamento -> NovoAgendamentoScreen(
                                db, data, host, destino,
                                onBack = {
                                    novoAgendamentoBackTarget(nav)?.let { alvo ->
                                        // Fechando sozinha depois de gravar, "Agendamento salvo." já chegou e não pode sumir.
                                        if (tipoDoAviso == FeedbackKind.SUCCESS && aviso == "Agendamento salvo.") {
                                            nav = alvo
                                        } else {
                                            ir(alvo)
                                        }
                                    }
                                },
                            )
                            ativacao != null && (destino as? Destination.InstalacaoItem)?.item == InstallItem.ATIVACAO ->
                                TelaAtivacao(ativacao, data.zone)
                            else -> TelaInstalacao(instalacao) {
                                if (copias != null) CartaoDaCopia(copias, estado.busy, execute)
                            }
                        }
                        // Sem leitura, a folha mostraria horários velhos por cima do aviso de falha.
                        if (!falhou) horarioAberto?.let { id ->
                            RemarcarSheet(
                                db = db,
                                data = data,
                                host = host,
                                appointmentId = id,
                                onDismiss = { horarioAberto = null },
                                appointmentsLoaded = data.appointmentsLoaded && data.servicesLoaded && data.professionalsLoaded &&
                                    data.clientsLoaded && data.workingHoursLoaded && data.timeBlocksLoaded,
                            )
                        }
                        if (estado.busy) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
                        if (aviso.isNotEmpty()) {
                            FeedbackBanner(
                                message = aviso,
                                kind = tipoDoAviso,
                                onDismiss = { aviso = "" },
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(start = 24.dp, end = 24.dp, bottom = 16.dp + reservaDoPe.value),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FaixaDeTeste(texto: String) {
    Surface(color = BarberColors.WaitingCard, modifier = Modifier.fillMaxWidth()) {
        Text(
            texto,
            Modifier.padding(horizontal = 24.dp, vertical = 10.dp),
            style = MaterialTheme.typography.titleMedium,
            color = BarberColors.WaitingTitle,
        )
    }
}

@Composable
private fun CartaoDeDesligado(texto: String) {
    val cores = MaterialTheme.colorScheme
    Surface(
        color = cores.errorContainer,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Text(
            texto,
            Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
            style = MaterialTheme.typography.titleMedium,
            color = cores.onErrorContainer,
        )
    }
}

private data class AjustesLidos(val ajustes: BotSettingsEntity?)

@Composable
private fun Falha(tentarDeNovo: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        Text(DADOS_ILEGIVEIS, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Button(onClick = tentarDeNovo) { Text("Tentar de novo") }
    }
}
