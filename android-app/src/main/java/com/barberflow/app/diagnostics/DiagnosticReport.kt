package com.barberflow.app.diagnostics

import org.json.JSONObject

data class DiagnosticSafetySnapshot(
    val paused: Boolean,
    val operationalConsent: Boolean,
    val testConsent: Boolean,
    val listenerConnected: Boolean,
    val notificationPermission: Boolean,
    val licenseAllowed: Boolean,
    val androidApi: Int,
    val appVersionCode: Int,
)

data class DiagnosticOutboxCounts(
    val pending: Long, val sent: Long, val failed: Long,
    val uncertain: Long, val cancelled: Long, val unknown: Long,
)

data class DiagnosticSnapshot(
    val safety: DiagnosticSafetySnapshot,
    val schemaVersion: Int,
    val totalClients: Long,
    /** All stored appointments, including cancelled appointments. */
    val totalAppointments: Long,
    val outbox: DiagnosticOutboxCounts,
) {
    /** Explicit allowlist: no record, label, ID, raw state, diagnostic text or account content is serialized. */
    fun toJson(): String = JSONObject()
        .put("reportVersion", 1)
        .put("appVersionCode", safety.appVersionCode)
        .put("androidApi", safety.androidApi)
        .put("schemaVersion", schemaVersion)
        .put("safety", JSONObject()
            .put("paused", safety.paused)
            .put("operationalConsent", safety.operationalConsent)
            .put("testConsent", safety.testConsent)
            .put("listenerConnected", safety.listenerConnected)
            .put("notificationPermission", safety.notificationPermission)
            .put("licenseAllowed", safety.licenseAllowed))
        .put("totals", JSONObject()
            .put("clients", totalClients)
            .put("appointmentsIncludingCancelled", totalAppointments))
        .put("outbox", JSONObject()
            .put("pending", outbox.pending)
            .put("sent", outbox.sent)
            .put("failed", outbox.failed)
            .put("uncertain", outbox.uncertain)
            .put("cancelled", outbox.cancelled)
            .put("unknown", outbox.unknown))
        .toString(2)
}
