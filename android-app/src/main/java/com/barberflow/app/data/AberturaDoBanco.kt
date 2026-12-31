package com.barberflow.app.data

import android.content.Context
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** Parte do [AppDatabase] que é do Android: onde o banco é aberto e as migrações das versões antigas. */
open class AberturaDoBanco {
    @Volatile private var instance: AppDatabase? = null
    @Volatile private var instanceAppContext: Context? = null
    internal fun appContextFor(db: AppDatabase): Context? =
        if (instance === db) instanceAppContext else null

    fun open(context: Context): AppDatabase = instance ?: synchronized(this) {
        val appContext = context.applicationContext ?: context
        instance ?: Room.databaseBuilder(appContext, AppDatabase::class.java, "barber-flow.db")
            .openHelperFactory(BancoDanificado.fabrica)
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17).build().also {
                instanceAppContext = appContext
                instance = it
            }
    }
    val MIGRATION_16_17 = object : Migration(16, 17) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("CREATE INDEX IF NOT EXISTS index_appointments_startsAtEpochMs ON appointments(startsAtEpochMs)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_appointments_status_startsAtEpochMs_endsAtEpochMs ON appointments(status, startsAtEpochMs, endsAtEpochMs)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_appointments_professionalId_status_startsAtEpochMs_endsAtEpochMs ON appointments(professionalId, status, startsAtEpochMs, endsAtEpochMs)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_reminders_dueAtEpochMs ON reminders(dueAtEpochMs)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_reminders_appointmentId_status ON reminders(appointmentId, status)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_inbound_events_receivedAt ON inbound_events(receivedAt)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_outbox_conversationId ON outbox(conversationId)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_messaging_bindings_lastSeenAt ON messaging_bindings(lastSeenAt)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_clients_name ON clients(name)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_time_blocks_startsAtEpochMs_endsAtEpochMs ON time_blocks(startsAtEpochMs, endsAtEpochMs)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_time_blocks_professionalId_startsAtEpochMs_endsAtEpochMs ON time_blocks(professionalId, startsAtEpochMs, endsAtEpochMs)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_conversation_sessions_updatedAt ON conversation_sessions(updatedAt)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_conversation_sessions_step ON conversation_sessions(step)")
        }
    }
    val MIGRATION_15_16 = object : Migration(15, 16) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("CREATE INDEX IF NOT EXISTS index_appointments_professionalId_status_endsAtEpochMs ON appointments(professionalId, status, endsAtEpochMs)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_clients_source ON clients(source)")
        }
    }
    val MIGRATION_14_15 = object : Migration(14, 15) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("CREATE INDEX IF NOT EXISTS index_appointments_professionalId_status_startsAtEpochMs ON appointments(professionalId, status, startsAtEpochMs)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_appointments_clientId_status_startsAtEpochMs ON appointments(clientId, status, startsAtEpochMs)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_appointments_status_endsAtEpochMs ON appointments(status, endsAtEpochMs)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_outbox_conversationId_state ON outbox(conversationId, state)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_outbox_state ON outbox(state)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_messaging_bindings_clientId_blocked ON messaging_bindings(clientId, blocked)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_messaging_bindings_blocked_lastSeenAt ON messaging_bindings(blocked, lastSeenAt)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_conversation_sessions_clientId ON conversation_sessions(clientId)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_time_blocks_professionalId_endsAtEpochMs ON time_blocks(professionalId, endsAtEpochMs)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_time_blocks_endsAtEpochMs ON time_blocks(endsAtEpochMs)")
        }
    }
    val MIGRATION_13_14 = object : Migration(13, 14) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE messaging_bindings ADD COLUMN pausedAt INTEGER NOT NULL DEFAULT 0")
            db.execSQL(
                "UPDATE messaging_bindings SET pausedAt = CAST(strftime('%s','now') AS INTEGER) * 1000 " +
                    "WHERE paused = 1 AND blocked = 0 " +
                    "AND NOT (invalidStreak >= 3 AND EXISTS (SELECT 1 FROM conversation_sessions s WHERE s.conversationId = messaging_bindings.conversationId AND s.step = 'HUMAN'))",
            )
        }
    }
    val MIGRATION_12_13 = object : Migration(12, 13) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE appointments ADD COLUMN priceCents INTEGER NOT NULL DEFAULT 0")
            db.execSQL("UPDATE appointments SET priceCents = COALESCE((SELECT priceCents FROM services WHERE services.id = appointments.serviceId), 0)")
            db.execSQL("ALTER TABLE reminders ADD COLUMN appointmentStartsAtEpochMs INTEGER NOT NULL DEFAULT 0")
            db.execSQL("UPDATE reminders SET appointmentStartsAtEpochMs = COALESCE((SELECT startsAtEpochMs FROM appointments WHERE appointments.id = reminders.appointmentId), 0)")
        }
    }
    val MIGRATION_11_12 = object : Migration(11, 12) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE conversation_preferences ADD COLUMN paymentMode TEXT NOT NULL DEFAULT 'BARBEARIA'")
            db.execSQL("ALTER TABLE conversation_preferences ADD COLUMN pixKey TEXT NOT NULL DEFAULT ''")
        }
    }
    val MIGRATION_10_11 = object : Migration(10, 11) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE messaging_bindings ADD COLUMN blocked INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE messaging_bindings ADD COLUMN invalidStreak INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE clients ADD COLUMN source TEXT")
            db.execSQL("ALTER TABLE clients ADD COLUMN nameConfirmed INTEGER NOT NULL DEFAULT 1")
            db.execSQL("UPDATE messaging_bindings SET paused = 0 WHERE clientId IS NULL AND blocked = 0")
        }
    }
    val MIGRATION_9_10 = object : Migration(9, 10) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE conversation_preferences ADD COLUMN menusOnly INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE conversation_preferences ADD COLUMN stylePresetId TEXT NOT NULL DEFAULT 'PADRAO'")
            db.execSQL("ALTER TABLE conversation_preferences ADD COLUMN styleEmojis INTEGER NOT NULL DEFAULT 1")
            db.execSQL("ALTER TABLE conversation_preferences ADD COLUMN styleFormal INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE conversation_preferences ADD COLUMN styleConcise INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE conversation_preferences ADD COLUMN frameStyle TEXT NOT NULL DEFAULT 'NENHUMA'")
            db.execSQL("ALTER TABLE conversation_preferences ADD COLUMN frameTitle TEXT NOT NULL DEFAULT ''")
        }
    }
    val MIGRATION_8_9 = object : Migration(8, 9) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("CREATE TABLE IF NOT EXISTS conversation_menus (conversationId TEXT NOT NULL PRIMARY KEY, kind TEXT NOT NULL, itemsJson TEXT NOT NULL, createdAt INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS message_templates (`key` TEXT NOT NULL PRIMARY KEY, body TEXT NOT NULL)")
        }
    }
    val MIGRATION_7_8 = object : Migration(7, 8) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("CREATE TABLE IF NOT EXISTS reminders (id TEXT NOT NULL PRIMARY KEY, appointmentId TEXT NOT NULL, dueAtEpochMs INTEGER NOT NULL, status TEXT NOT NULL, requestKey TEXT NOT NULL, FOREIGN KEY(appointmentId) REFERENCES appointments(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_reminders_appointmentId ON reminders(appointmentId)")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_reminders_requestKey ON reminders(requestKey)")
            db.execSQL("CREATE TABLE IF NOT EXISTS local_audit_events (id TEXT NOT NULL PRIMARY KEY, kind TEXT NOT NULL, appointmentId TEXT, occurredAt INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_local_audit_events_appointmentId ON local_audit_events(appointmentId)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_local_audit_events_occurredAt ON local_audit_events(occurredAt)")
        }
    }
    val MIGRATION_6_7 = object : Migration(6, 7) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("CREATE TABLE IF NOT EXISTS conversation_preferences (singleton INTEGER NOT NULL PRIMARY KEY, timeoutMinutes INTEGER NOT NULL, greeting TEXT NOT NULL, invalidInput TEXT NOT NULL, metricsConsent INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS conversation_metrics (source TEXT NOT NULL PRIMARY KEY, started INTEGER NOT NULL, completed INTEGER NOT NULL, failed INTEGER NOT NULL, human INTEGER NOT NULL)")
        }
    }
    val MIGRATION_5_6 = object : Migration(5, 6) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE outbox ADD COLUMN nextAttemptAt INTEGER NOT NULL DEFAULT 0")
        }
    }
    val MIGRATION_4_5 = object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("CREATE TABLE IF NOT EXISTS messaging_bindings (conversationId TEXT NOT NULL PRIMARY KEY, displayLabel TEXT NOT NULL, clientId TEXT, paused INTEGER NOT NULL, lastSeenAt INTEGER NOT NULL, automationSince INTEGER NOT NULL, lastProcessedAt INTEGER NOT NULL)")
        }
    }
    val MIGRATION_3_4 = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE conversation_sessions ADD COLUMN mode TEXT NOT NULL DEFAULT 'BOOK'")
            db.execSQL("ALTER TABLE conversation_sessions ADD COLUMN targetAppointmentId TEXT")
        }
    }
    val MIGRATION_2_3 = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("CREATE TABLE IF NOT EXISTS conversation_sessions (conversationId TEXT NOT NULL PRIMARY KEY, clientId TEXT NOT NULL, step TEXT NOT NULL, service TEXT, professional TEXT, date TEXT, time TEXT, paused INTEGER NOT NULL, updatedAt INTEGER NOT NULL, bookingKey TEXT NOT NULL)")
        }
    }
    val MIGRATION_1_2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("CREATE TABLE IF NOT EXISTS services (id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, durationMinutes INTEGER NOT NULL, priceCents INTEGER NOT NULL, active INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS professionals (id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, active INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS clients (id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, phone TEXT NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS working_hours (id TEXT NOT NULL PRIMARY KEY, professionalId TEXT NOT NULL, dayOfWeek INTEGER NOT NULL, startMinute INTEGER NOT NULL, endMinute INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_working_hours_professionalId ON working_hours(professionalId)")
            db.execSQL("CREATE TABLE IF NOT EXISTS time_blocks (id TEXT NOT NULL PRIMARY KEY, professionalId TEXT NOT NULL, startsAtEpochMs INTEGER NOT NULL, endsAtEpochMs INTEGER NOT NULL, reason TEXT NOT NULL)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_time_blocks_professionalId ON time_blocks(professionalId)")
            db.execSQL("CREATE TABLE IF NOT EXISTS booking_operations (id TEXT NOT NULL PRIMARY KEY, appointmentId TEXT NOT NULL, startsAtEpochMs INTEGER NOT NULL, endsAtEpochMs INTEGER NOT NULL)")
            // v1 stored references without a catalog. Recover their IDs, never invent contact details.
            db.execSQL("INSERT OR IGNORE INTO clients (id, name, phone) SELECT DISTINCT clientId, 'Cliente importado ' || clientId, '' FROM appointments")
            db.execSQL("INSERT OR IGNORE INTO professionals (id, name, active) SELECT DISTINCT professionalId, 'Profissional importado ' || professionalId, 1 FROM appointments")
            // Zero is an UNKNOWN legacy price, not a claim that the service is free. The name asks for review.
            // Infer a valid editable default; each appointment retains its original exact interval.
            db.execSQL("INSERT OR IGNORE INTO services (id, name, durationMinutes, priceCents, active) SELECT serviceId, 'Serviço importado (preço a definir) ' || serviceId, MAX(MAX(1, MIN(1440, CAST((endsAtEpochMs - startsAtEpochMs + 59999) / 60000 AS INTEGER)))), 0, 1 FROM appointments GROUP BY serviceId")
            // Working hours remain empty: the owner must explicitly configure availability.
        }
    }
}
