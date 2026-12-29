package com.barberflow.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Testes estaticos OS-independentes da Fatia 1 da 0.5.90 (`fix-0590-ci-kotlin-heap`):
 * - `gradle.properties` permanece em `-Xmx2g` e nao fixa `kotlin.daemon.jvmargs` localmente;
 * - no Kotlin Gradle Plugin 2.0.21, `kotlin.daemon.jvmargs` e lido como propriedade Gradle
 *   (`PropertiesBuildService`), portanto `-Dkotlin.daemon.jvmargs` seria ignorado silenciosamente;
 * - os jobs `android-tests`, `android-tests-nativos`, `android` e `play` configuram
 *   `kotlin.daemon.jvmargs` em `${GRADLE_USER_HOME:-$HOME/.gradle}/gradle.properties` apos
 *   `setup-gradle@v4` e antes de qualquer invocacao do Gradle, de forma idempotente e atomica;
 * - `android-tests` usa `-Xmx3g` (protege a fatia comum com `maxParallelForks = 2` nos 16 GB),
 *   enquanto `android-tests-nativos`, `android` e `play` usam `-Xmx4g`;
 * - o job `play` encerra o daemon de `plugins-ci.sh` com `./gradlew --stop` antes de subir o
 *   daemon `-Xmx4g` e mantem `./gradlew --stop` ao final do step combinado.
 */
class CiKotlinHeap0590Test {
    private val moduleDir: File =
        listOf(File("."), File("android-app")).first { File(it, "src/main/AndroidManifest.xml").isFile }
    private val repoRoot: File =
        moduleDir.canonicalFile.parentFile ?: error("Nao foi possivel resolver a raiz do repositorio")

    private fun readRepoFile(relativePath: String): String =
        File(repoRoot, relativePath).readText().replace("\r\n", "\n")

    private fun extractJob(ci: String, jobName: String): String {
        val lines = ci.lines()
        val start = lines.indexOfFirst { it == "  $jobName:" }
        assertTrue("job $jobName: nao encontrado em .github/workflows/ci.yml", start >= 0)
        val nextJobHeader = Regex("""^  [A-Za-z0-9_-]+:\s*$""")
        val end = lines.drop(start + 1).indexOfFirst { nextJobHeader.matches(it) }
            .let { if (it < 0) lines.size else start + 1 + it }
        return lines.subList(start + 1, end).joinToString("\n")
    }

    private fun splitSteps(jobBlock: String): List<String> {
        val lines = jobBlock.lines()
        val stepStart = Regex("""^      - """)
        val steps = mutableListOf<String>()
        var i = 0
        while (i < lines.size) {
            if (!stepStart.containsMatchIn(lines[i])) {
                i++
                continue
            }
            val start = i++
            while (i < lines.size && !stepStart.containsMatchIn(lines[i])) {
                i++
            }
            steps += lines.subList(start, i).joinToString("\n")
        }
        return steps
    }

    @Test
    fun `gradle properties stays at 2g without hardcoding kotlin daemon heap locally`() {
        val gradleProps = readRepoFile("gradle.properties")
        val activeLines = gradleProps.lines().map { it.trim() }.filterNot { it.isEmpty() || it.startsWith("#") }
        assertTrue(
            "gradle.properties deve permanecer em -Xmx2g para o ambiente local",
            activeLines.any { it == "org.gradle.jvmargs=-Xmx2g -Dfile.encoding=UTF-8" },
        )
        assertFalse(
            "gradle.properties local nao deve fixar kotlin.daemon.jvmargs (override apenas no CI)",
            activeLines.any { it.startsWith("kotlin.daemon.jvmargs=") },
        )
    }

    @Test
    fun `ci never passes ignored Dkotlin daemon jvmargs flag`() {
        val ci = readRepoFile(".github/workflows/ci.yml")
        val activeLines = ci.lines().filterNot { it.trimStart().startsWith("#") }
        assertFalse(
            "Kotlin 2.0.21 ignora -Dkotlin.daemon.jvmargs; use gradle.properties em GRADLE_USER_HOME",
            activeLines.any { it.contains("-Dkotlin.daemon.jvmargs") },
        )
    }

