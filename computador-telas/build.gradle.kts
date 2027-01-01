// As telas do aplicativo do celular numa janela do Windows. Como o :computador faz com o motor, este módulo NÃO tem cópia
// de tela: compila os mesmos arquivos de android-app/src/main/java. Aqui ficam só a casca do computador (src/main/kotlin/telas),
// o banco de exemplo (src/main/kotlin/prova) e as imitações mínimas do que só existe no Android (os demais diretórios).
import java.time.Duration

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

// Lista EXPLÍCITA das telas que vêm do app (o motor já vem pelo :computador). Arquivo que ganhar import de Android quebra a
// compilação deste módulo: é o aviso de que a parte de tela precisa ficar num arquivo separado.
val telasDoApp = listOf(
    "BackupValidation.kt",
    "LocalDataTransfer.kt",
    "RestoreCompletion.kt",
    "OnboardingProgress.kt",
    "OperationalDataFlows.kt",
    "OperationalExecutionStatePuro.kt",
    "ScheduleDraft.kt",
    "TeamSchedulePanel.kt",
    "VoltarDuranteGravacao.kt",
    "activation/TrialPresentation.kt",
    "agenda/AgendaComponents.kt",
    "agenda/EncaixePrefs.kt",
    "agenda/NovoAgendamentoScreen.kt",
    "agenda/RemarcarSheet.kt",
    "agenda/TrocarCliente.kt",
    "barbearia/BarbeariaPresentation.kt",
    "clientesconversas/AvisoDesfazer.kt",
    "clientesconversas/ClienteDetalheSheet.kt",
    "clientesconversas/ClienteEditarSheet.kt",
    "clientesconversas/ClienteLinha.kt",
    "clientesconversas/ClientesAcoes.kt",
    "clientesconversas/ClientesFiltros.kt",
    "clientesconversas/ClientesTela.kt",
    "clientesconversas/ClientesVazio.kt",
    "clientesconversas/ConfirmacaoPilula.kt",
    "clientesconversas/CorrigirConversaSheet.kt",
    "clientesconversas/RoboGeralCard.kt",
    "conversas/WaitingForBarber.kt",
    "data/BusinessZone.kt",
    "instalacao/FuncionamentoPresentation.kt",
    "instalacao/InstalacaoLogic.kt",
    "instalacao/RoboGuiaLogic.kt",
    "screens/AgendaScreen.kt",
    "screens/AppData.kt",
    "screens/BarbeariaScreen.kt",
    "screens/CatalogName.kt",
    "screens/ClientesScreen.kt",
    "screens/FormFields.kt",
    "screens/HojeScreen.kt",
    "screens/NovoAgendamentoFab.kt",
    "ui/AoLadoOuEmbaixo.kt",
    "ui/BooleanStateSaver.kt",
    "ui/DicaDaBusca.kt",
    "ui/Feedback.kt",
    "ui/LugarDaLinha.kt",
    "ui/VoltarDaFolha.kt",
    "ui/shell/AppNavigationState.kt",
    "ui/shell/AppShell.kt",
    "ui/shell/ScreenParts.kt",
    "ui/theme/BarberTheme.kt",
).map { "com/barberflow/app/$it" }

val fontesDoApp: java.io.File = rootProject.file("android-app/src/main/java")

sourceSets {
    main {
        kotlin {
            srcDir(fontesDoApp)
            // Só os arquivos do APP são filtrados; os deste módulo entram todos.
            exclude { !it.isDirectory && it.file.startsWith(fontesDoApp) && it.file.relativeTo(fontesDoApp).invariantSeparatorsPath !in telasDoApp }
        }
    }
}

// No celular o app é um módulo só, e as telas usam declarações `internal` do motor. Aqui o motor é outro módulo (:computador,
// sem Compose): o compilador precisa tratá-lo como "amigo" para enxergar essas declarações.
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    friendPaths.from(
        project(":computador").layout.buildDirectory.dir("classes/kotlin/main"),
        project(":computador").layout.buildDirectory.file("libs/computador.jar"),
    )
}

val composeVersao = "1.7.3"

dependencies {
    api(project(":computador"))
    implementation(compose.desktop.currentOs)
    implementation("org.jetbrains.compose.material3:material3:$composeVersao")
    implementation("org.jetbrains.compose.material:material-icons-extended:$composeVersao")
    implementation("org.jetbrains.androidx.lifecycle:lifecycle-runtime-compose:2.8.4")
    // Dispatchers.Main no computador (as telas usam Main.immediate).
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.9.0")
    // Cópia de segurança: a conexão própria para copiar o banco (o mesmo SQLite do :computador) e o JSON em fluxo.
    implementation("androidx.sqlite:sqlite-bundled:2.5.1")
    implementation("com.google.code.gson:gson:2.11.0")
    testImplementation(compose.desktop.uiTestJUnit4)
    testImplementation("junit:junit:4.13.2")
    testImplementation(kotlin("test-junit"))
}

compose.desktop {
    application {
        mainClass = "prova.AbrirProvaKt"
    }
}

tasks.withType<Test>().configureEach {
    maxHeapSize = "768m"
    // Teste de tela que trava não pode segurar a máquina: a suíte daqui leva segundos.
    timeout.set(Duration.ofMinutes(8))
    // Onde os testes de captura gravam as imagens (só quando pedido com -Pcapturas=<pasta>).
    providers.gradleProperty("capturas").orNull?.let { systemProperty("barberflow.capturas", it) }
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
