// Motor de conversa do Barber Flow numa JVM comum (Windows). Este módulo NÃO tem cópia da lógica: compila os mesmos
// arquivos de android-app/src/main/java. Só ficam aqui as poucas peças que no celular são do Android: abertura do banco,
// withTransaction, ajustes em arquivo e cofre do Windows (src/main/kotlin/plataforma) e as imitações mínimas de
// `android.content` e `android.util` (src/main/kotlin/android).
// Importados porque, neste arquivo, `java.` numa expressão é a extensão do plugin Java, não o pacote.
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("com.google.devtools.ksp")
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

// Lista EXPLÍCITA do que vem do app. Arquivo novo do motor entra aqui; arquivo que ganhar import de Android quebra a
// compilação deste módulo (é o aviso de que a parte pura precisa ficar num arquivo separado).
val motorDoApp = listOf(
    "activation/ActivationClock.kt",
    "activation/ActivationController.kt",
    "activation/ActivationStore.kt",
    "agenda/AgendaLogic.kt",
    "agenda/FreeSlots.kt",
    "barbearia/ClientPresentation.kt",
    "clientesconversas/ClientesModelo.kt",
    "clientesconversas/ClientesTextos.kt",
    "clientesconversas/ConversaEstado.kt",
    "contatos/ContatosLeitor.kt",
    "contatos/ContatosReconhecimento.kt",
    "contatos/NomeWhatsApp.kt",
    "contatos/ReconhecerNaPrimeiraMensagem.kt",
    "conversas/ConversasPresentation.kt",
    "conversation/CatalogSearch.kt",
    "conversation/ClearYes.kt",
    "conversation/ConversationEngine.kt",
    "conversation/ConversationMenu.kt",
    "conversation/ConversationReplyFormatter.kt",
    "conversation/ConversationStyles.kt",
    "conversation/HumanWaiting.kt",
    "conversation/MenuCopy.kt",
    "conversation/MessageTemplates.kt",
    "conversation/NameSimilarity.kt",
    "conversation/OutboxDispatcher.kt",
    "conversation/PersistentConversationCoordinator.kt",
    "conversation/SmallTalk.kt",
    "data/AppDatabase.kt",
    "data/ClientesDao.kt",
    "data/DataMaintenanceLock.kt",
    "data/MessageTemplateEntity.kt",
    "diagnostics/DiagnosticReport.kt",
    "domain/Models.kt",
    "licensing/LicenseVerifier.kt",
    "messaging/AjustesSemAndroid.kt",
    "messaging/AvisoAoDono.kt",
    "messaging/ConversationBindings.kt",
    "messaging/CorposSemTexto.kt",
    "messaging/CorteDeTexto.kt",
    "messaging/EntregaOperacional.kt",
    "messaging/Messaging.kt",
    "messaging/MessagingSettings.kt",
    "messaging/OperationalEventAge.kt",
    "messaging/OperationalEvents.kt",
    "messaging/OperationalMessageProcessor.kt",
    "messaging/ReplyPacing.kt",
    "messaging/RobotStatusPuro.kt",
    "messaging/RobotWatchState.kt",
    "messaging/RunCommittedTransaction.kt",
    "messaging/SecretBox.kt",
    "today/TodayPresentation.kt",
    "today/TodaySummary.kt",
).map { "com/barberflow/app/$it" }

val fontesDoApp: java.io.File = rootProject.file("android-app/src/main/java")

sourceSets {
    main {
        kotlin {
            srcDir(fontesDoApp)
            // Só os arquivos do APP são filtrados. Os deste módulo e o código que o Room gera (KSP) entram todos.
            exclude { !it.isDirectory && it.file.startsWith(fontesDoApp) && it.file.relativeTo(fontesDoApp).invariantSeparatorsPath !in motorDoApp }
        }
    }
    // Contrato que o teste daqui e o teste do app (Robolectric) rodam: os dois aparelhos têm de responder igual.
    test { kotlin.srcDir("src/contratoDeTeste/kotlin") }
}

