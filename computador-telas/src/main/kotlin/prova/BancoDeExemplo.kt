// Banco de exemplo INVENTADO (nomes dos desenhos) para a prova das telas. Nenhum dado de cliente de verdade entra aqui.
package prova

import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.AppointmentEntity
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ConversationSessionEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.data.WorkingHoursEntity
import java.security.MessageDigest
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

// Os códigos que o app grava em `clients.source` (contatos/NomeWhatsApp.kt, privados lá).
private const val ORIGEM_CONTATOS = "contatos"
private const val ORIGEM_ROBO = "whatsapp"

/** Preenche um banco VAZIO, com os horários no dia de [agora]. Recusa um banco que já tenha cadastro. */
suspend fun semearBancoDeExemplo(db: AppDatabase, agora: ZonedDateTime) {
    val dao = db.dao()
    check(dao.hasAnyBusinessData() == 0) { "o banco de exemplo só entra num banco vazio" }
    val agoraMs = agora.toInstant().toEpochMilli()

    dao.saveSettings(BotSettingsEntity(paused = true, timezone = agora.zone.id))
    val corte = ServiceEntity("corte", "Corte", 30, 4_500)
    val barba = ServiceEntity("barba", "Barba", 30, 3_500)
    val corteEBarba = ServiceEntity("corte-barba", "Corte e barba", 60, 7_000)
    listOf(corte, barba, corteEBarba).forEach { dao.saveService(it) }
    val leo = ProfessionalEntity("leo", "Léo")
    val rafa = ProfessionalEntity("rafa", "Rafa")
    listOf(leo, rafa).forEach { profissional ->
        dao.saveProfessional(profissional)
        (1..6).forEach { dia -> dao.saveWorkingHours(WorkingHoursEntity("${profissional.id}-$dia", profissional.id, dia, 8 * 60, 19 * 60)) }
    }

    var marcados = 0
    suspend fun horario(cliente: String, servico: ServiceEntity, profissional: ProfessionalEntity, inicio: ZonedDateTime) {
        val comeco = inicio.toInstant().toEpochMilli()
        dao.insertAppointment(
            AppointmentEntity(
                "exemplo-${marcados++}", cliente, profissional.id, servico.id, comeco,
                comeco + servico.durationMinutes * 60_000L, "CONFIRMED", servico.priceCents,
            ),
        )
    }
    fun hoje(hora: Int, minuto: Int) = agora.with(LocalTime.of(hora, minuto)).truncatedTo(ChronoUnit.MINUTES)
    suspend fun cliente(id: String, nome: String, telefone: String = "", origem: String? = null) =
        dao.saveClient(ClientEntity(id, nome, telefone, origem))

    // Os de hoje: 8 atendimentos, R$ 425, dois antes das 09:40.
    listOf("diego" to "Diego Martins", "lucas" to "Lucas Moreira", "marcos" to "Marcos Vieira", "felipe" to "Felipe Nogueira",
        "igor" to "Igor Santana", "otavio" to "Otávio Reis", "wesley" to "Wesley Prado")
        .forEachIndexed { i, (id, nome) -> cliente(id, nome, "(11) 90000-00%02d".format(i + 1)) }
    cliente("andre", "André Souza", origem = ORIGEM_CONTATOS)
    cliente("bruno", "Bruno Lima", origem = ORIGEM_ROBO)
    cliente("caio", "Caio Barros", origem = ORIGEM_ROBO)
    cliente("renato", "Renato Dias")
    cliente("rodrigo", "Rodrigo Alves")

    horario("lucas", corteEBarba, rafa, hoje(8, 0))
    horario("diego", corte, leo, hoje(8, 30))
    horario("marcos", corteEBarba, leo, hoje(10, 0))
    horario("felipe", corte, rafa, hoje(11, 0))
    horario("caio", barba, leo, hoje(13, 30))
    horario("igor", corte, leo, hoje(14, 30))
    horario("otavio", corteEBarba, rafa, hoje(16, 0))
    horario("wesley", corte, leo, hoje(17, 30))

    // Visitas anteriores ("Veio 28 dez").
    horario("andre", corte, leo, hoje(10, 0).minusDays(9))
    horario("caio", corte, leo, hoje(10, 0).minusDays(16))
    horario("bruno", corte, rafa, hoje(10, 0).minusDays(19))
    horario("rodrigo", barba, rafa, hoje(10, 0).minusDays(84))

    suspend fun conversa(rotulo: String, cliente: String?, vistaHaMinutos: Long, pausada: Boolean = false, bloqueada: Boolean = false): String {
        val id = "wa:" + MessageDigest.getInstance("SHA-256").digest(rotulo.toByteArray()).joinToString("") { "%02x".format(it) }
        dao.saveMessagingBinding(
            MessagingBindingEntity(
                conversationId = id, displayLabel = rotulo, clientId = cliente, paused = pausada,
                lastSeenAt = agoraMs - vistaHaMinutos * 60_000L, blocked = bloqueada,
                pausedAt = if (pausada) agoraMs - 5 * 60_000L else 0L,
            ),
        )
        return id
    }
    // Duas conversas esperando: o dono entrou na do Bruno; o Renato pediu o barbeiro.
    conversa("Bruno Lima", "bruno", vistaHaMinutos = 5, pausada = true)
    val renato = conversa("Renato Dias", "renato", vistaHaMinutos = 12)
    dao.saveConversation(
        ConversationSessionEntity(renato, "renato", "HUMAN", null, null, null, null, false, agoraMs - 12 * 60_000L, "exemplo"),
    )
    conversa("Rodrigo Alves", "rodrigo", vistaHaMinutos = 60 * 24 * 80, bloqueada = true)
    // Três pessoas que escreveram e não têm cadastro.
    conversa("Paulo Henrique", null, vistaHaMinutos = 35)
    conversa("Gustavo Melo", null, vistaHaMinutos = 90)
    conversa("Vinícius", null, vistaHaMinutos = 60 * 26)
}
