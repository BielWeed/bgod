package ligacao

import com.barberflow.app.messaging.isNonTextBody
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Quem ESCREVE o nome de um tipo de mídia está falando, não mandando arquivo. */
class MidiaEscritaTest {
    private fun comoMidia(texto: String) =
        eventosDoLote(listOf(Aviso(1, 1, 10, "Ana", texto)), respondidoEm = 0).eventos.single().media

    /** O WhatsApp do Windows não põe emoji: só os formatos medidos no aviso, e por igualdade exata. */
    @Test fun `no computador so o formato medido e midia`() {
        listOf("Foto", "Mensagem de voz (0:01)", "Mensagem de voz (12:34)", "\uD83D\uDCF7 Foto")
            .forEach { assertTrue("\"$it\" não foi tomado por mídia", comoMidia(it)) }
        listOf(
            "foto", "FOTO", "Foto.", "Fotos", "Foto do corte", "quero mandar foto", "Mensagem de voz", "mensagem de voz (0:01)",
            "Mensagem de voz (0:1)", "Mensagem de voz (0:01) ok", "Vídeo", "Figurinha do corte", "Documento", "Localização", "Contato",
        ).forEach { assertFalse("\"$it\" foi tomado por mídia", comoMidia(it)) }
    }

    @Test fun `video e figurinha so no formato medido`() {
        listOf("Figurinha", "Vídeo (0:05)", "Vídeo (12:34)").forEach { assertTrue("\"$it\" não foi tomado por mídia", comoMidia(it)) }
        listOf("Vídeo (0:5)", "vídeo (0:05)", "Video (0:05)", "Vídeo (0:05) ok", "ver Vídeo (0:05)", "Figurinhas", "a Figurinha")
            .forEach { assertFalse("\"$it\" foi tomado por mídia", comoMidia(it)) }
    }

    /** Documento: o aviso traz só o nome do arquivo. */
    @Test fun `mensagem que e inteira um nome de arquivo e midia`() {
        listOf(
            "- [CTRL + E_ Enviar por E-Mail ou Salvar PDF_Excel].pdf", "orçamento.PDF", "Tabela de preços 2026.xlsx",
            "IMG-20261230-WA0001.jpg", "curriculo.docx", "app-release.apk", "audio.mp3", "fotos.zip", "contrato (1).pdf",
        ).forEach { assertTrue("\"$it\" não foi tomado por arquivo", comoMidia(it)) }
    }

    @Test fun `frase, site e e-mail continuam texto`() {
        listOf(
            "te mandei o orçamento.pdf ontem", "orçamento.pdf.", "pode mandar em .pdf", ".pdf", "pdf", "o que é um .pdf?",
            "www.barbearia.com", "joao.silva@gmail.com", "https://site.com/tabela.pdf", "site.com/tabela.pdf",
            "ele disse: segue.pdf", "Oi\nsegue.pdf", "R$ 35.00", "corte.degrade", "arquivo.exe", "são 10.30",
        ).forEach { assertFalse("\"$it\" foi tomado por arquivo", comoMidia(it)) }
    }

    /** ONDE A REGRA ERRA, de propósito para o lado seguro: o robô cala e o dono é avisado. */
    @Test fun `frase que termina em nome de arquivo e tomada por arquivo`() {
        assertTrue(comoMidia("me manda o orçamento.pdf"))
    }

    /** A regra do celular não muda: lá "Foto" sem a marca continua sendo texto. */
    @Test fun `a regra do celular continua igual`() {
        assertFalse(isNonTextBody("Foto", own = false))
        assertFalse(isNonTextBody("Mensagem de voz (0:01)", own = false))
    }

    @Test fun `palavra escrita pelo cliente nao vira midia`() {
        // Controle: a marca que o WhatsApp do celular põe continua reconhecida.
        assertTrue(isNonTextBody("\uD83D\uDCF7 Foto", own = false))
        listOf(
            "foto", "Foto", "FOTO.", "áudio", "Áudio", "audio", "vídeo", "video", "documento", "localização", "contato",
            "mensagem de voz", "ligação perdida", "Foto do corte que eu quero", "te mando um áudio",
        ).forEach { assertFalse("\"$it\" foi tomado por mídia", isNonTextBody(it, own = false)) }
    }
}