// O robô de linha de comando (ligacao/Principal.kt, o de --permitir-whatsapp-real) é ferramenta de quem desenvolve: não vai
// no jar que entra no programa instalado. Rodar e testar continuam pela pasta de classes (build/classes/kotlin/main).
tasks.named<Jar>("jar") { exclude("ligacao/PrincipalKt*.class") }

ksp { arg("room.schemaLocation", layout.buildDirectory.dir("schemas").get().asFile.path) }

val room = "2.7.2"
val jna = "5.19.1"

dependencies {
    api("androidx.room:room-runtime:$room")
    ksp("androidx.room:room-compiler:$room")
    implementation("androidx.sqlite:sqlite-bundled:2.5.1")
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    // O mesmo org.json do Android (código do AOSP publicado no Maven Central), não o org.json:json, que difere em detalhes.
    implementation("com.vaadin.external.google:android-json:0.0.20131108.vaadin1")
    // Formato do código do aparelho: o mesmo que o gerador do dono lê.
    api(project(":licensing-core"))
    // DPAPI do Windows para cifrar os avisos ao dono (JNA oficial, Apache-2.0 ou LGPL-2.1+).
    implementation("net.java.dev.jna:jna:$jna")
    implementation("net.java.dev.jna:jna-platform:$jna")
    testImplementation("junit:junit:4.13.2")
    // Só nos testes: o gerador de códigos de verdade, com par de chaves que nasce no teste.
    testImplementation(project(":license-tool"))
}

// A ativação confere os códigos com a MESMA chave pública do aplicativo do celular. Sem ela, ou com a chave de teste
// aposentada, o programa não se monta: montado assim ele recusaria quem pagou (ou aceitaria a chave errada).
val chavesDoApp: java.io.File = rootProject.file("android-app/licensing-keys.json")
val conferirChavesDeVenda = tasks.register("conferirChavesDeVenda") {
    val arquivo = chavesDoApp
    doLast {
        val texto = if (arquivo.isFile) arquivo.readText().trimStart('\uFEFF').trim() else ""
        val chaves = runCatching { groovy.json.JsonSlurper().parseText(texto) as Map<*, *> }.getOrNull()
        val aposentada = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEuJt3+f74n0f6g6/dY6OolWEd+LF0AIbPNuGzNRW0KBilXpnnghviqCflMPxB76MgWqcaxXwseC4WZH/BuYtyjg=="
        val boas = !chaves.isNullOrEmpty() && chaves.all { (kid, valor) ->
            kid != "bf-teste-2026-09-a" && valor != aposentada && runCatching {
                KeyFactory.getInstance("EC").generatePublic(
                    X509EncodedKeySpec(Base64.getDecoder().decode(valor as String)),
                )
            }.isSuccess
        }
        if (!boas) throw GradleException("android-app/licensing-keys.json falta, está inválido ou tem a chave de teste aposentada.")
    }
}
tasks.processResources {
    dependsOn(conferirChavesDeVenda)
    from(chavesDoApp)
}

tasks.withType<Test>().configureEach {
    systemProperty("barberflow.chavesDoApp", rootProject.file("android-app/licensing-keys.json").path)
    // As ligações com o Windows de verdade gravam no registro do usuário: só na máquina descartável do CI.
    if (!providers.gradleProperty("windowsDeVerdade").isPresent) exclude("**/WindowsDeVerdadeTest*")
    // O teste de paridade de esquema compara com o esquema exportado pelo app.
    systemProperty("barberflow.esquemaDoApp", rootProject.file("android-app/schemas").path)
    systemProperty("barberflow.esquemaDoComputador", layout.buildDirectory.dir("schemas").get().asFile.path)
    // Os testes da ligação iniciam outros programas java (a ponte de mentira e o próprio robô).
    doFirst { systemProperty("barberflow.classpath", classpath.asPath) }
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showStandardStreams = true
    }
}
