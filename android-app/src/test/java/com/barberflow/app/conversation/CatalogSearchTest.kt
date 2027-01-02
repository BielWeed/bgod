package com.barberflow.app.conversation

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Busca por nome de serviço e de barbeiro. Nomes inventados. */
class CatalogSearchTest {
    private fun services(text: String, vararg names: String) = searchCatalog(text, names.map { it to it }, SERVICE_EQUIVALENTS)
    private fun people(text: String, vararg names: String) = searchCatalog(text, names.map { it to it }, nicknames = true)
    private val shop = arrayOf("Corte", "Corte + Barba", "Barba", "Corte infantil", "Degradê", "Sobrancelha")

    private fun assertFound(expected: List<String>, straight: Boolean, match: CatalogMatch?) =
        assertEquals(CatalogMatch(expected, straight), match)

    @Test fun `a word shows everything related with the same name first`() {
        assertFound(listOf("Barba", "Corte + Barba"), false, services("barba", *shop))
        assertFound(listOf("Corte", "Corte + Barba", "Corte infantil"), false, services("corte", *shop))
        assertEquals(setOf("Corte", "Corte + Barba", "Corte infantil"), services("quero cortar o cabelo por favor", *shop)!!.ids.toSet())
        assertFound(listOf("Degradê"), false, services("fade", *shop))
    }

    @Test fun `only the literal name with nothing else related goes straight`() {
        assertFound(listOf("Sobrancelha"), true, services("SOBRANCELHA", *shop))
        assertFound(listOf("Sobrancelha"), true, services("quero a sobrancelha, por favor", *shop))
        assertFound(listOf("Corte + Barba"), true, services("corte e barba", *shop))
        assertFound(listOf("Degradê"), true, services("degrade", *shop))
        assertFound(listOf("Corte"), false, services("cabelo", "Corte"))
        assertFound(listOf("Corte degradê"), false, services("corte", "Corte degradê"))
        assertFound(listOf("Sobrancelha"), false, services("sombrancelha", *shop))
        assertFound(listOf("Dia do noivo"), true, services("dia do noivo", "Dia do noivo", "Barba"))
    }

    @Test fun `a combo written with com is found by both of its services`() {
        assertFound(listOf("Barba", "Corte com barba"), false, services("barba", "Corte com barba", "Barba"))
        assertFound(listOf("Corte com barba"), true, services("corte com barba", "Corte com barba", "Barba"))
    }

    @Test fun `two services with the same name are listed and never chosen`() {
        val match = searchCatalog("corte", listOf("a" to "Corte", "b" to "Corte"))
        assertFound(listOf("a", "b"), false, match)
    }

    @Test fun `without asks for what says without and never offers what has it`() {
        assertEquals(emptyList<String>(), services("corte sem barba", "Corte com barba", "Barba")!!.ids)
        assertFound(listOf("Progressiva sem formol"), true, services("progressiva sem formol", "Progressiva sem formol", "Progressiva"))
        assertFalse("Progressiva" in services("progressiva sem formol/amônia", "Progressiva sem formol", "Progressiva")!!.ids)
    }

    @Test fun `similar looking words that are something else do not match`() {
        for ((text, name) in listOf("cor" to "Corte", "cortesia" to "Corte", "cabelo" to "Sobrancelha", "bárbara" to "Barba")) {
            assertEquals("$text x $name", emptyList<String>(), services(text, name)?.ids.orEmpty())
        }
    }

    @Test fun `numbers yes support words and long texts are not a search`() {
        val notSearch = listOf(
            "1", "opção 2", "quero 2", "às 2", "15:30", "sim", "ok", "pode", "👍", "oi", "de", "com", "e", "quero", "por favor", "pé", "",
            "corte\nbarba", "corte barba sobrancelha pezinho luzes hidratacao",
            "vocês trabalham com corte de cabelo no domingo de manhã também?",
        )
        for (text in notSearch) assertNull("\"$text\"", services(text, *shop))
    }

    @Test fun `a barber is found by part of the name and gender is always asked`() {
        assertFound(listOf("Leo Martins"), false, people("leo", "Leo Martins", "Rafael"))
        assertFound(listOf("Leo Martins"), true, people("com o léo martins", "Leo Martins", "Rafael"))
        assertFound(listOf("Adriana"), false, people("adriano", "Adriana", "Leo"))
        assertFound(listOf("Zé"), true, people("ze", "Zé", "Leo"))
        assertNull(people("jo", "João", "Leo"))
        assertFalse(people("fernando", "Fernanda", "Leo")!!.straight)
        assertFound(listOf("Qualquer disponível"), false, people("qualquer um", "Leo", "Qualquer disponível"))
    }

