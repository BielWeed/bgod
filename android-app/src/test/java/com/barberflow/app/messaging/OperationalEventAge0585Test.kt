package com.barberflow.app.messaging

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OperationalEventAge0585Test {
    private val base = 1_760_000_000_000L

    @Test
    fun `answerable rejects invalid timestamp, future timestamp, and negative extraMs`() {
        assertFalse(OperationalEventAge.answerable(timestamp = 0L, receivedAt = null, now = base))
        assertFalse(OperationalEventAge.answerable(timestamp = -1L, receivedAt = null, now = base))
        assertFalse(OperationalEventAge.answerable(timestamp = Long.MIN_VALUE, receivedAt = null, now = 0L))
        assertFalse(OperationalEventAge.answerable(timestamp = base + 1L, receivedAt = base, now = base))
        assertFalse(OperationalEventAge.answerable(timestamp = base, receivedAt = base, now = base, extraMs = -1L))
        assertFalse(
            OperationalEventAge.answerable(
                timestamp = base,
                receivedAt = base,
                now = base,
                extraMs = Long.MIN_VALUE,
            ),
        )
    }

    @Test
    fun `answerable rejects invalid receivedAt without underflow and allows small clock skew`() {
        assertFalse(OperationalEventAge.answerable(timestamp = base, receivedAt = Long.MIN_VALUE, now = base + 1_000L))
        assertFalse(OperationalEventAge.answerable(timestamp = base, receivedAt = 0L, now = base + 1_000L))
        assertFalse(OperationalEventAge.answerable(timestamp = base, receivedAt = -500L, now = base + 1_000L))
        assertTrue(OperationalEventAge.answerable(timestamp = base, receivedAt = base - 50L, now = base + 1_000L))
        assertTrue(
            OperationalEventAge.answerable(
                timestamp = base,
                receivedAt = 1L,
                now = base + 1_000L,
            ),
        )
    }

    @Test
    fun `answerable saturates extraMs near Long MAX_VALUE in regular and blind window paths`() {
        val nearLimit = OperationalEventAge.ANSWER_LIMIT_MS + 10_000L
        assertTrue(
            OperationalEventAge.answerable(
                timestamp = base,
                receivedAt = base,
                now = base + nearLimit,
                extraMs = Long.MAX_VALUE,
            ),
        )
        assertTrue(
            OperationalEventAge.answerable(
                timestamp = base,
                receivedAt = null,
                now = base + OperationalEventAge.ARRIVAL_LIMIT_MS + 10_000L,
                extraMs = Long.MAX_VALUE,
            ),
        )

        val blindFrom = base - 60_000L
        val blindUntil = base + 60_000L
        val blindNow = blindUntil + OperationalEventAge.BLIND_ANSWER_LIMIT_MS + 30_000L
        assertTrue(
            OperationalEventAge.answerable(
                timestamp = base,
                receivedAt = blindUntil,
                now = blindNow,
                extraMs = Long.MAX_VALUE,
                blindFrom = blindFrom,
                blindUntil = blindUntil,
                seenInDb = false,
            ),
        )
    }

    @Test
    fun `answerable preserves inclusive arrival, regular, and blind boundaries`() {
        assertTrue(
            OperationalEventAge.answerable(
                timestamp = base,
                receivedAt = base + OperationalEventAge.ARRIVAL_LIMIT_MS,
                now = base + OperationalEventAge.ANSWER_LIMIT_MS,
            ),
        )
        assertFalse(
            OperationalEventAge.answerable(
                timestamp = base,
                receivedAt = base + OperationalEventAge.ARRIVAL_LIMIT_MS + 1L,
                now = base + OperationalEventAge.ARRIVAL_LIMIT_MS + 1L,
            ),
        )
        assertFalse(
            OperationalEventAge.answerable(
                timestamp = base,
                receivedAt = base,
                now = base + OperationalEventAge.ANSWER_LIMIT_MS + 1L,
            ),
        )
        assertTrue(
            OperationalEventAge.answerable(
                timestamp = base,
                receivedAt = null,
                now = base + OperationalEventAge.ARRIVAL_LIMIT_MS,
            ),
        )
        assertFalse(
            OperationalEventAge.answerable(
                timestamp = base,
                receivedAt = null,
                now = base + OperationalEventAge.ARRIVAL_LIMIT_MS + 1L,
            ),
        )

        val blindFrom = base - 10_000L
        val blindUntil = base + 60_000L
        assertTrue(
            OperationalEventAge.answerable(
                timestamp = base,
                receivedAt = blindUntil,
                now = base + OperationalEventAge.BLIND_ANSWER_LIMIT_MS,
                blindFrom = blindFrom,
                blindUntil = blindUntil,
            ),
        )
        assertFalse(
            OperationalEventAge.answerable(
                timestamp = base,
                receivedAt = blindUntil,
                now = base + OperationalEventAge.BLIND_ANSWER_LIMIT_MS + 1L,
                blindFrom = blindFrom,
                blindUntil = blindUntil,
            ),
        )
    }
}
