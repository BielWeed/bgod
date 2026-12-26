package com.barberflow.app.messaging

import com.barberflow.app.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * O que o manifesto precisa declarar para o aviso, o vigia e o modo "robô ligado" (spec B e C) e a regra de ouro da
 * spec: NENHUM código além do KeepAlive depende de o serviço existir. Lê os arquivos-fonte; roda em qualquer máquina.
 */
class ManifestContractTest {
    private val moduleDir: File = listOf(File("."), File("android-app")).first { File(it, "src/main/AndroidManifest.xml").isFile }
    private val manifest: String = File(moduleDir, "src/main/AndroidManifest.xml").readText()
    private val sources: List<File> = File(moduleDir, "src/main/java").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    @Test fun `manifest requests exactly the permissions the alert, the watchdog and the service need`() {
        for (permission in listOf(
            "android.permission.POST_NOTIFICATIONS",
            "android.permission.RECEIVE_BOOT_COMPLETED",
            "android.permission.FOREGROUND_SERVICE",
            "android.permission.FOREGROUND_SERVICE_SPECIAL_USE",
        )) {
            assertTrue("falta $permission", manifest.contains("""<uses-permission android:name="$permission"/>"""))
        }
        assertFalse("alarme exato não é necessário (setAndAllowWhileIdle)", manifest.contains("SCHEDULE_EXACT_ALARM"))
        assertFalse(manifest.contains("USE_EXACT_ALARM"))
    }

    @Test fun `manifest declares WAKE_LOCK for replies while the screen is off`() {
        assertTrue(
            "falta android.permission.WAKE_LOCK",
            manifest.contains("""<uses-permission android:name="android.permission.WAKE_LOCK"/>"""),
        )
    }