    @Test fun `refusals are not a search and alternatives are listed`() {
        for (text in listOf("sobrancelha 👎", "corte ❌", "nem sobrancelha", "não quero barba", "nem corte nem barba", "menos barba")) assertNull(text, services(text, *shop))
        assertNull(people("nem rafael", "Leo Martins", "Rafael"))
        val either = services("corte ou barba", *shop)!!
        assertFalse(either.straight)
        assertTrue(either.toString(), either.ids.containsAll(listOf("Corte", "Barba", "Corte + Barba")))
    }

    @Test fun `questions and greetings ask before choosing`() {
        assertFound(listOf("Rafael"), false, people("rafael?", "Leo Martins", "Rafael"))
        assertFound(listOf("Rafael"), false, people("bom dia rafael", "Leo Martins", "Rafael"))
        assertFound(listOf("Sobrancelha"), false, services("vocês fazem sobrancelha?", *shop))
        for (text in listOf("quanto custa a sobrancelha", "qual o valor da sobrancelha", "vocês fazem sobrancelha", "quanto é a sobrancelha", "tem sobrancelha", "e a sobrancelha")) {
            assertFound(listOf("Sobrancelha"), false, services(text, *shop))
        }
        for (text in listOf("tem horário com o rafael", "rafael disponivel")) assertFound(listOf("Rafael"), false, people(text, "Leo Martins", "Rafael"))
        assertFound(listOf("Qualquer disponível"), true, people("qualquer disponível", "Rafael", "Qualquer disponível"))
        assertFound(listOf("Tem de tudo"), true, services("tem de tudo", "Tem de tudo", "Barba"))
        assertNull(people("tem horário disponível?", "Rafael", "Qualquer disponível"))
    }

    @Test fun `a nickname asks and never chooses`() {
        assertFound(listOf("Rafael"), false, people("rafa", "Leo Martins", "Rafael"))
        assertFound(listOf("Rafael", "Rafaela"), false, people("com o rafa", "Rafael", "Rafaela", "Leo"))
        assertFound(listOf("Fernando"), false, people("fer", "Fernando", "Leo"))
        assertEquals(emptyList<String>(), people("fael", "Rafael")!!.ids)
        assertEquals(emptyList<String>(), services("sobran", "Sobrancelha")!!.ids)
    }

    @Test fun `the exact name wins over a longer one`() {
        assertFound(listOf("Rafael"), true, people("rafael", "Rafael", "Rafaela"))
        assertFound(listOf("Rafaela"), true, people("rafaela", "Rafael", "Rafaela"))
    }

    @Test fun `two services without a combo show everything for each one`() {
        val names = (1..8).map { "Corte $it" } + "Barba"
        assertEquals(names.toSet(), services("cabelo e barba", *names.toTypedArray())!!.ids.toSet())
    }

    @Test fun `plain no is only no`() {
        for (text in listOf("não", "Não!", "nao.")) assertTrue(text, isPlainNo(text))
        for (text in listOf("não quero", "nem", "")) assertFalse(text, isPlainNo(text))
    }

    @Test fun `cancel and reschedule words come before the search`() {
        for (text in listOf("cancelar", "Cancelar", "quero remarcar", "reagendar meu horário", "desmarcar", "cancela", "remarca pra mim", "quero cancelar meu corte", "remarcar com o rafael")) assertTrue(text, isAppointmentCommand(text))
        for (text in listOf("corte", "não quero cancelar corte", "não cancela", "")) assertFalse(text, isAppointmentCommand(text))
    }

    @Test fun `the reason for not coming is not a refusal to cancel`() {
        for (text in listOf(
            "não vou poder ir, quero cancelar", "não vou poder ir quero cancelar", "Não vou conseguir ir amanhã, pode cancelar?", "nao vou poder ir, cancela pra mim",
            "quero cancelar porque não vou poder ir", "não posso ir hoje. Preciso desmarcar", "não vai dar pra eu ir, queria cancelar meu corte", "cancelar, não vou poder ir",
            "oi, tudo bem? Não vou mais poder ir amanhã às 15h, quero cancelar meu horário",
        )) assertTrue(text, isAppointmentCommand(text))
        for (text in listOf(
            "não vou poder ir, mas não cancela", "não vou poder ir, não quero cancelar", "não quero cancelar, vou ir", "não vou cancelar, vou ir", "não vou cancelar vou ir",
            "não vou cancelar eu vou ir", "não vou poder cancelar", "não pode cancelar", "não, cancelar não", "quero cancelar não", "não sei se vou poder ir, quero cancelar",
            "não precisa cancelar", "não vou poder ir", "nunca cancela", "nem precisa cancelar, vou ir", "não vou poder ir se cancelar o ônibus",
        )) assertFalse(text, isAppointmentCommand(text))
    }

