// A forma deste programa: travado (o padrão), de teste (responde a um contato só) ou de venda (atende todos). É escolhida SÓ
// na montagem (computador-telas/build.gradle.kts, -PformaBarber); argumento, variável e propriedade não a mudam. A outra
// metade da trava está na ponte: só a de venda atende o WhatsApp sem `--so`.
package principal

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID

/** [marca] é o que vai escrito dentro do programa e o que o montar-instalador.ps1 confere. */
internal enum class Forma(val marca: String) { TRAVADO("travado"), TESTE("teste"), VENDA("venda") }

/** O que não for exatamente uma das formas é travado. */
internal fun formaDoTexto(texto: String?): Forma = Forma.entries.firstOrNull { it.marca == texto?.trim() } ?: Forma.TRAVADO

/** A marca que a montagem pôs dentro do programa. */
internal fun formaDoPrograma(): Forma = formaDoTexto(
    Forma::class.java.getResourceAsStream("/barberflow-forma.txt")?.use { String(it.readNBytes(64), Charsets.UTF_8) },
)

/**
 * O "deixar ligado" vale para esta forma, esta versão e esta instalação (a hora em que o instalador criou a ponte):
 * instalar de novo, atualizar ou trocar de forma exige clicar em Ligar outra vez. Sem saber a hora, nunca vale o de antes.
 */
internal fun marcaDaEscolha(forma: Forma, versao: String?, instaladaEm: Long?): String =
    "${forma.marca}|${versao.orEmpty()}|${instaladaEm ?: UUID.randomUUID()}"

/** Quando o arquivo foi criado neste computador; nulo quando não dá para saber. */
internal fun criadoEm(arquivo: File): Long? = runCatching {
    Files.readAttributes(arquivo.toPath(), BasicFileAttributes::class.java).creationTime().toMillis()
}.getOrNull()

internal fun tituloDaJanela(forma: Forma): String =
    if (forma == Forma.TESTE) "Barber Flow (VERSÃO DE TESTE)" else "Barber Flow"
