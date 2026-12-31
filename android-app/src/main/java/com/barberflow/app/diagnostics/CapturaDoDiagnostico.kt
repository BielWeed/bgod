package com.barberflow.app.diagnostics

import com.barberflow.app.data.AppDatabase
import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object DiagnosticReport {
    /** Counts form one database snapshot; safety flags describe the caller's separately observed runtime state. */
    suspend fun capture(db: AppDatabase, safety: DiagnosticSafetySnapshot): DiagnosticSnapshot {
        require(safety.androidApi >= 26 && safety.appVersionCode >= 1) { "Invalid diagnostic environment" }
        return withContext(Dispatchers.IO) {
            db.withTransaction {
                val sqlite = db.openHelper.readableDatabase
                val clients = sqlite.query("SELECT COUNT(*) FROM clients").use { cursor ->
                    check(cursor.moveToFirst()); cursor.getLong(0)
                }
                val appointments = sqlite.query("SELECT COUNT(*) FROM appointments").use { cursor ->
                    check(cursor.moveToFirst()); cursor.getLong(0)
                }
                // Fixed SQL returns numbers only. Unexpected status values never cross this boundary.
                val outbox = sqlite.query("""
                    SELECT
                        COALESCE(SUM(CASE WHEN state='PENDING' THEN 1 ELSE 0 END),0),
                        COALESCE(SUM(CASE WHEN state='SENT' THEN 1 ELSE 0 END),0),
                        COALESCE(SUM(CASE WHEN state='FAILED' THEN 1 ELSE 0 END),0),
                        COALESCE(SUM(CASE WHEN state='UNCERTAIN' THEN 1 ELSE 0 END),0),
                        COALESCE(SUM(CASE WHEN state='CANCELLED' THEN 1 ELSE 0 END),0),
                        COALESCE(SUM(CASE WHEN state NOT IN ('PENDING','SENT','FAILED','UNCERTAIN','CANCELLED') THEN 1 ELSE 0 END),0)
                    FROM outbox
                """.trimIndent()).use { cursor ->
                    check(cursor.moveToFirst())
                    DiagnosticOutboxCounts(cursor.getLong(0), cursor.getLong(1), cursor.getLong(2),
                        cursor.getLong(3), cursor.getLong(4), cursor.getLong(5))
                }
                DiagnosticSnapshot(safety, sqlite.version, clients, appointments, outbox)
            }
        }
    }
}
