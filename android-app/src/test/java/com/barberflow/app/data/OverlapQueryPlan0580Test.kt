package com.barberflow.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Regressões do Achado #2 (`0.5.102`): as 3 queries de sobreposição em `BarberDao` usam
 * `+startsAtEpochMs < :end` para impedir o SQLite de escolher o índice `startsAtEpochMs`
 * e forçar os índices de `endsAtEpochMs` sem alterar esquema nem resultados.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class OverlapQueryPlan0580Test {
    private lateinit var db: AppDatabase
    private val dao get() = db.dao()

    @Before
    fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            AppDatabase::class.java,
        ).build()
        dao.saveProfessional(ProfessionalEntity("p1", "Carlos"))
        dao.saveProfessional(ProfessionalEntity("p2", "Rafael"))
        dao.saveService(ServiceEntity("s1", "Corte", 30, 3500L))
        dao.saveClient(ClientEntity("c1", "André", "(34) 99123-4567"))
    }

    @After
    fun tearDown() = db.close()

    private fun explainPlan(sql: String, args: Array<Any>): String {
        val out = StringBuilder()
        db.openHelper.readableDatabase.query("EXPLAIN QUERY PLAN $sql", args).use { cursor ->
            val detailCol = cursor.getColumnIndex("detail")
            while (cursor.moveToNext()) {
                if (detailCol >= 0) out.appendLine(cursor.getString(detailCol))
            }
        }
        return out.toString()
    }

    @Test(timeout = 30_000)
    fun `overlap queries avoid startsAtEpochMs range index via unary plus and pick endsAtEpochMs indices`() {
        val overlapPlan = explainPlan(
            "SELECT COUNT(*) FROM appointments WHERE professionalId=? AND status='CONFIRMED' " +
                "AND +startsAtEpochMs < ? AND endsAtEpochMs > ?",
            arrayOf("p1", 2000L, 1000L),
        )
        assertTrue("esperado índice de endsAtEpochMs, obtido: $overlapPlan", overlapPlan.contains("index_appointments_professionalId_status_endsAtEpochMs"))
        assertFalse("não deve usar índice de startsAtEpochMs: $overlapPlan", overlapPlan.contains("index_appointments_professionalId_status_startsAtEpochMs"))

        val futurePlan = explainPlan(
            "SELECT COUNT(*) FROM appointments WHERE professionalId=? AND status='CONFIRMED' " +
                "AND startsAtEpochMs > ? AND +startsAtEpochMs < ? AND endsAtEpochMs > ?",
            arrayOf("p1", 500L, 2000L, 1000L),
        )
        assertFalse("não deve cair no range de +startsAtEpochMs < ?: $futurePlan", futurePlan.contains("startsAtEpochMs<?"))

        val allOverlapPlan = explainPlan(
            "SELECT * FROM appointments WHERE status='CONFIRMED' " +
                "AND +startsAtEpochMs < ? AND endsAtEpochMs > ? ORDER BY +startsAtEpochMs",
            arrayOf(2000L, 1000L),
        )
        assertTrue("esperado índice status+endsAtEpochMs, obtido: $allOverlapPlan", allOverlapPlan.contains("index_appointments_status_endsAtEpochMs"))
        assertFalse("não deve usar índice de startsAtEpochMs: $allOverlapPlan", allOverlapPlan.contains("index_appointments_status_startsAtEpochMs_endsAtEpochMs"))
    }

    @Test(timeout = 30_000)
    fun `overlapCount futureConfirmedOverlappingCount and confirmedAppointmentsOverlapping preserve exact boundary semantics`() = runBlocking {
        val start = 1_700_000_000_000L
        val end = start + 1_800_000L
        dao.insertAppointment(AppointmentEntity("a-before", "c1", "p1", "s1", start - 1_800_000L, start, "CONFIRMED"))
        dao.insertAppointment(AppointmentEntity("a-after", "c1", "p1", "s1", end, end + 1_800_000L, "CONFIRMED"))
        dao.insertAppointment(AppointmentEntity("a-exact", "c1", "p1", "s1", start, end, "CONFIRMED"))
        dao.insertAppointment(AppointmentEntity("a-partial", "c1", "p1", "s1", start + 600_000L, end + 600_000L, "CONFIRMED"))
        dao.insertAppointment(AppointmentEntity("a-cancel", "c1", "p1", "s1", start, end, "CANCELLED"))
        dao.insertAppointment(AppointmentEntity("a-other-pro", "c1", "p2", "s1", start + 300_000L, end + 300_000L, "CONFIRMED"))

        assertEquals(2, dao.overlapCount("p1", start, end))
        assertEquals(1, dao.overlapCount("p2", start, end))
        assertEquals(2, dao.futureConfirmedOverlappingCount("p1", start - 1L, start, end))
        assertEquals(1, dao.futureConfirmedOverlappingCount("p1", start, start, end))
        assertEquals(
            listOf("a-exact", "a-other-pro", "a-partial"),
            dao.confirmedAppointmentsOverlapping(start, end).map { it.id },
        )
        assertEquals(0, dao.overlapCount("p1", end + 1_800_000L, end + 1_800_001L))
        assertTrue(dao.confirmedAppointmentsOverlapping(start - 1_800_001L, start - 1_800_000L).isEmpty())
    }

    @Test(timeout = 30_000)
    fun `timeBlocksOverlapping blocked and conflicting use endsAtEpochMs indices and preserve boundaries`() = runBlocking {
        val timeBlocksPlan = explainPlan(
            "SELECT * FROM time_blocks WHERE +startsAtEpochMs < ? AND endsAtEpochMs > ? ORDER BY +startsAtEpochMs",
            arrayOf(2000L, 1000L),
        )
        assertTrue(
            "esperado index_time_blocks_endsAtEpochMs, obtido: $timeBlocksPlan",
            timeBlocksPlan.contains("index_time_blocks_endsAtEpochMs"),
        )
        assertFalse(
            "não deve usar índice startsAtEpochMs: $timeBlocksPlan",
            timeBlocksPlan.contains("startsAtEpochMs_endsAtEpochMs"),
        )

        val blockedPlan = explainPlan(
            "SELECT COUNT(*) FROM time_blocks WHERE professionalId=? AND +startsAtEpochMs<? AND endsAtEpochMs>?",
            arrayOf("p1", 2000L, 1000L),
        )
        assertTrue(
            "esperado index_time_blocks_professionalId_endsAtEpochMs, obtido: $blockedPlan",
            blockedPlan.contains("index_time_blocks_professionalId_endsAtEpochMs"),
        )
        assertFalse(
            "não deve usar índice startsAtEpochMs: $blockedPlan",
            blockedPlan.contains("startsAtEpochMs_endsAtEpochMs"),
        )

        val conflictingPlan = explainPlan(
            "SELECT COUNT(*) FROM appointments WHERE id != ? AND professionalId=? AND status='CONFIRMED' " +
                "AND +startsAtEpochMs<? AND endsAtEpochMs>?",
            arrayOf("except", "p1", 2000L, 1000L),
        )
        assertTrue(
            "esperado index_appointments_professionalId_status_endsAtEpochMs, obtido: $conflictingPlan",
            conflictingPlan.contains("index_appointments_professionalId_status_endsAtEpochMs"),
        )
        assertFalse(
            "não deve usar índice startsAtEpochMs: $conflictingPlan",
            conflictingPlan.contains("index_appointments_professionalId_status_startsAtEpochMs"),
        )

        val start = 1_700_000_000_000L
        val end = start + 1_800_000L
        dao.saveTimeBlock(TimeBlockEntity("tb-before", "p1", start - 1_800_000L, start, "Almoço"))
        dao.saveTimeBlock(TimeBlockEntity("tb-after", "p1", end, end + 1_800_000L, "Folga"))
        dao.saveTimeBlock(TimeBlockEntity("tb-overlap", "p1", start + 600_000L, end + 600_000L, "Pausa"))
        dao.saveTimeBlock(TimeBlockEntity("tb-other", "p2", start, end, "Reunião"))

        assertEquals(listOf("tb-other", "tb-overlap"), dao.timeBlocksOverlapping(start, end).map { it.id })
        assertEquals(1, dao.blocked("p1", start, end))
        assertEquals(1, dao.blocked("p2", start, end))
        assertEquals(0, dao.blocked("p1", end + 1_800_000L, end + 1_800_001L))

        dao.insertAppointment(AppointmentEntity("a-1", "c1", "p1", "s1", start, end, "CONFIRMED"))
        dao.insertAppointment(AppointmentEntity("a-2", "c1", "p1", "s1", start + 600_000L, end + 600_000L, "CONFIRMED"))
        assertEquals(1, dao.conflicting("p1", start, end, exceptId = "a-1"))
        assertEquals(2, dao.conflicting("p1", start, end, exceptId = "other"))
        assertEquals(0, dao.conflicting("p2", start, end, exceptId = "other"))
    }
}