    @Test fun `RoboLigadoService is a private specialUse foreground service in the same process with the approved subtype`() {
        val service = Regex("""<service android:name="\.messaging\.RoboLigadoService"[^>]*>.*?</service>""", RegexOption.DOT_MATCHES_ALL)
            .find(manifest)?.value ?: error("RoboLigadoService não está no manifesto")
        assertTrue(service.contains("""android:exported="false""""))
        assertTrue(service.contains("""android:foregroundServiceType="specialUse""""))
        assertFalse("mesmo processo", service.contains("android:process"))
        assertTrue(
            service.contains(
                """<property android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE" android:value="Mantém o atendimento automático do WhatsApp Business da barbearia"/>""",
            ),
        )
    }

    @Test fun `watchdog receiver is private and listens only to boot, package replaced and clock change`() {
        val receiver = Regex("""<receiver android:name="\.messaging\.RobotWatchdogReceiver"[^>]*>.*?</receiver>""", RegexOption.DOT_MATCHES_ALL)
            .find(manifest)?.value ?: error("RobotWatchdogReceiver não está no manifesto")
        assertTrue(receiver.contains("""android:exported="false""""))
        assertTrue(receiver.contains("android.intent.action.BOOT_COMPLETED"))
        assertTrue(receiver.contains("android.intent.action.MY_PACKAGE_REPLACED"))
        assertTrue(receiver.contains("android.intent.action.TIME_SET"))
        assertFalse("o alarme é explícito, sem filtro", receiver.contains(RobotWatchdog.ACTION_TICK))
    }

    @Test fun `the build flag exists and defaults to on`() {
        val gradle = File(moduleDir, "build.gradle.kts").readText()
        assertFalse("decisão: distribuição via propriedade -Pdistribuicao, sem productFlavors", gradle.contains("productFlavors"))
        assertTrue(
            "bloco de distribuição por propriedade ausente",
            gradle.contains("""val distribuicao = providers.gradleProperty("distribuicao").orElse("apk").get()"""),
        )
        assertTrue(gradle.contains("""val playBuild = distribuicao == "play""""))
        assertTrue(gradle.contains("""targetSdk = if (playBuild) 36 else 35"""))

        val flagsBlock = Regex(
            """if \(playBuild\) \{([^{}]*KEEP_ALIVE_FGS[^{}]*)\} else \{([^{}]*KEEP_ALIVE_FGS[^{}]*)\}""",
            RegexOption.DOT_MATCHES_ALL,
        ).find(gradle) ?: error("bloco if (playBuild) { ... } else { ... } de BuildConfig não encontrado")
        val playBranch = flagsBlock.groupValues[1]
        val apkBranch = flagsBlock.groupValues[2]

        assertTrue(playBranch.contains("""buildConfigField("boolean", "KEEP_ALIVE_FGS", "false")"""))
        assertTrue(playBranch.contains("""buildConfigField("boolean", "PLAY_DISTRIBUTION", "true")"""))
        assertTrue(playBranch.contains("""buildConfigField("boolean", "SELF_UPDATE_ENABLED", "false")"""))
        assertTrue(playBranch.contains("""buildConfigField("boolean", "DIRECT_BATTERY_EXEMPTION", "false")"""))

        assertTrue(apkBranch.contains("""buildConfigField("boolean", "KEEP_ALIVE_FGS", "true")"""))
        assertTrue(apkBranch.contains("""buildConfigField("boolean", "PLAY_DISTRIBUTION", "false")"""))
        assertTrue(apkBranch.contains("""buildConfigField("boolean", "SELF_UPDATE_ENABLED", "true")"""))
        assertTrue(apkBranch.contains("""buildConfigField("boolean", "DIRECT_BATTERY_EXEMPTION", "true")"""))

        assertTrue(gradle.contains("""sourceSets.getByName("debug").manifest.srcFile("src/play/AndroidManifest.xml")"""))
        assertTrue(gradle.contains("""sourceSets.getByName("release").manifest.srcFile("src/play/AndroidManifest.xml")"""))
        assertFalse("src/debug/AndroidManifest.xml conflitaria com o overlay play", File(moduleDir, "src/debug/AndroidManifest.xml").exists())
        assertFalse("src/release/AndroidManifest.xml conflitaria com o overlay play", File(moduleDir, "src/release/AndroidManifest.xml").exists())
    }

    @Test fun `play manifest overlay removes every prohibited permission and component using exact main manifest names`() {
        val playManifestFile = File(moduleDir, "src/play/AndroidManifest.xml")
        assertTrue("falta android-app/src/play/AndroidManifest.xml", playManifestFile.isFile)

        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val mainDoc = factory.newDocumentBuilder().parse(File(moduleDir, "src/main/AndroidManifest.xml"))
        val playDoc = factory.newDocumentBuilder().parse(playManifestFile)

        fun elements(doc: Document, tag: String): List<Element> {
            val nodes = doc.getElementsByTagName(tag)
            return (0 until nodes.length).map { nodes.item(it) as Element }
        }
        fun Element.androidName(): String = getAttributeNS(ANDROID_NS, "name")
        fun Element.toolsNode(): String = getAttributeNS(TOOLS_NS, "node")

        val mainPermissions = elements(mainDoc, "uses-permission").map { it.androidName() }.toSet()
        val playRemovedPermissions = elements(playDoc, "uses-permission")
            .filter { it.toolsNode() == "remove" }
            .map { it.androidName() }
            .toSet()

        val expectedRemovedPermissions = setOf(
            "android.permission.INTERNET",
            "android.permission.REQUEST_INSTALL_PACKAGES",
            "android.permission.WRITE_SECURE_SETTINGS",
            "android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS",
            "android.permission.FOREGROUND_SERVICE",
            "android.permission.FOREGROUND_SERVICE_SPECIAL_USE",
        )
        for (permission in expectedRemovedPermissions) {
            assertTrue("permissão $permission não existe no manifesto principal", permission in mainPermissions)
            assertTrue(
                """src/play/AndroidManifest.xml deve remover $permission com tools:node="remove"""",
                permission in playRemovedPermissions,
            )
        }
        assertEquals("src/play/AndroidManifest.xml só deve remover as permissões proibidas", expectedRemovedPermissions, playRemovedPermissions)

        val mainServices = elements(mainDoc, "service").map { it.androidName() }.toSet()
        val playServiceElements = elements(playDoc, "service")
        for (element in playServiceElements) {
            assertEquals("application", (element.parentNode as? Element)?.tagName)
        }
        val playRemovedServices = playServiceElements
            .filter { it.toolsNode() == "remove" }
            .map { it.androidName() }
            .toSet()
        val expectedRemovedServices = setOf(".messaging.RoboLigadoService")
        for (service in expectedRemovedServices) {
            assertTrue("serviço $service não existe no manifesto principal", service in mainServices)
            assertTrue(
                """src/play/AndroidManifest.xml deve remover $service com tools:node="remove"""",
                service in playRemovedServices,
            )
        }
        assertEquals("src/play/AndroidManifest.xml só deve remover o serviço proibido", expectedRemovedServices, playRemovedServices)

        val mainReceivers = elements(mainDoc, "receiver").map { it.androidName() }.toSet()
        val playReceiverElements = elements(playDoc, "receiver")
        for (element in playReceiverElements) {
            assertEquals("application", (element.parentNode as? Element)?.tagName)
        }
        val playRemovedReceivers = playReceiverElements
            .filter { it.toolsNode() == "remove" }
            .map { it.androidName() }
            .toSet()
        val expectedRemovedReceivers = setOf(
            ".update.UpdateInstallReceiver",
            ".update.UpdateCheckReceiver",
        )
        for (receiver in expectedRemovedReceivers) {
            assertTrue("receiver $receiver não existe no manifesto principal", receiver in mainReceivers)
            assertTrue(
                """src/play/AndroidManifest.xml deve remover $receiver com tools:node="remove"""",
                receiver in playRemovedReceivers,
            )
        }
        assertEquals("src/play/AndroidManifest.xml só deve remover os receivers proibidos", expectedRemovedReceivers, playRemovedReceivers)

        val playText = playManifestFile.readText()
        for (essential in listOf(
            "POST_NOTIFICATIONS",
            "RECEIVE_BOOT_COMPLETED",
            "WAKE_LOCK",
            "MainActivity",
            "WhatsAppNotificationService",
            "ReturnToRobotReceiver",
            "RobotWatchdogReceiver",
        )) {
            assertFalse("src/play/AndroidManifest.xml não pode tocar em $essential", essential in playText)
        }
    }

    @Test fun `only the self-updater talks to the network, so the play build can drop INTERNET`() {
        // A versão Play tira a permissão INTERNET (src/play/AndroidManifest.xml). Qualquer rede fora do pacote
        // update/ (que fica desligado na Play) quebraria lá com SecurityException.
        val network = Regex("""\b(?:HttpURLConnection|HttpsURLConnection|URLConnection|java\.net\.URL|openConnection|okhttp3|WebView)\b|\bURL\(|\bSocket\(""")
        val offenders = sources
            .filterNot { it.invariantSeparatorsPath.contains("/com/barberflow/app/update/") }
            .filter { network.containsMatchIn(it.readText()) }
            .map { it.name }
        assertEquals("só o pacote update/ pode usar rede", emptyList<String>(), offenders)
    }

    @Test fun `compiled distribution flags are mutually consistent`() {
        val expectedApkFeatures = !BuildConfig.PLAY_DISTRIBUTION
        assertEquals(expectedApkFeatures, BuildConfig.KEEP_ALIVE_FGS)
        assertEquals(expectedApkFeatures, BuildConfig.SELF_UPDATE_ENABLED)
        assertEquals(expectedApkFeatures, BuildConfig.DIRECT_BATTERY_EXEMPTION)
    }

    @Test fun `only KeepAlive and the service itself know the foreground service exists`() {
        assertTrue(sources.size > 50)
        val allowed = setOf("KeepAlive.kt", "RoboLigadoService.kt")
        val offenders = sources
            .filter { file -> file.name !in allowed }
            .filter { file -> file.readText().let { "RoboLigadoService" in it || "startForegroundService" in it } }
            .map { it.name }
        assertEquals("nenhum outro código pode depender do serviço", emptyList<String>(), offenders)
    }

    private data class PlayTestRequirement(val pattern: String, val group: String = "comum")

    private data class DistributionFlagContract(
        val flags: Set<String>,
        val requiredPlayTests: Set<PlayTestRequirement>,
    )

    private data class PlayCiStep(val group: String?, val patterns: Set<String>, val isPlayBuild: Boolean)

    @Test fun `distribution build flags are only read in allowed files covered by the play ci job`() {
        val distributionFlags = listOf(
            "PLAY_DISTRIBUTION",
            "KEEP_ALIVE_FGS",
            "SELF_UPDATE_ENABLED",
            "DIRECT_BATTERY_EXEMPTION",
        )
        val expectedContracts = mapOf(
            "com/barberflow/app/AppStartup.kt" to DistributionFlagContract(
                flags = setOf("PLAY_DISTRIBUTION"),
                requiredPlayTests = setOf(
                    PlayTestRequirement(
                        "com.barberflow.app.AppStartupRecoveryTest.performRebindListener skips WRITE_SECURE_SETTINGS toggle in play distribution",
                    ),
                ),
            ),
            "com/barberflow/app/activation/ActivationPanel.kt" to DistributionFlagContract(
                flags = setOf("PLAY_DISTRIBUTION"),
                requiredPlayTests = setOf(PlayTestRequirement("com.barberflow.app.activation.*")),
            ),
            "com/barberflow/app/activation/ActivationRuntime.kt" to DistributionFlagContract(
                flags = setOf("PLAY_DISTRIBUTION"),
                requiredPlayTests = setOf(PlayTestRequirement("com.barberflow.app.activation.*")),
            ),
            "com/barberflow/app/instalacao/BateriaScreen.kt" to DistributionFlagContract(
                flags = setOf("DIRECT_BATTERY_EXEMPTION"),
                requiredPlayTests = setOf(PlayTestRequirement("com.barberflow.app.ui.BateriaScreenTest")),
            ),
            "com/barberflow/app/messaging/KeepAlive.kt" to DistributionFlagContract(
                flags = setOf("KEEP_ALIVE_FGS"),
                requiredPlayTests = setOf(PlayTestRequirement("com.barberflow.app.messaging.RobotWithoutKeepAliveTest")),
            ),
            // Apenas imprime o nome da distribuição ("play"/"apk") no dump() de diagnóstico; sem teste unitário próprio.
            "com/barberflow/app/messaging/WhatsAppNotificationService.kt" to DistributionFlagContract(
                flags = setOf("PLAY_DISTRIBUTION"),
                requiredPlayTests = emptySet(),
            ),
            "com/barberflow/app/screens/HojeScreen.kt" to DistributionFlagContract(
                flags = setOf("PLAY_DISTRIBUTION"),
                requiredPlayTests = setOf(
                    PlayTestRequirement("com.barberflow.app.activation.*"),
                    PlayTestRequirement("com.barberflow.app.ui.BotoesInteirosTest", group = "nativo"),
                ),
            ),
            "com/barberflow/app/update/UpdatePanel.kt" to DistributionFlagContract(
                flags = setOf("SELF_UPDATE_ENABLED"),
                requiredPlayTests = setOf(PlayTestRequirement("com.barberflow.app.activation.*")),
            ),
            "com/barberflow/app/update/UpdatePresentation.kt" to DistributionFlagContract(
                flags = setOf("PLAY_DISTRIBUTION"),
                requiredPlayTests = setOf(
                    PlayTestRequirement("com.barberflow.app.activation.*"),
                    PlayTestRequirement("com.barberflow.app.update.UpdatePresentationTest"),
                ),
            ),
            "com/barberflow/app/update/UpdateRuntime.kt" to DistributionFlagContract(
                flags = setOf("SELF_UPDATE_ENABLED"),
                requiredPlayTests = setOf(
                    PlayTestRequirement("com.barberflow.app.update.UpdateRuntimeTest.when SELF_UPDATE_ENABLED is false*"),
                ),
            ),
        )

        val javaRoot = File(moduleDir, "src/main/java")
        val actualFlagsByFile = buildMap<String, Set<String>> {
            for (file in sources) {
                val text = file.readText()
                val used = distributionFlags.filterTo(linkedSetOf()) { it in text }
                if (used.isNotEmpty()) {
                    put(file.relativeTo(javaRoot).invariantSeparatorsPath, used)
                }
            }
        }
        assertEquals(
            "arquivos que leem flags de distribuição mudaram; revise o contrato e o job play do ci.yml",
            expectedContracts.mapValues { it.value.flags },
            actualFlagsByFile,
        )

        val ciFile = File(moduleDir.canonicalFile.parentFile, ".github/workflows/ci.yml")
        assertTrue("falta .github/workflows/ci.yml em ${ciFile.path}", ciFile.isFile)
        val ciLines = ciFile.readLines()
        val playStart = ciLines.indexOfFirst { it == "  play:" }
        assertTrue("job play: não encontrado em .github/workflows/ci.yml", playStart >= 0)
        val nextJobHeader = Regex("""^  [A-Za-z0-9_-]+:\s*$""")
        val playEnd = ciLines.drop(playStart + 1).indexOfFirst { nextJobHeader.matches(it) }
            .let { if (it < 0) ciLines.size else playStart + 1 + it }
        val playLines = ciLines.subList(playStart + 1, playEnd)

        val stepStart = Regex("""^      - """)
        val groupLine = Regex("""^\s*TEST_GRUPO:\s*['"]?([A-Za-z0-9_-]+)['"]?\s*$""")
        val testArg = Regex("""--tests\s+(?:'([^']+)'|"([^"]+)"|(\S+))""")
        val playSteps = mutableListOf<PlayCiStep>()
        var i = 0
        while (i < playLines.size) {
            if (!stepStart.containsMatchIn(playLines[i])) {
                i++
                continue
            }
            val start = i++
            while (i < playLines.size && !stepStart.containsMatchIn(playLines[i])) {
                i++
            }
            val active = playLines.subList(start, i).filterNot { it.trimStart().startsWith("#") }
            val group = active.firstNotNullOfOrNull { groupLine.find(it)?.groupValues?.get(1) }
            val patterns = linkedSetOf<String>()
            for (line in active) {
                for (match in testArg.findAll(line)) {
                    patterns += match.groupValues[1].ifEmpty { match.groupValues[2].ifEmpty { match.groupValues[3] } }
                }
            }
            if (patterns.isNotEmpty()) {
                playSteps += PlayCiStep(group = group, patterns = patterns, isPlayBuild = active.any { "-Pdistribuicao=play" in it })
            }
        }
        assertTrue("nenhum step com --tests encontrado no job play: do ci.yml", playSteps.isNotEmpty())

        for ((filePath, contract) in expectedContracts) {
            for (req in contract.requiredPlayTests) {
                assertTrue(
                    "job play: do ci.yml não roda '${req.pattern}' com -Pdistribuicao=play e TEST_GRUPO=${req.group} (exigido por $filePath)",
                    playSteps.any { it.isPlayBuild && it.group == req.group && req.pattern in it.patterns },
                )
            }
        }
    }

    @Test fun `manifest asks to read contacts and never to write them`() {
        val principal = """<uses-permission android:name="android.permission.READ_CONTACTS"/>"""
        assertEquals("READ_CONTACTS declarada uma vez só", 1, Regex(Regex.escape(principal)).findAll(manifest).count())
        // Nenhuma outra permissão de contatos, em nenhum manifesto do módulo: escrever contato nunca é necessário.
        val manifestos = File(moduleDir, "src").walkTopDown().filter { it.name == "AndroidManifest.xml" }.toList()
        assertTrue(manifestos.size >= 2)
        val permissoesDeContatos = manifestos
            .flatMap { Regex("""android\.permission\.\w*CONTACTS\w*""").findAll(it.readText()).map { m -> m.value }.toList() }
            .toSet()
        assertEquals("só a leitura dos contatos", setOf("android.permission.READ_CONTACTS"), permissoesDeContatos)
        assertFalse(manifest.contains("WRITE_CONTACTS"))
        // A Play pede a permissão de contatos declarada: o overlay da Play não pode removê-la.
        val play = File(moduleDir, "src/play/AndroidManifest.xml").readText()
        assertFalse("a variante play NÃO remove READ_CONTACTS", play.contains("CONTACTS"))
    }

    @Test fun `MainActivity declares adjustResize so imePadding works on Android 8 to 10`() {
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val doc = factory.newDocumentBuilder().parse(File(moduleDir, "src/main/AndroidManifest.xml"))
        val activities = doc.getElementsByTagName("activity")
        val main = (0 until activities.length)
            .map { activities.item(it) as Element }
            .firstOrNull { it.getAttributeNS(ANDROID_NS, "name") == ".MainActivity" }
            ?: error("MainActivity não está no manifesto")
        assertEquals(
            "sem adjustResize no manifesto o Android 8-10 entrega WindowInsets.ime = 0 ao Compose",
            "adjustResize",
            main.getAttributeNS(ANDROID_NS, "windowSoftInputMode"),
        )
    }

    @Test fun `manifest disables cloud backup and device transfer via dataExtractionRules`() {
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val mainDoc = factory.newDocumentBuilder().parse(File(moduleDir, "src/main/AndroidManifest.xml"))
        val application = mainDoc.getElementsByTagName("application").item(0) as? Element
            ?: error("<application> não está no manifesto")
        assertEquals("false", application.getAttributeNS(ANDROID_NS, "allowBackup"))
        assertEquals("@xml/data_extraction_rules", application.getAttributeNS(ANDROID_NS, "dataExtractionRules"))
        val playApp = factory.newDocumentBuilder().parse(File(moduleDir, "src/play/AndroidManifest.xml"))
            .getElementsByTagName("application").item(0) as Element
        assertFalse("src/play/AndroidManifest.xml não deve sobrescrever dataExtractionRules", playApp.hasAttributeNS(ANDROID_NS, "dataExtractionRules"))
        assertFalse("src/play/AndroidManifest.xml não deve remover dataExtractionRules", "dataExtractionRules" in playApp.getAttributeNS(TOOLS_NS, "remove"))

        val rulesFile = File(moduleDir, "src/main/res/xml/data_extraction_rules.xml")
        assertTrue("falta android-app/src/main/res/xml/data_extraction_rules.xml", rulesFile.isFile)
        val rulesDoc = factory.newDocumentBuilder().parse(rulesFile)
        assertEquals("data-extraction-rules", rulesDoc.documentElement.tagName)

        fun childElements(parent: Element): List<Element> =
            (0 until parent.childNodes.length).map { parent.childNodes.item(it) }.filterIsInstance<Element>()

        val expectedExcluded = setOf("database", "sharedpref", "file", "root", "external")
        val topSections = childElements(rulesDoc.documentElement)
        for (sectionName in listOf("cloud-backup", "device-transfer")) {
            val matching = topSections.filter { it.tagName == sectionName }
            assertEquals("seção <$sectionName> deve aparecer uma vez", 1, matching.size)
            val entries = childElements(matching.single())
            assertTrue("seção <$sectionName> não deve conter <include>", entries.none { it.tagName == "include" })
            val excluded = entries
                .filter { it.tagName == "exclude" && it.getAttribute("path") == "." }
                .map { it.getAttribute("domain") }
                .toSet()
            assertEquals(
                "seção <$sectionName> deve excluir todos os domínios com path=\".\"",
                expectedExcluded,
                excluded,
            )
        }
    }

    @Test fun `manifest blocks cleartext traffic explicitly via networkSecurityConfig`() {
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val mainDoc = factory.newDocumentBuilder().parse(File(moduleDir, "src/main/AndroidManifest.xml"))
        val application = mainDoc.getElementsByTagName("application").item(0) as? Element
            ?: error("<application> não está no manifesto")
        assertEquals("@xml/network_security_config", application.getAttributeNS(ANDROID_NS, "networkSecurityConfig"))
        assertFalse(
            "AndroidManifest.xml não pode liberar cleartext via usesCleartextTraffic",
            application.getAttributeNS(ANDROID_NS, "usesCleartextTraffic").equals("true", ignoreCase = true),
        )
        val playApp = factory.newDocumentBuilder().parse(File(moduleDir, "src/play/AndroidManifest.xml"))
            .getElementsByTagName("application").item(0) as Element
        assertFalse("src/play/AndroidManifest.xml não deve sobrescrever networkSecurityConfig", playApp.hasAttributeNS(ANDROID_NS, "networkSecurityConfig"))
        assertFalse("src/play/AndroidManifest.xml não deve remover networkSecurityConfig", "networkSecurityConfig" in playApp.getAttributeNS(TOOLS_NS, "remove"))

        val configFile = File(moduleDir, "src/main/res/xml/network_security_config.xml")
        assertTrue("falta android-app/src/main/res/xml/network_security_config.xml", configFile.isFile)
        val configDoc = factory.newDocumentBuilder().parse(configFile)
        assertEquals("network-security-config", configDoc.documentElement.tagName)

        val baseConfigs = configDoc.getElementsByTagName("base-config")
        assertEquals("<base-config> deve aparecer uma vez", 1, baseConfigs.length)
        assertEquals(
            "false",
            (baseConfigs.item(0) as Element).getAttribute("cleartextTrafficPermitted"),
        )
        val domainConfigs = configDoc.getElementsByTagName("domain-config")
        for (i in 0 until domainConfigs.length) {
            val elem = domainConfigs.item(i) as Element
            assertFalse(
                "nenhum <domain-config> pode liberar tráfego em texto puro",
                elem.getAttribute("cleartextTrafficPermitted").equals("true", ignoreCase = true),
            )
        }
    }

    @Test fun `release signing guard catches aggregate assemble bundle and build tasks`() {
        val gradle = File(moduleDir, "build.gradle.kts").readText()
        assertTrue(
            "wantsReleaseBuild deve restringir o prefixo ao modulo do app",
            gradle.contains("""val targetsApp = pathPrefix.isEmpty() || pathPrefix == project.path.lowercase().removePrefix(":")"""),
        )
        assertTrue(
            "wantsReleaseBuild deve aplicar targetsApp as regras de release",
            gradle.contains("targetsApp && ("),
        )
        assertTrue(
            "wantsReleaseBuild deve cobrir assemble, bundle e build agregados",
            gradle.contains("""name in setOf("assemble", "bundle", "build")"""),
        )
        assertTrue(
            "wantsReleaseBuild deve continuar cobrindo assemble/bundle/package *release*",
            gradle.contains("""((name.startsWith("assemble") || name.startsWith("bundle") || name.startsWith("package")) && name.contains("release"))"""),
        )
        assertTrue(
            "guarda de assinatura de release deve continuar ativa",
            gradle.contains("if (wantsReleaseBuild && !hasReleaseSigning)"),
        )
    }

    companion object {
        private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
        private const val TOOLS_NS = "http://schemas.android.com/tools"
    }
}