    @Test
    fun `ci jobs configure kotlin daemon heap in gradle user home before gradle steps`() {
        val ci = readRepoFile(".github/workflows/ci.yml")
        val expectedHeapByJob = mapOf(
            "android-tests" to "-Xmx3g",
            "android-tests-nativos" to "-Xmx4g",
            "android" to "-Xmx4g",
            "play" to "-Xmx4g",
        )
        val stepHeader = "- name: Configurar heap do daemon Kotlin no CI"
        val gradleInvocation = Regex("""(?:scripts/(?:plugins-ci|test|lint|build)\.sh|\./gradlew\b)""")

        for ((jobName, expectedXmx) in expectedHeapByJob) {
            val steps = splitSteps(extractJob(ci, jobName))
            val matchingIndices = steps.indices.filter { steps[it].contains(stepHeader) }
            assertEquals(
                "job $jobName deve ter exatamente um step de heap do daemon Kotlin",
                1,
                matchingIndices.size,
            )
            val heapIdx = matchingIndices.single()
            val setupGradleIdx = steps.indexOfFirst { it.contains("uses: gradle/actions/setup-gradle@v4") }
            assertTrue("job $jobName deve ter setup-gradle@v4 antes do step de heap", setupGradleIdx in 0 until heapIdx)

            val firstGradleStepIdx = steps.indexOfFirst { step ->
                step.lines()
                    .filterNot { line -> line.trimStart().let { it.startsWith("#") || it.startsWith("test ! -f ") || it.startsWith("chmod ") } }
                    .any { gradleInvocation.containsMatchIn(it) }
            }
            assertTrue(
                "job $jobName deve configurar o heap do daemon Kotlin antes de qualquer invocacao Gradle",
                firstGradleStepIdx > heapIdx,
            )

            val heapStep = steps[heapIdx]
            assertTrue(
                "job $jobName deve gravar em GRADLE_USER_HOME ou HOME/.gradle",
                heapStep.contains("GRADLE_HOME_DIR=\"\${GRADLE_USER_HOME:-\$HOME/.gradle}\"") &&
                    heapStep.contains("PROPS=\"\$GRADLE_HOME_DIR/gradle.properties\""),
            )
            assertTrue(
                "job $jobName deve configurar exatamente kotlin.daemon.jvmargs=$expectedXmx",
                heapStep.contains("printf 'kotlin.daemon.jvmargs=$expectedXmx\\n' >> \"\$TMP_PROPS\""),
            )
            assertEquals(
                "job $jobName deve definir apenas um valor de kotlin.daemon.jvmargs",
                1,
                Regex("""kotlin\.daemon\.jvmargs=-Xmx[0-9]+[mg]""").findAll(heapStep).count(),
            )
            assertTrue(
                "job $jobName deve remover definicoes anteriores de kotlin.daemon.jvmargs (idempotencia)",
                heapStep.contains("grep -v '^[[:space:]]*kotlin\\.daemon\\.jvmargs=' \"\$PROPS\" > \"\$TMP_PROPS\""),
            )
            assertTrue(
                "job $jobName deve preservar erro real de leitura do grep (so tolerar rc=1)",
                heapStep.contains("if [ \"\$rc\" -ne 1 ]; then exit \"\$rc\"; fi"),
            )
            assertTrue(
                "job $jobName deve garantir quebra de linha antes de anexar em gradle.properties existente",
                heapStep.contains("tail -c1 \"\$TMP_PROPS\" | wc -l"),
            )
            assertTrue(
                "job $jobName deve substituir gradle.properties atomicamente via mv e conferir o resultado",
                heapStep.contains("mv \"\$TMP_PROPS\" \"\$PROPS\"") &&
                    heapStep.contains("grep '^kotlin\\.daemon\\.jvmargs=' \"\$PROPS\""),
            )
            assertFalse(
                "job $jobName nao deve alterar gradle.properties do repositorio",
                Regex("""(?:>>?\s*|tee\s+(?:-[a-zA-Z]+\s+)*)["']?(?:\./)?gradle\.properties\b""").containsMatchIn(heapStep),
            )
        }
    }

    @Test
    fun `ci keeps single gradle daemon jvmargs policy across jobs`() {
        val ci = readRepoFile(".github/workflows/ci.yml")
        for (jobName in listOf("android-tests", "android-tests-nativos", "android")) {
            val activeLines = extractJob(ci, jobName).lines().filterNot { it.trimStart().startsWith("#") }
            assertFalse(
                "job $jobName nao deve sobrescrever org.gradle.jvmargs (mantem -Xmx2g de gradle.properties)",
                activeLines.any { it.contains("org.gradle.jvmargs") },
            )
        }

        val playSteps = splitSteps(extractJob(ci, "play"))
        val buildStep = playSteps.single { it.contains("- name: Play build, distribution tests and lint") }
        val stopBeforeIdx = buildStep.indexOf("./gradlew --stop")
        val gradle4gIdx = buildStep.indexOf("-Dorg.gradle.jvmargs=\"-Xmx4g -Dfile.encoding=UTF-8\"")
        val stopAfterIdx = buildStep.lastIndexOf("./gradlew --stop")

        assertTrue("job play deve manter TEST_GRUPO: comum no step combinado", buildStep.contains("TEST_GRUPO: comum"))
        assertTrue("job play deve manter -Pdistribuicao=play no step combinado", buildStep.contains("-Pdistribuicao=play"))
        assertTrue("job play deve manter -Dorg.gradle.jvmargs=\"-Xmx4g -Dfile.encoding=UTF-8\"", gradle4gIdx >= 0)
        assertTrue(
            "job play deve parar o daemon de plugins-ci.sh antes do build -Xmx4g",
            stopBeforeIdx in 0 until gradle4gIdx,
        )
        assertTrue(
            "job play deve parar o daemon -Xmx4g ao final do step combinado",
            stopAfterIdx > gradle4gIdx,
        )

        val nativeStep = playSteps.single { it.contains("- name: Play native UI distribution test") }
        assertTrue("step nativo do job play deve manter TEST_GRUPO: nativo", nativeStep.contains("TEST_GRUPO: nativo"))
        assertTrue("step nativo do job play deve manter -Pdistribuicao=play", nativeStep.contains("-Pdistribuicao=play"))
        assertTrue(
            "step nativo do job play deve rodar BotoesInteirosTest",
            nativeStep.contains("com.barberflow.app.ui.BotoesInteirosTest"),
        )
        assertFalse(
            "step nativo do job play nao deve subir daemon Gradle de 4g",
            nativeStep.contains("org.gradle.jvmargs"),
        )
    }
}
