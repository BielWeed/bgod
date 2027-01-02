// A forma deste programa: travado (o padrão), de teste (responde a um contato só) ou de venda (atende todos). É escolhida na
// montagem (computador-telas/build.gradle.kts, -PformaBarber) e o programa não tem argumento que a mude. A trava que não
// depende do Java é a da ponte, de compilação: a das formas travado e teste recusa o WhatsApp sem `--so`.
package principal

/** [marca] é o que vai escrito dentro do programa e o que o montar-instalador.ps1 confere. */
internal enum class Forma(val marca: String) { TRAVADO("travado"), TESTE("teste"), VENDA("venda") }

/** O que não for exatamente uma das formas é travado. */
internal fun formaDoTexto(texto: String?): Forma = Forma.entries.firstOrNull { it.marca == texto?.trim() } ?: Forma.TRAVADO

/** A marca que a montagem pôs dentro do programa. */
internal fun formaDoPrograma(): Forma = formaDoTexto(
    Forma::class.java.getResourceAsStream("/barberflow-forma.txt")?.use { String(it.readNBytes(64), Charsets.UTF_8) },
)

internal fun tituloDaJanela(forma: Forma): String =
    if (forma == Forma.TESTE) "Barber Flow (VERSÃO DE TESTE)" else "Barber Flow"
