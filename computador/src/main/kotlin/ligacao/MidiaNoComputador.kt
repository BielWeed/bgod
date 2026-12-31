package ligacao

/** [podeSerDigitado]: um cliente pode escrever exatamente isto; o robô fica calado como na mídia, mas o dono é avisado. */
internal class FormatoDeMidia(val padrao: Regex, val podeSerDigitado: Boolean = false)

/**
 * O que o WhatsApp do WINDOWS escreve no aviso quando a mensagem não é texto. Ele não põe o emoji que o do celular põe,
 * então a regra comum (`isNonTextBody`, que continua valendo) não basta. O aviso tem de ser IGUAL ao padrão, inteiro.
 *
 * Só entra aqui o que foi medido no próprio aviso (30/12/2026, WhatsApp 2.2649.103, em português). Para completar: medir,
 * e acrescentar uma linha. Falta medir: GIF (a regra comum já cala "GIF"), localização, contato, enquete, ligação perdida,
 * mensagem apagada, foto ou vídeo com legenda, áudio de mais de uma hora e áudio enviado como arquivo.
 */
private const val EXTENSOES = "pdf|docx?|xlsx?|pptx?|txt|csv|rtf|odt|ods|odp|zip|rar|7z|jpe?g|png|gif|webp|heic|" +
    "mp3|m4a|ogg|opus|wav|aac|mp4|mov|avi|mkv|3gp|apk|xml|json|vcf"

/** O que um nome de arquivo não tem: com um destes é frase, endereço de site ou outra coisa. */
private const val FORA_DE_NOME = """\\/:*?"<>|\r\n"""

internal val MIDIA_DO_WINDOWS = listOf(
    // Foto sem legenda. Sai igual a quem digita "Foto": o aviso não tem imagem nem outro sinal.
    FormatoDeMidia(Regex("Foto"), podeSerDigitado = true),
    FormatoDeMidia(Regex("Figurinha"), podeSerDigitado = true),
    FormatoDeMidia(Regex("""Mensagem de voz \(\d{1,3}:\d{2}\)""")),
    FormatoDeMidia(Regex("""Vídeo \(\d{1,3}:\d{2}\)""")),
    // Documento: o aviso traz só o nome do arquivo. A mensagem inteira, numa linha, terminando em extensão conhecida e sem
    // espaço antes do ponto ("pode mandar em .pdf" é frase). "me manda o orçamento.pdf" também cai aqui: não há como
    // separar de um arquivo, e o erro fica do lado seguro (o robô cala e o dono é avisado).
    FormatoDeMidia(Regex("""[^$FORA_DE_NOME]{0,250}[^$FORA_DE_NOME\s]\.(?i:$EXTENSOES)"""), podeSerDigitado = true),
)

internal fun midiaDoWindows(texto: String): FormatoDeMidia? = MIDIA_DO_WINDOWS.firstOrNull { it.padrao.matches(texto) }
