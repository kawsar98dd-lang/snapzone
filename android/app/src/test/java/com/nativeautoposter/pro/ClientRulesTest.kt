package com.nativeautoposter.pro

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class ClientRulesTest {
    @Test fun fullCaptureIsRestrictedToOwnerReviewPackage() {
        assertTrue(ClientRules.allowAllScreenshots(true,"com.nativeautoposter.pro.review"))
        assertFalse(ClientRules.allowAllScreenshots(false,"com.nativeautoposter.pro.review"))
        for(packageName in listOf("com.nativeautoposter.pro","com.nativeautoposter.pro.staging","com.nativeautoposter.pro.dev","com.nativeautoposter.pro.review.fake","")){
            assertFalse(ClientRules.allowAllScreenshots(true,packageName))
            assertFalse(ClientRules.allowAllScreenshots(false,packageName))
        }
    }
    @Test fun commercialCaptureIsPersistentAndRestrictedToExactCustomerVariant() {
        val customer="com.nativeautoposter.pro.customer"
        assertTrue(ClientRules.allowAllScreenshots(false,customer,false,true))
        assertTrue(ClientRules.allowAllScreenshots(false,customer,true,true))
        assertFalse(ClientRules.allowAllScreenshots(false,customer,false,false))
        assertFalse(ClientRules.allowAllScreenshots(true,customer,false,true))
        for(pkg in listOf("com.nativeautoposter.pro","com.nativeautoposter.pro.staging","com.nativeautoposter.pro.dev","com.nativeautoposter.pro.customer.fake","")) {
            assertFalse(ClientRules.allowAllScreenshots(false,pkg,false,true))
            assertFalse(ClientRules.allowAllScreenshots(true,pkg,false,true))
        }
        // The generic secure requests still fail closed; activity overrides only the reviewed variant.
        assertTrue(ClientRules.secureScreen(false,false,true,"Accounts",true,true))
    }
    @Test fun screenshotPolicy() {
        assertFalse(ClientRules.secureScreen(true,true,false,"Home",false,false))
        assertFalse(ClientRules.secureScreen(true,true,true,"Home",false,false))
        assertFalse(ClientRules.secureScreen(true,true,true,"Diagnostics",false,false))
        for(page in listOf("Accounts","Profile","Payments","Posts","Groups","Media","Templates","Schedule","Activity"))assertTrue(ClientRules.secureScreen(true,true,true,page,false,false))
        assertFalse(ClientRules.secureScreen(true,true,true,"More",false,false))
        assertFalse(ClientRules.secureScreen(true,true,true,"Settings",false,false))
        assertFalse(ClientRules.secureScreen(true,true,false,"Settings",false,false))
        assertTrue(ClientRules.secureScreen(false,true,true,"More",false,false))
        assertTrue(ClientRules.secureScreen(true,true,true,"Settings",false,true))
        assertTrue(ClientRules.secureScreen(false,true,true,"Home",false,false))
        assertTrue(ClientRules.secureScreen(true,false,true,"Home",false,false))
        assertTrue(ClientRules.secureScreen(true,true,false,"Home",true,false))
        assertTrue(ClientRules.secureScreen(true,true,true,"Home",false,true))
        assertEquals("API_ERROR",ClientRules.safeFailure("SECRET_UNKNOWN"))
    }
    @Test fun ownerAuthReadinessAndSafeErrors() {
        assertTrue(ClientRules.ownerAuthInput("https://example.test","a".repeat(64),"A".repeat(43),"+15555550123"))
        assertFalse(ClientRules.ownerAuthInput("http://example.test","a".repeat(64),"A".repeat(43),"+15555550123"))
        assertFalse(ClientRules.ownerAuthInput("https://example.test","bad","A".repeat(43),"+15555550123"))
        assertFalse(ClientRules.ownerAuthInput("https://example.test","a".repeat(64),"short","+15555550123"))
        assertFalse(ClientRules.ownerAuthInput("https://example.test","a".repeat(64),"A".repeat(43),"01555550123"))
        assertEquals("EXPIRED",ClientRules.ownerAuthError("EXPIRED"))
        assertEquals("INVALID_OR_UNAVAILABLE",ClientRules.ownerAuthError("raw private error"))
    }
    @Test fun ownerSetupCodeValidation() {
        val pin="a".repeat(64);val invite="B".repeat(43)
        val c=ClientRules.ownerSetup("AP1|https://example.test:8443|$pin|$invite")
        assertEquals("https://example.test:8443",c.origin)
        assertEquals(pin,c.pin)
        assertEquals(invite,c.invitation)
        assertFalse(c.toString().contains(invite))
        for (bad in listOf("AP2|https://example.test|$pin|$invite","AP1|http://example.test|$pin|$invite","AP1|https://example.test/path|$pin|$invite","AP1|https://example.test|bad|$invite","AP1|https://example.test|$pin|short","AP1|https://example.test|$pin|$invite|extra","x".repeat(601))) {
            assertTrue(runCatching{ClientRules.ownerSetup(bad)}.isFailure)
        }
    }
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
    @Test fun livePilotCaptureExceptionDoesNotEscapeOwnerPackage() {
        assertTrue(ClientRules.allowAllScreenshots(false,"com.nativeautoposter.pro.pilot",true))
        assertFalse(ClientRules.allowAllScreenshots(false,"com.nativeautoposter.pro.pilot",false))
        assertFalse(ClientRules.allowAllScreenshots(true,"com.nativeautoposter.pro.pilot",true))
        for (pkg in listOf("com.nativeautoposter.pro","com.nativeautoposter.pro.dev",
            "com.nativeautoposter.pro.staging","com.nativeautoposter.pro.pilot.fake","")) {
            assertFalse(ClientRules.allowAllScreenshots(false,pkg,true))
            assertFalse(ClientRules.allowAllScreenshots(true,pkg,true))
        }
    }
}