    private fun asksToMove(text: String) = runBlocking {
        asksToMoveBooking(text) { services(it, "Corte", "Barba", "Sobrancelha", "Dia do noivo") }
    }

    @Test fun `the usual ways to ask for another time are understood`() {
        for (text in listOf(
            "quero mudar o horário do meu corte", "Quero mudar meu horário", "mudar o horário", "muda meu horário por favor", "posso trocar de horário?",
            "quero trocar meu corte", "trocar meu corte pra sexta", "trocar o meu corte de amanhã para sábado", "queria mudar minha barba para as 16h",
            "mudar meu corte pra outro dia", "trocar meu cabelo pra mais tarde", "trocar meu horário por outro", "mudar a data do corte", "alterar meu agendamento",
            "quero passar meu corte pra sexta", "passar o meu horário para 15:30", "passa minha barba pra semana que vem", "mudar meu corte com o rafael para sexta",
            "quero mudar para sexta", "adiar", "quero adiar meu corte", "preciso adiar o meu horário", "remarcar meu corte", "quero reagendar",
            "quero mudar o corte pra sexta", "mudar o corte de amanhã pra sábado", "mudar meu corte para 15/10", "mudar meu corte pras 16", "mudar os horários",
            "quero mudar só o horário do meu corte", "muda aí meu horário", "quero mudar nosso horário", "preciso remarcar meu corte pq não vou poder ir",
            "quero mudar meu horário porque não vou conseguir ir amanhã",
            "troque meu horário", "muda pra mim o horário", "quero mudar pro dia 20", "não vou conseguir ir amanhã, posso mudar meu horário?",
            "Bom dia, tudo bem? Queria remarcar meu horário de amanhã, surgiu um imprevisto", "quero remarcar meu corte de amanhã para sexta às 15:30",
        )) assertTrue(text, asksToMove(text))
    }

    @Test fun `a two letter word is not the beginning of a barber name`() {
        for (text in listOf("tá", "ta", "tá?", "tá bom", "Tá!")) {
            assertTrue(text, people(text, "Tatiana", "Leo").let { it == null || it.ids.isEmpty() })
        }
    }

    @Test fun `the reason for not coming is not a refusal to reschedule`() {
        for (text in listOf(
            "não vou poder ir preciso remarcar", "nao vou conseguir ir amanhã quero remarcar", "preciso remarcar porque não vou poder ir", "não posso ir hoje gostaria de reagendar",
            "não vai dar pra ir porque meu filho está doente preciso remarcar", "não vou conseguir ir remarca pra mim", "quero adiar não consigo ir sexta",
            "remarcar porque não vou poder ir", "não vai dar pra eu ir preciso remarcar", "não vai dar para eu ir quero remarcar", "não vou poder ir pode remarcar",
        )) assertTrue(text, asksToMove(text))
        for (text in listOf(
            "não quero remarcar", "não vou remarcar", "não vou poder remarcar", "não precisa remarcar", "não sei se quero remarcar", "não vou mais querer remarcar",
            "não acho que preciso remarcar", "não quero cancelar nem remarcar", "quero remarcar não", "não vou poder ir mas não precisa remarcar", "nunca consigo ir quero remarcar",
            "não vai ser preciso remarcar", "obrigado não vai mais ser preciso remarcar", "remarcar não dá", "remarcar não vai dar", "remarcar não posso", "remarcar eu não vou",
            "ainda não consigo te dizer se eu preciso remarcar", "não vou remarcar vou ir",
        )) assertFalse(text, asksToMove(text))
    }

    @Test fun `another service or another subject is not another time`() {
        for (text in listOf(
            "quero trocar o corte por barba", "trocar meu corte por barba", "mudar meu corte pra barba", "quero mudar o corte", "mudar meu corte pra um mais curto",
            "mudar meu nome", "trocar meu barbeiro", "trocar de barbeiro", "mudar para outro barbeiro", "quero uma troca",
            "me passa o horário", "me passa os horários pra sexta", "quero passar minha barba", "vou passar aí pra fazer meu corte sexta",
            "muda pra 2", "troca para o 3", "quero mudar pro dia do noivo", "o valor do corte muda dependendo do dia?", "mudar a cor do meu cabelo",
            "muda o horário de funcionamento no natal?", "quero trocar de barbeiro hoje, que hora ele tem?", "me passa o valor do meu corte pra sexta",
            "não quero mais mudar meu horário", "não quero remarcar meu corte", "mudar meu horário não",
            "não quero mudar meu horário", "nunca muda o horário", "quero cancelar meu corte", "corte", "oi", "",
        )) assertFalse(text, asksToMove(text))
    }
}
