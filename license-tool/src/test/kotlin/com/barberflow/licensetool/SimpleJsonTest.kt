package com.barberflow.licensetool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SimpleJsonTest {
    @Test
    fun parse_acceptsValidUnicodeEscapes() {
        assertEquals("Aé\u000F", SimpleJson.parse("\"\\u0041\\u00e9\\u000F\""))
    }

    @Test
    fun parse_rejectsNonAsciiHexAndSignsInUnicodeEscape() {
        for (invalid in listOf(
            "\"\\u+041\"",
            "\"\\u-041\"",
            "\"\\u 041\"",
            "\"\\u123g\"",
            "\"\\u123\"",
            "\"\\u12\"",
            "\"\\u\uFF10041\"",
        )) {
            assertThrows("esperava recusa para $invalid", IllegalArgumentException::class.java) {
                SimpleJson.parse(invalid)
            }
        }
    }
}
