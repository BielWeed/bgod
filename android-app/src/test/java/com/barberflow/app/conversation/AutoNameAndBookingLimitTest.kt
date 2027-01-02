package com.barberflow.app.conversation

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.data.*
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AutoNameAndBookingLimitTest {
    private lateinit var db: AppDatabase
    private val now = Instant.parse("2026-09-16T12:00:00Z").toEpochMilli()
    private var seq = 0
    private val limitRefusalReply =
        "Você já tem 2 horários marcados com a gente. Para marcar mais, fale direto com a barbearia.\n\n" +
            "2️⃣ *Consultar ou alterar agendamento*\n" +
            "3️⃣ *Falar com atendente*\n" +
            "0️⃣ Menu principal"
    private suspend fun send(chat: String, clientId: String, text: String, at: Long = now) =
        PersistentConversationCoordinator(db).process("auto-${seq++}", chat, clientId, text, at)

    @Before fun setup() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java).build()
        db.dao().saveSettings(BotSettingsEntity(paused = false))
        db.dao().saveService(ServiceEntity("cut", "Corte", 30, 1990))
        db.dao().saveProfessional(ProfessionalEntity("barber", "João"))
        // Segundo barbeiro, sem expediente: com um so o robo nao pergunta com quem agendar.
        db.dao().saveProfessional(ProfessionalEntity("barber2", "Pedro"))
        db.dao().saveWorkingHours(WorkingHoursEntity("wed", "barber", 3, 540, 1080))
        db.dao().saveClient(ClientEntity("wa-client", "Contato", "", source = "whatsapp", nameConfirmed = false))
        db.dao().saveClient(ClientEntity("manual-client", "Maria", "", source = null, nameConfirmed = true))
    }
    @After fun teardown() { db.close() }

    @Test fun `parseClientName rejects an affectionate way of calling the shop`() {
        for (text in listOf(
            "oi minha linda", "Oi, meu amor", "minha querida", "olá minha flor", "bom dia meu bem", "oi minha linda tudo bem", "meu anjo", "oi minha amiga", "meu querido", "oi meu amigo",
        )) assertNull("não é nome: '$text'", parseClientName(text))
        for (name in listOf("Linda", "Flor", "Linda Maria", "Flor Amorim", "Angela")) assertEquals(name, parseClientName(name))
        assertEquals("Linda", parseClientName("oi, meu nome é Linda"))
    }

    @Test fun `parseClientName trims collapses spaces capitalizes words and rejects invalid inputs`() {
        assertEquals("João Pedro", parseClientName("  joão   pedro  "))
        assertEquals("Ana Clara", parseClientName("ANA CLARA"))
        assertEquals("Jo", parseClientName("jo"))
        assertEquals("A" + "b".repeat(39), parseClientName("a" + "b".repeat(39)))

        assertNull(parseClientName(""))
        assertNull(parseClientName("   "))
        assertNull(parseClientName("a"))
        assertNull(parseClientName("123456"))
        assertNull(parseClientName("😀✂️"))
        assertNull(parseClientName("123 👍"))
        assertNull(parseClientName("a".repeat(41)))
        assertNull(parseClientName("João\nSilva"))
    }

    @Test fun `unconfirmed client is asked name rejects invalid and receives menu after valid name`() = runBlocking {
        val ask = send("wa-chat", "wa-client", "oi")
        assertEquals(Step.ASK_NAME, ask.session.step)
        assertFalse(ask.unrecognizedInput)
        assertTrue(ask.reply!!.contains("qual é o seu *nome*?"))

        val badDigits = send("wa-chat", "wa-client", "99999")
        assertEquals(Step.ASK_NAME, badDigits.session.step)
        assertTrue(badDigits.unrecognizedInput)
        assertFalse(db.dao().client("wa-client")!!.nameConfirmed)

        val badTooLong = send("wa-chat", "wa-client", "x".repeat(41))
        assertEquals(Step.ASK_NAME, badTooLong.session.step)
        assertTrue(badTooLong.unrecognizedInput)

        val ok = send("wa-chat", "wa-client", "  marcos   paulo ")
        assertEquals(Step.SERVICE, ok.session.step)
        assertFalse(ok.unrecognizedInput)
        assertTrue(ok.reply!!.contains("Prazer, *Marcos Paulo*!"))
        assertTrue(ok.reply.contains("1️⃣ *Agendar horário*"))
        val saved = db.dao().client("wa-client")!!
        assertEquals("Marcos Paulo", saved.name)
        assertTrue(saved.nameConfirmed)
    }

    @Test fun `manual client skips name prompt completely`() = runBlocking {
        val result = send("manual-chat", "manual-client", "oi")
        assertEquals(Step.SERVICE, result.session.step)
        assertFalse(result.reply!!.contains("qual é o seu *nome*?"))
        assertTrue(result.reply.contains("1️⃣ *Agendar horário*"))
    }

    @Test fun `whatsapp client can book two future slots reschedule them and book again after cancel`() = runBlocking {
        db.dao().saveClient(ClientEntity("wa-client", "Marcos", "", source = "whatsapp", nameConfirmed = true))
        suspend fun bookNext() = listOf("menu", "1", "1", "1", "1", "1", "1").map { send("wa-chat", "wa-client", it) }.last()

        val first = bookNext()
        assertEquals(Step.COMPLETE, first.session.step)
        val second = bookNext()
        assertEquals(Step.COMPLETE, second.session.step)
        assertEquals(2, db.dao().upcoming("wa-client", now).size)

        // 3º horário futuro é recusado logo ao escolher agendar no menu.
        send("wa-chat", "wa-client", "menu")
        val third = send("wa-chat", "wa-client", "1")
        assertEquals(Step.SERVICE, third.session.step)
        assertEquals("MAIN", db.menus().get("wa-chat")?.kind)
        assertEquals(limitRefusalReply, third.reply)
        assertFalse(third.reply!!.contains("Corte"))
        assertFalse(third.reply!!.contains("1️⃣ *Agendar horário*"))
        assertEquals(2, db.dao().upcoming("wa-client", now).size)

        // Remarcar um dos 2 horários continua permitido.
        val rescheduled = listOf("menu", "2", "1", "1", "1", "1", "1").map { send("wa-chat", "wa-client", it) }.last()
        assertEquals(Step.COMPLETE, rescheduled.session.step)
        assertEquals(2, db.dao().upcoming("wa-client", now).size)

        // Cancelar 1 libera vaga para marcar um novo horário.
        assertTrue(BookingStore(db).cancel(requireNotNull(first.bookingId)))
        assertEquals(1, db.dao().upcoming("wa-client", now).size)
        val afterCancel = bookNext()
        assertEquals(Step.COMPLETE, afterCancel.session.step)
        assertEquals(2, db.dao().upcoming("wa-client", now).size)
    }

    @Test fun `manual client has no future booking limit`() = runBlocking {
        suspend fun bookNext(chat: String, clientId: String) =
            listOf("menu", "1", "1", "1", "1", "1", "1").map { send(chat, clientId, it) }.last()

        assertEquals(Step.COMPLETE, bookNext("manual-chat", "manual-client").session.step)
        assertEquals(Step.COMPLETE, bookNext("manual-chat", "manual-client").session.step)

        send("manual-chat", "manual-client", "menu")
        val thirdServices = send("manual-chat", "manual-client", "1")
        assertEquals(Step.SERVICE, thirdServices.session.step)
        assertEquals("SERVICES", db.menus().get("manual-chat")?.kind)
        assertTrue(thirdServices.reply!!.contains("1️⃣ Corte"))
        assertFalse(thirdServices.reply.contains("Você já tem 2 horários"))
        assertEquals(Step.COMPLETE, listOf("1", "1", "1", "1", "1").map { send("manual-chat", "manual-client", it) }.last().session.step)
        assertEquals(3, db.dao().upcoming("manual-client", now).size)

        // Cliente criado pelo barbeiro com source explícito diferente de "whatsapp" também nunca é bloqueado.
        db.dao().saveClient(ClientEntity("app-client", "Pedro", "", source = "manual", nameConfirmed = true))
        val minute = 60_000L
        assertTrue(BookingStore(db).reserve(AppointmentEntity("app-1", "app-client", "barber", "cut", now + 180 * minute, now + 210 * minute, "CONFIRMED")))
        assertTrue(BookingStore(db).reserve(AppointmentEntity("app-2", "app-client", "barber", "cut", now + 240 * minute, now + 270 * minute, "CONFIRMED")))
        send("app-chat", "app-client", "oi")
        val appServices = send("app-chat", "app-client", "1")
        assertEquals(Step.SERVICE, appServices.session.step)
        assertEquals("SERVICES", db.menus().get("app-chat")?.kind)
        assertTrue(appServices.reply!!.contains("1️⃣ Corte"))
        assertFalse(appServices.reply.contains("Você já tem 2 horários"))
    }

    @Test fun `whatsapp client with two upcoming bookings is refused right away at menu 1 and agendar`() = runBlocking {
        val minute = 60_000L
        db.dao().saveClient(ClientEntity("wa-client", "Marcos", "", source = "whatsapp", nameConfirmed = true))
        assertTrue(BookingStore(db).reserve(AppointmentEntity("up-1", "wa-client", "barber", "cut", now + 60 * minute, now + 90 * minute, "CONFIRMED")))
        assertTrue(BookingStore(db).reserve(AppointmentEntity("up-2", "wa-client", "barber", "cut", now + 120 * minute, now + 150 * minute, "CONFIRMED")))

        val menu = send("wa-chat", "wa-client", "oi")
        assertEquals("MAIN", db.menus().get("wa-chat")?.kind)
        assertTrue(menu.reply!!.contains("1️⃣ *Agendar horário*"))

        val refused = send("wa-chat", "wa-client", "1")
        assertEquals(Step.SERVICE, refused.session.step)
        assertEquals("MAIN", db.menus().get("wa-chat")?.kind)
        assertEquals(limitRefusalReply, refused.reply)
        assertFalse(refused.reply!!.contains("Corte"))
        assertFalse(refused.reply!!.contains("1️⃣ *Agendar horário*"))
        assertFalse(refused.reply.contains("Qual serviço"))
        assertEquals(2, db.dao().upcoming("wa-client", now).size)

        send("wa-chat", "wa-client", "menu")
        val refusedByWord = send("wa-chat", "wa-client", "agendar")
        assertEquals(Step.SERVICE, refusedByWord.session.step)
        assertEquals("MAIN", db.menus().get("wa-chat")?.kind)
        assertEquals(limitRefusalReply, refusedByWord.reply)
        assertFalse(refusedByWord.reply!!.contains("Corte"))
        assertFalse(refusedByWord.reply!!.contains("1️⃣ *Agendar horário*"))
        assertEquals(2, db.dao().upcoming("wa-client", now).size)
    }

    @Test fun `whatsapp client at limit can open menu 2 cancel one booking and then option 1 shows services`() = runBlocking {
        val minute = 60_000L
        db.dao().saveClient(ClientEntity("wa-client", "Marcos", "", source = "whatsapp", nameConfirmed = true))
        assertTrue(BookingStore(db).reserve(AppointmentEntity("up-1", "wa-client", "barber", "cut", now + 60 * minute, now + 90 * minute, "CONFIRMED")))
        assertTrue(BookingStore(db).reserve(AppointmentEntity("up-2", "wa-client", "barber", "cut", now + 120 * minute, now + 150 * minute, "CONFIRMED")))

        send("wa-chat", "wa-client", "oi")
        val refused = send("wa-chat", "wa-client", "1")
        assertEquals(Step.SERVICE, refused.session.step)
        assertEquals("MAIN", db.menus().get("wa-chat")?.kind)
        assertEquals(limitRefusalReply, refused.reply)

        // Logo após a recusa, "2" abre os agendamentos direto (sem precisar mandar "oi" ou "menu").
        val bookings = send("wa-chat", "wa-client", "2")
        assertEquals("APPOINTMENTS", db.menus().get("wa-chat")?.kind)
        assertTrue(bookings.reply!!.contains("1️⃣ Corte com João"))
        assertTrue(send("wa-chat", "wa-client", "1").reply!!.contains("2️⃣ *Cancelar*"))
        assertEquals(Step.REVIEW, send("wa-chat", "wa-client", "2").session.step)
        val cancelled = send("wa-chat", "wa-client", "1")
        assertEquals(Step.COMPLETE, cancelled.session.step)
        assertEquals("CANCELLED", db.dao().appointment("up-1")!!.status)
        assertEquals(1, db.dao().upcoming("wa-client", now).size)

        // Depois de cancelar, "1" volta a mostrar a lista de serviços.
        send("wa-chat", "wa-client", "menu")
        val services = send("wa-chat", "wa-client", "1")
        assertEquals(Step.SERVICE, services.session.step)
        assertEquals("SERVICES", db.menus().get("wa-chat")?.kind)
        assertTrue(services.reply!!.contains("1️⃣ Corte"))
        assertFalse(services.reply.contains("Você já tem 2 horários"))
    }

    @Test fun `whatsapp client with two past confirmed bookings and zero upcoming can book normally`() = runBlocking {
        val minute = 60_000L
        db.dao().saveClient(ClientEntity("wa-client", "Marcos", "", source = "whatsapp", nameConfirmed = true))
        db.dao().insertAppointment(AppointmentEntity("past-1", "wa-client", "barber", "cut", now - 120 * minute, now - 90 * minute, "CONFIRMED"))
        db.dao().insertAppointment(AppointmentEntity("past-2", "wa-client", "barber", "cut", now - 60 * minute, now - 30 * minute, "CONFIRMED"))
        assertEquals(0, db.dao().upcoming("wa-client", now).size)

        send("wa-chat", "wa-client", "oi")
        val services = send("wa-chat", "wa-client", "1")
        assertEquals(Step.SERVICE, services.session.step)
        assertEquals("SERVICES", db.menus().get("wa-chat")?.kind)
        assertTrue(services.reply!!.contains("1️⃣ Corte"))
        assertFalse(services.reply.contains("Você já tem 2 horários"))

        val booked = listOf("1", "1", "1", "1", "1").map { send("wa-chat", "wa-client", it) }.last()
        assertEquals(Step.COMPLETE, booked.session.step)
        assertEquals(1, db.dao().upcoming("wa-client", now).size)
    }

    @Test fun `whatsapp client with one upcoming booking can still book and confirm still blocks if second arrives mid flow`() = runBlocking {
        val minute = 60_000L
        db.dao().saveClient(ClientEntity("wa-one", "Marcos", "", source = "whatsapp", nameConfirmed = true))
        assertTrue(BookingStore(db).reserve(AppointmentEntity("one-1", "wa-one", "barber", "cut", now + 240 * minute, now + 270 * minute, "CONFIRMED")))

        send("wa-one-chat", "wa-one", "oi")
        val services = send("wa-one-chat", "wa-one", "1")
        assertEquals(Step.SERVICE, services.session.step)
        assertEquals("SERVICES", db.menus().get("wa-one-chat")?.kind)
        assertTrue(services.reply!!.contains("1️⃣ Corte"))
        val booked = listOf("1", "1", "1", "1", "1").map { send("wa-one-chat", "wa-one", it) }.last()
        assertEquals(Step.COMPLETE, booked.session.step)
        assertEquals(2, db.dao().upcoming("wa-one", now).size)

        // Última linha de defesa em confirm(...): começa com 1 agendamento, entra um 2º antes de confirmar.
        db.dao().saveClient(ClientEntity("wa-race", "Lucas", "", source = "whatsapp", nameConfirmed = true))
        assertTrue(BookingStore(db).reserve(AppointmentEntity("race-1", "wa-race", "barber", "cut", now + 120 * minute, now + 150 * minute, "CONFIRMED")))
        val review = listOf("oi", "1", "1", "1", "1", "1").map { send("wa-race-chat", "wa-race", it) }.last()
        assertEquals(Step.REVIEW, review.session.step)

        assertTrue(BookingStore(db).reserve(AppointmentEntity("race-2", "wa-race", "barber", "cut", now + 180 * minute, now + 210 * minute, "CONFIRMED")))
        val blockedAtConfirm = send("wa-race-chat", "wa-race", "1")
        assertEquals(Step.SERVICE, blockedAtConfirm.session.step)
        val raceMenu = MenuSnapshot.read(db.menus().get("wa-race-chat"))
        assertEquals("MAIN", raceMenu?.kind)
        assertEquals(blockedAtConfirm.outboxId, raceMenu?.rebuiltOutboxId)
        assertEquals(limitRefusalReply, blockedAtConfirm.reply)
        assertFalse(blockedAtConfirm.reply!!.contains("1️⃣ *Agendar horário*"))
        assertEquals(2, db.dao().upcoming("wa-race", now).size)
    }

    @Test fun `after booking limit refusal options 2 3 1 menu and 0 work immediately from both entry points`() = runBlocking {
        val minute = 60_000L
        db.dao().saveClient(ClientEntity("wa-menu", "Marcos", "", source = "whatsapp", nameConfirmed = true))
        assertTrue(BookingStore(db).reserve(AppointmentEntity("m-1", "wa-menu", "barber", "cut", now + 60 * minute, now + 90 * minute, "CONFIRMED")))
        assertTrue(BookingStore(db).reserve(AppointmentEntity("m-2", "wa-menu", "barber", "cut", now + 120 * minute, now + 150 * minute, "CONFIRMED")))

        // Caminho do menu principal ("1"): recusa mantém MAIN com rebuiltOutboxId preenchido.
        send("wa-menu-chat", "wa-menu", "oi")
        val refused = send("wa-menu-chat", "wa-menu", "1")
        assertEquals(Step.SERVICE, refused.session.step)
        assertEquals("MAIN", MenuSnapshot.read(db.menus().get("wa-menu-chat"))?.kind)
        assertEquals(refused.outboxId, MenuSnapshot.read(db.menus().get("wa-menu-chat"))?.rebuiltOutboxId)
        assertEquals(limitRefusalReply, refused.reply)

        // "1" logo após a recusa recusa de novo sem abrir serviços nem criar 3º agendamento.
        val refusedAgain = send("wa-menu-chat", "wa-menu", "1")
        assertEquals(Step.SERVICE, refusedAgain.session.step)
        assertEquals("MAIN", MenuSnapshot.read(db.menus().get("wa-menu-chat"))?.kind)
        assertEquals(limitRefusalReply, refusedAgain.reply)
        assertFalse(refusedAgain.reply!!.contains("Corte"))
        assertEquals(2, db.dao().upcoming("wa-menu", now).size)

        // "2" abre diretamente a lista com os 2 agendamentos.
        val appts = send("wa-menu-chat", "wa-menu", "2")
        assertEquals("APPOINTMENTS", db.menus().get("wa-menu-chat")?.kind)
        assertTrue(appts.reply!!.contains("1️⃣ Corte com João"))
        assertTrue(appts.reply!!.contains("2️⃣ Corte com João"))

        // "menu" e "0" reabrem o menu principal completo (1, 2 e 3).
        send("wa-menu-chat", "wa-menu", "0")
        send("wa-menu-chat", "wa-menu", "1")
        val mainByWord = send("wa-menu-chat", "wa-menu", "menu")
        assertEquals(Step.SERVICE, mainByWord.session.step)
        assertTrue(mainByWord.reply!!.contains("1️⃣ *Agendar horário*"))
        assertTrue(mainByWord.reply!!.contains("2️⃣ *Consultar ou alterar agendamento*"))
        assertTrue(mainByWord.reply!!.contains("3️⃣ *Falar com atendente*"))

        send("wa-menu-chat", "wa-menu", "1")
        val mainByZero = send("wa-menu-chat", "wa-menu", "0")
        assertEquals(Step.SERVICE, mainByZero.session.step)
        assertTrue(mainByZero.reply!!.contains("1️⃣ *Agendar horário*"))
        assertTrue(mainByZero.reply!!.contains("2️⃣ *Consultar ou alterar agendamento*"))
        assertTrue(mainByZero.reply!!.contains("3️⃣ *Falar com atendente*"))

        // "3" transfere diretamente para atendimento humano.
        send("wa-menu-chat", "wa-menu", "1")
        val human = send("wa-menu-chat", "wa-menu", "3")
        assertEquals(Step.HUMAN, human.session.step)

        // Caminho de confirm() com corrida: opções 2 e 3 funcionam direto após a recusa.
        db.dao().saveClient(ClientEntity("wa-race-2", "Lucas", "", source = "whatsapp", nameConfirmed = true))
        assertTrue(BookingStore(db).reserve(AppointmentEntity("r2-1", "wa-race-2", "barber", "cut", now + 180 * minute, now + 210 * minute, "CONFIRMED")))
        listOf("oi", "1", "1", "1", "1", "1").forEach { send("wa-race-chat-2", "wa-race-2", it) }
        assertTrue(BookingStore(db).reserve(AppointmentEntity("r2-2", "wa-race-2", "barber", "cut", now + 240 * minute, now + 270 * minute, "CONFIRMED")))
        val blocked = send("wa-race-chat-2", "wa-race-2", "1")
        assertEquals(Step.SERVICE, blocked.session.step)
        assertEquals(limitRefusalReply, blocked.reply)
        val raceAppts = send("wa-race-chat-2", "wa-race-2", "2")
        assertEquals("APPOINTMENTS", db.menus().get("wa-race-chat-2")?.kind)
        assertTrue(raceAppts.reply!!.contains("1️⃣ Corte com João"))
        assertTrue(raceAppts.reply!!.contains("2️⃣ Corte com João"))

        db.dao().saveClient(ClientEntity("wa-race-3", "Paula", "", source = "whatsapp", nameConfirmed = true))
        assertTrue(BookingStore(db).reserve(AppointmentEntity("r3-1", "wa-race-3", "barber", "cut", now + 300 * minute, now + 330 * minute, "CONFIRMED")))
        listOf("oi", "1", "1", "1", "1", "1").forEach { send("wa-race-chat-3", "wa-race-3", it) }
        assertTrue(BookingStore(db).reserve(AppointmentEntity("r3-2", "wa-race-3", "barber", "cut", now + 360 * minute, now + 390 * minute, "CONFIRMED")))
        assertEquals(Step.SERVICE, send("wa-race-chat-3", "wa-race-3", "1").session.step)
        assertEquals(Step.HUMAN, send("wa-race-chat-3", "wa-race-3", "3").session.step)
    }

    @Test fun `saved greeting edit is ignored and never leaks provisional alias`() = runBlocking {
        db.templates().save(MessageTemplateEntity("greeting", "Fala, {{client}}!"))
        db.dao().saveClient(ClientEntity("alias-client", "Zé do Calote", "", source = "whatsapp", nameConfirmed = false))

        val provisionalReply = send("alias-chat", "alias-client", "oi").reply!!
        assertFalse("Apelido da agenda não pode ir para cliente provisório: $provisionalReply", provisionalReply.contains("Zé do Calote"))
        assertFalse("Texto editado antigo não pode aparecer: $provisionalReply", provisionalReply.contains("Fala,"))
        assertFalse("Placeholder não pode vazar: $provisionalReply", provisionalReply.contains("{{"))
        assertTrue(provisionalReply.contains(MessageTemplates.defaultBody("greeting")))
        assertTrue(provisionalReply.contains("qual é o seu *nome*?"))

        val confirmedReply = send("manual-chat", "manual-client", "oi").reply!!
        assertFalse("Texto editado em message_templates deve ser ignorado: $confirmedReply", confirmedReply.contains("Fala, Maria!"))
        assertTrue(confirmedReply.contains("*Olá, Maria!* Que bom ter você por aqui. ✂️"))
        assertFalse(confirmedReply.contains("{{"))
    }

    @Test fun `parseClientName rejects holiday wishes and keeps names that look like them`() {
        listOf(
            "Feliz ano novo!", "feliz ano novo 🎉", "FELIZ ANO NOVO", "Feliz Natal", "Feliz natal 🎄", "Boas festas!!", "boas entradas",
            "Próspero ano novo", "Bom ano novo", "Feliz Páscoa", "Feliz aniversário", "Feliz dia dos pais", "Carlos feliz ano novo",
            "Um feliz ano novo", "Ótimo ano novo", "Boa virada!", "Feliz novo ano", "Feliz virada",
            "Ótimas festas", "Bom Natal", "Um abençoado Natal",
        ).forEach { assertNull("voto de festa não é nome: '$it'", parseClientName(it)) }

        assertEquals("Feliz", parseClientName("Feliz"))
        assertEquals("Maria Feliz", parseClientName("Maria Feliz"))
        assertEquals("João Natal", parseClientName("João Natal"))
        assertEquals("Natália Boas", parseClientName("Natália Boas"))
        assertEquals("Ana Feliz Anacleto", parseClientName("Ana Feliz Anacleto"))
        assertEquals("Feliz Natalino", parseClientName("Feliz Natalino"))
    }

    @Test fun `parseClientName rejects what the customer wants instead of a name`() {
        listOf(
            "Corte", "Corte e barba", "corte social", "Barba", "Cabelo e barba", "Sobrancelha", "Degradê", "Pezinho", "Cortar o cabelo",
            "Fazer a barba", "Só corte", "Só a barba", "Só um corte", "Fazer um corte", "Um corte", "Horários disponíveis", "Eu quero cortar", "Pra cortar", "Tem horário hoje", "Tem vaga", "Vaga pra hoje",
            "Pode ser hoje", "Dá pra marcar", "Hoje", "Hoje à tarde", "Amanhã", "Amanhã de manhã", "Agora", "Sábado", "Sábado de manhã",
            "Terça-feira", "sexta feira", "Na terça", "No domingo", "Pra hoje", "De manhã", "À tarde", "Mais tarde", "Quanto custa",
            "Quanto é o corte", "Qual o valor", "Onde fica", "Que horas abre", "Aceita pix", "Sou cliente", "Eu já sou cliente", "Já corto aí",
            "Sou eu", "Fala mano", "Fala aí", "Salve", "Tudo certo", "Beleza", "Blz", "Oiii", "Kkkk", "Tá bom", "Vlw",
        ).forEach { assertNull("resposta que não é nome: '$it'", parseClientName(it)) }
    }

    @Test fun `parseClientName keeps real names that look like barbershop words`() {
        listOf(
            "João Barba", "Bárbara", "Barbosa", "Maria Beleza", "Pedro Corte Real", "Corte Real", "Nô Souza", "Ná Ozzetti", "Sô Zé", "Só Pedro", "Cortez", "Domingos", "Domingo Silva",
            "João Da Quinta", "Quinta", "Terça", "Salvador", "Salvina", "Bento", "Horácio", "Manhães", "Temer", "Temístocles", "Falabella",
            "Fala", "Pedro Sabino", "Eunice", "Euclides", "Jairo", "Jandira", "Dalva", "Dayane", "Noel", "Noah", "Natan", "Nadir", "Paraíso",
            "Quênia", "Quésia", "Umberto", "Umbelina", "Sofia", "Soraia", "Tales", "Tainá", "Kaká", "De Paula", "Da Silva", "Do Carmo", "Ondina", "Agostinho", "Pilar",
        ).forEach { assertEquals(it, parseClientName(it)) }
        assertEquals("Corte-real", parseClientName("Corte-Real"))
    }

    @Test fun `parseClientName accepts the curly apostrophe of the iPhone and the name after pode chamar de`() {
        assertEquals("D'ávila", parseClientName("D\u2019Ávila"))
        assertEquals("Joana Sant'ana", parseClientName("Joana Sant\u2019Ana"))
        assertEquals(parseClientName("D'Ávila"), parseClientName("D\u2018Ávila"))
        assertEquals(parseClientName("D'Ávila"), parseClientName("D\u00B4Ávila"))
        assertEquals(parseClientName("D'Ávila"), parseClientName("D`Ávila"))
        assertEquals("Bia", parseClientName("Pode chamar de Bia"))
        assertEquals("Maria", parseClientName("Eu chamo Maria"))
        assertEquals("Maria Clara", parseClientName("Chamo Maria Clara"))
        assertNull(parseClientName("Pode chamar de"))
        assertNull(parseClientName("Pode chamar de manhã"))
        assertNull(parseClientName("Eu chamo depois"))
        assertNull(parseClientName("Pode ser sexta"))
        assertNull(parseClientName("Sobrancelhas"))
    }

    @Test fun `parseClientName rejects more openings that are not a name`() {
        listOf(
            "Oie", "Oiee", "Oii", "Valores", "Preços", "Tabela de preços", "Segunda", "Quarta", "Sexta à tarde", "Agendamento", "Encaixe",
            "Posso marcar",
        ).forEach { assertNull("resposta que não é nome: '$it'", parseClientName(it)) }
        listOf("Oier", "Valoria", "Terça", "Quinta", "Sextílio", "Possidônio", "Segundo").forEach { assertEquals(it, parseClientName(it)) }
    }

    @Test fun `parseClientName rejects commands intents digits and more than four words while accepting real names`() {
        assertEquals("Carlos", parseClientName("Carlos"))
        assertEquals("Ana Paula", parseClientName("Ana Paula"))
        assertEquals("João Da Silva", parseClientName("João da Silva"))
        assertEquals("Simone", parseClientName("Simone"))
        assertEquals("Olavo", parseClientName("Olavo"))
        assertEquals("Naomi", parseClientName("Naomi"))

        listOf(
            "Quero marcar um corte",
            "menu",
            "Menu!",
            "agendar",
            "voltar",
            "sair",
            "cancelar",
            "marcar horario",
            "remarcar",
            "mudar meu horário",
            "trocar meu corte",
            "muda meu horário",
            "horário",
            "queria cortar",
            "gostaria de agendar",
            "preciso cortar",
            "oi",
            "Olá!",
            "opa tudo bem",
            "eai",
            "e aí",
            "Bom dia!",
            "Boa tarde",
            "Boa noite",
            "tudo bem?",
            "obrigado",
            "obrigada",
            "valeu",
            "sim",
            "não",
            "ok",
            "Carlos 2",
            "João Pedro da Silva Santos",
        ).forEach { rejected ->
            assertNull("Entrada não deve ser aceita como nome: '$rejected'", parseClientName(rejected))
        }
    }

    @Test fun `name prompt rejects commands and intents and accepts valid names`() = runBlocking {
        assertEquals(Step.ASK_NAME, send("wa-chat", "wa-client", "oi").session.step)

        val intent = send("wa-chat", "wa-client", "Quero marcar um corte")
        assertEquals(Step.ASK_NAME, intent.session.step)
        assertTrue(intent.unrecognizedInput)
        assertTrue(intent.reply!!.contains("nome", ignoreCase = true))
        assertFalse(db.dao().client("wa-client")!!.nameConfirmed)

        val cmd = send("wa-chat", "wa-client", "menu")
        assertEquals(Step.ASK_NAME, cmd.session.step)
        assertTrue(cmd.unrecognizedInput)
        assertTrue(cmd.reply!!.contains("nome", ignoreCase = true))
        assertFalse(db.dao().client("wa-client")!!.nameConfirmed)

        val accepted = send("wa-chat", "wa-client", "Carlos")
        assertEquals(Step.SERVICE, accepted.session.step)
        assertFalse(accepted.unrecognizedInput)
        assertEquals("Carlos", db.dao().client("wa-client")!!.name)
        assertTrue(db.dao().client("wa-client")!!.nameConfirmed)

        db.dao().saveClient(ClientEntity("wa-client-2", "Contato 2", "", source = "whatsapp", nameConfirmed = false))
        assertEquals(Step.ASK_NAME, send("wa-chat-2", "wa-client-2", "oi").session.step)
        val compound = send("wa-chat-2", "wa-client-2", "Ana Paula")
        assertEquals(Step.SERVICE, compound.session.step)
        assertFalse(compound.unrecognizedInput)
        assertEquals("Ana Paula", db.dao().client("wa-client-2")!!.name)
        assertTrue(db.dao().client("wa-client-2")!!.nameConfirmed)
    }

    @Test fun `ask name rejects all robot commands and hands off atendente with punctuation article or accent`() = runBlocking {
        listOf(
            "Atendente",
            "Atendente!",
            "Falar com atendente",
            "Falar com o atendente",
            "Reagendar",
            "Reiniciar",
            "Agendamentos",
            "Meus agendamentos",
            "Consultar",
            "Confirmar",
            "Início",
            "inicio",
        ).forEach { rejected ->
            assertNull("Comando do robô não deve ser aceito como nome: '$rejected'", parseClientName(rejected))
        }
        assertEquals("Reinaldo", parseClientName("Reinaldo"))
        assertEquals("Inácio", parseClientName("Inácio"))
        assertEquals("Fábio", parseClientName("Fábio"))

        listOf("Atendente!", "Atendente.", "Falar com atendente!", "Falar com o atendente", "atêndente").forEachIndexed { idx, phrase ->
            val clientId = "wa-human-$idx"
            val chat = "wa-chat-human-$idx"
            db.dao().saveClient(ClientEntity(clientId, "Contato $idx", "", source = "whatsapp", nameConfirmed = false))
            assertEquals(Step.ASK_NAME, send(chat, clientId, "oi").session.step)
            val handoff = send(chat, clientId, phrase)
            assertEquals("[$phrase] deve transferir para HUMAN", Step.HUMAN, handoff.session.step)
            val saved = db.dao().client(clientId)!!
            assertFalse("[$phrase] não pode confirmar o nome", saved.nameConfirmed)
            assertEquals("Contato $idx", saved.name)
        }

        listOf("Reagendar", "Reiniciar", "Agendamentos", "Meus agendamentos", "Consultar", "Confirmar", "Início").forEachIndexed { idx, command ->
            val clientId = "wa-cmd-$idx"
            val chat = "wa-chat-cmd-$idx"
            db.dao().saveClient(ClientEntity(clientId, "Contato cmd $idx", "", source = "whatsapp", nameConfirmed = false))
            assertEquals(Step.ASK_NAME, send(chat, clientId, "oi").session.step)
            val rejected = send(chat, clientId, command)
            assertEquals("[$command] deve permanecer em ASK_NAME", Step.ASK_NAME, rejected.session.step)
            assertTrue("[$command] deve contar como entrada não reconhecida", rejected.unrecognizedInput)
            assertFalse("[$command] não pode confirmar o nome", db.dao().client(clientId)!!.nameConfirmed)
        }
    }

    @Test fun `voltar with confirmed name and session in ask name shows main menu and moves to service`() = runBlocking {
        assertEquals(Step.ASK_NAME, send("wa-chat", "wa-client", "oi").session.step)
        db.dao().saveClient(ClientEntity("wa-client", "Marcos", "", source = "whatsapp", nameConfirmed = true))

        val back = send("wa-chat", "wa-client", "voltar")
        assertEquals(Step.SERVICE, back.session.step)
        assertEquals("SERVICE", db.dao().conversation("wa-chat")?.step)
        assertFalse(back.unrecognizedInput)
        assertEquals("MAIN", db.menus().get("wa-chat")?.kind)
        val reply = requireNotNull(back.reply)
        assertTrue(reply, reply.contains("1️⃣ *Agendar horário*"))
        assertFalse(reply, reply.contains("Voltamos uma etapa"))
    }

    @Test fun `parseClientName and extractFirstName normalize unicode spaces and reject new non-name phrases without blocking real names`() {
        assertEquals("João Silva", parseClientName("João\u00A0Silva"))
        assertEquals("João Pedro", parseClientName("\u00A0João\u202FPedro\u00A0"))
        assertEquals("João", extractFirstName("João\u00A0Silva"))
        assertEquals("Maria", extractFirstName("\u00A0Maria\u202FClara"))
        assertNull(parseClientName("\u00A0\u202F"))
        assertNull(extractFirstName("\u00A0\u202F"))
        assertNull(parseClientName("João Pedro\u00A0da Silva Santos"))

        listOf(
            "brigado",
            "Brigada!",
            "grato",
            "Grata",
            "suave",
            "aceitam pix",
            "Aceitam",
            "td bem",
            "td\u00A0bem",
            "td bom",
            "de boa",
            "de\u00A0boa",
            "boa chefe",
            "Boa\u00A0chefe",
            "boa amigo",
            "novo aqui",
            "Novo\u00A0aqui",
            "seguinte",
            "precisava",
            "precisava marcar",
            "vou cortar",
            "vim agendar",
            "vou marcar",
            "vim fazer a barba",
            "vou pro corte",
            "vim para o corte",
            "vim\u00A0cortar",
            "vou remarcar",
            "vim reagendar",
            "Sou novo aqui",
            "Meu nome é Brigado",
        ).forEach { rejected ->
            assertNull("Entrada não deve ser aceita como nome: '$rejected'", parseClientName(rejected))
        }

        // IBGE: "boa" (694 registros) e "tranquilo" (423 registros) seguem aceitos; nomes reais parecidos tambem.
        listOf(
            "Boa",
            "Tranquilo",
            "João Barba",
            "Lu",
            "Jô",
            "Boa Vista",
            "Novo",
            "Brigitte",
            "Brígida",
            "Graciele",
            "Sueli",
            "Segura",
            "Tadeu",
            "Aceituno",
            "De Paula",
            "Vou Corte Real",
        ).forEach { accepted ->
            assertEquals("Nome real deve ser aceito: '$accepted'", accepted, parseClientName(accepted))
        }
        assertEquals("D'ávila", parseClientName("D\u2019Ávila"))
    }

    @Test fun `parseClientName and extractFirstName handle invisible chars greeting plus intro abbreviations and new common phrases`() {
        // Invisíveis do WhatsApp.
        assertEquals("João", parseClientName("\u200EJoão"))
        assertEquals("João", parseClientName("João\u200F"))
        assertEquals("João", parseClientName("Jo\u200Bão"))
        assertEquals("João", parseClientName("\u200EMeu nome é João"))
        assertEquals("Lucas", parseClientName("😎\u200E Lucas"))
        assertNull(parseClientName("\u200B\u2060"))
        assertNull(parseClientName("Lu\uD83D\uDC68\u200D\uD83D\uDD27cas"))

        assertEquals("João", extractFirstName("\u200EJoão Silva"))
        assertEquals("Maria", extractFirstName("\u200BMaria"))
        assertEquals("João", extractFirstName("João\u200E"))
        assertNull(extractFirstName("\u200B\u2060\uFEFF"))
        assertNull(extractFirstName("wa:\u200B123"))
        assertNull(extractFirstName("9999\u200B"))

        // Saudação inicial seguida de frase introdutória.
        assertEquals("João", parseClientName("Oi, meu nome é João"))
        assertEquals("Maria", parseClientName("Olá, sou a Maria"))
        assertEquals("Pedro", parseClientName("Bom dia, me chamo Pedro"))
        assertEquals("Lucas Silva", parseClientName("Boa tarde! Meu nome é Lucas Silva"))
        assertEquals("Rafael", parseClientName("Boa noite, eu sou o Rafael"))
        assertEquals("Bruno", parseClientName("Opa, aqui é o Bruno"))
        assertEquals("Carlos", parseClientName("Eai, eu me chamo Carlos"))
        assertEquals("Zé", parseClientName("E aí, pode me chamar de Zé"))
        assertEquals("Pedro", parseClientName("Eae, meu nome é Pedro"))
        assertEquals("Carlos", parseClientName("Salve, sou Carlos"))
        assertEquals("Carlos", parseClientName("Oi! Sou Carlos"))
        assertEquals("Dr. Carlos", parseClientName("Oi, meu nome é Dr. Carlos"))

        listOf(
            "Oi",
            "Bom dia",
            "Opa tudo bem",
            "Oi, meu nome é",
            "Oi, sou o",
            "Oi, meu nome é quero cortar",
            "Bom dia, sou cliente",
            "Oi, é a primeira vez",
        ).forEach { rejected ->
            assertNull("Saudação sem nome válido deve ser recusada: '$rejected'", parseClientName(rejected))
        }

        // Abreviações e iniciais com ponto final no meio.
        assertEquals("Dr. Carlos", parseClientName("Dr. Carlos"))
        assertEquals("Dra. Ana", parseClientName("Dra. Ana"))
        assertEquals("Sr. João", parseClientName("Sr. João"))
        assertEquals("Sra. Maria", parseClientName("Sra. Maria"))
        assertEquals("Prof. Carlos", parseClientName("Prof. Carlos"))
        assertEquals("Carlos A. Silva", parseClientName("Carlos A. Silva"))
        assertEquals("J. Pedro", parseClientName("J. Pedro"))
        assertEquals("D. Maria", parseClientName("D. Maria"))
        assertEquals("Lucas R. S. Oliveira", parseClientName("Lucas R. S. Oliveira"))

        listOf(
            "Carlos. Silva",
            "Carlos.. Silva",
            "A.. Silva",
            "foo.bar",
            "1. Carlos",
            "Menu. Carlos",
            "Carlos -A. Silva",
            "A.",
            "a. b",
            "a. b. c",
            "A. O.",
            "dr. x",
            "sim. quero",
            "ok. obrigado",
        ).forEach { rejected ->
            assertNull("Pontuação arbitrária não deve ser aceita: '$rejected'", parseClientName(rejected))
        }

        // Novas frases e palavras comuns (IBGE = 0; tranquilo NÃO entra).
        listOf(
            "Só quero marcar",
            "Só queria saber",
            "Só gostaria",
            "Só preciso cortar",
            "Só precisava ver",
            "Só vou olhar",
            "Só vim cortar",
            "Só olhando",
            "Só vendo",
            "Só perguntando",
            "qualquer",
            "qualquer hora",
            "qualquer dia",
            "qualquer horário",
            "qualquer barbeiro",
            "qualquer um",
            "quais",
            "quais horários",
            "quais dias",
            "quais barbeiros",
            "eae",
            "Eae!",
            "flw",
            "obg",
            "obgd",
            "tchau",
            "desculpa",
            "desculpa a demora",
            "desculpe",
            "perdão",
            "combinado",
            "fechado",
            "fechado então",
            "fechou",
            "td certo",
            "por favor",
            "tanto faz",
            "outro dia",
            "semana que vem",
            "boa semana",
            "bom trabalho",
        ).forEach { rejected ->
            assertNull("Frase comum não deve ser aceita como nome: '$rejected'", parseClientName(rejected))
        }

        listOf("Só Pedro", "Só Zé", "Sô Zé", "Tranquilo", "Boa", "Quênia", "Quésia").forEach { accepted ->
            assertEquals("Nome real deve continuar aceito: '$accepted'", accepted, parseClientName(accepted))
        }
    }

    @Test fun `invisible characters in whatsapp replies advance menu without hitting human handoff`() = runBlocking {
        assertEquals(Step.ASK_NAME, send("wa-inv", "wa-client", "oi").session.step)
        val registered = send("wa-inv", "wa-client", "\u200EOi, meu nome é João")
        assertEquals(Step.SERVICE, registered.session.step)
        assertFalse(registered.unrecognizedInput)
        assertEquals("João", db.dao().client("wa-client")?.name)
        assertTrue(db.dao().client("wa-client")!!.nameConfirmed)

        val services = send("wa-inv", "wa-client", "1\u200E")
        assertEquals(Step.SERVICE, services.session.step)
        assertEquals("SERVICES", db.menus().get("wa-inv")?.kind)
        assertFalse(services.unrecognizedInput)

        val professionals = send("wa-inv", "wa-client", "\u200B1")
        assertEquals(Step.PROFESSIONAL, professionals.session.step)
        assertEquals("PROFESSIONALS", db.menus().get("wa-inv")?.kind)
        assertFalse(professionals.unrecognizedInput)

        val menuAgain = send("wa-inv", "wa-client", "\u061Cme\u200Bnu\u00A0")
        assertEquals(Step.SERVICE, menuAgain.session.step)
        assertEquals("MAIN", db.menus().get("wa-inv")?.kind)
        assertFalse(menuAgain.unrecognizedInput)

        val bySoftHyphen = send("wa-inv", "wa-client", "\u00A0a\u00ADtend\u034Fente\u180E\u2061")
        assertEquals(Step.HUMAN, bySoftHyphen.session.step)
        assertFalse(bySoftHyphen.unrecognizedInput)
    }
}
