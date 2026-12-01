package com.nativeautoposter.pro

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class ClientRulesTest {
    @Test fun originValidation() {
        assertEquals("https://example.test", ClientRules.origin("https://example.test/"))
        for (value in listOf("http://example.test", "https://u:p@example.test", "https://example.test/path", "https://example.test:99999")) {
            assertTrue(runCatching { ClientRules.origin(value) }.isFailure)
        }
    }
    @Test fun cursorValidation() {
        assertNull(ClientRules.cursor("null"))
        assertEquals("abcdefab-1234-1234-1234-123456789abc", ClientRules.cursor("ABCDEFAB-1234-1234-1234-123456789ABC"))
        assertTrue(runCatching { ClientRules.cursor("x&limit=100") }.isFailure)
    }
    @Test fun dhakaTimeValidation() {
        val now = Instant.parse("2026-12-01T00:00:00Z").epochSecond
        assertEquals(now + 3600, ClientRules.due("2026-12-01 07:00", now))
        for (value in listOf("2026-12-01 05:59", "2027-02-30 07:00", "2028-01-01 07:00")) {
            assertTrue(runCatching { ClientRules.due(value, now) }.isFailure)
        }
    }
    @Test fun versionValidation() {
        assertEquals(1, ClientRules.version(1))
        assertTrue(runCatching { ClientRules.version(0) }.isFailure)
    }
}
