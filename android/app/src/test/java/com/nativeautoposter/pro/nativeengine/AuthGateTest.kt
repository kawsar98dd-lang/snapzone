package com.nativeautoposter.pro.nativeengine

import org.junit.Assert.*
import org.junit.Test

class AuthGateTest {
    @Test fun providerUpdatesDriveState() {
        val g = AuthGate(); g.update(AuthStage.PHONE)
        val t = g.begin(AuthAction.PHONE)!!
        assertNull(g.begin(AuthAction.PHONE)); assertTrue(g.complete(t))
        assertEquals(AuthStage.PHONE, g.state.stage)
        g.update(AuthStage.CODE); g.update(AuthStage.PASSWORD); g.update(AuthStage.VERIFY_IDENTITY)
        g.complete(g.begin(AuthAction.IDENTITY)!!, identity = 123)
        assertEquals(AuthStage.READY, g.state.stage); assertEquals(123L, g.state.accountId)
    }
    @Test fun wrongCodeCanRetryButErrorIsSanitized() {
        val g = AuthGate(); g.update(AuthStage.CODE)
        g.complete(g.begin(AuthAction.CODE)!!, error = "private provider value")
        assertEquals("NATIVE_ERROR", g.state.error); assertNotNull(g.begin(AuthAction.CODE))
    }
    @Test fun staleCallbacksAndResetAreRejected() {
        val g = AuthGate(); g.update(AuthStage.PHONE); val t = g.begin(AuthAction.PHONE)!!
        g.update(AuthStage.CODE); assertFalse(g.complete(t))
        val c = g.begin(AuthAction.CODE)!!; g.reset(); assertFalse(g.complete(c)); assertEquals(AuthStage.START, g.state.stage)
    }
    @Test fun timeoutDoesNotBlindlyRetry() {
        val g = AuthGate(); g.update(AuthStage.CODE); val t = g.begin(AuthAction.CODE)!!
        g.timeout(t); assertNull(g.begin(AuthAction.CODE)); assertFalse(g.complete(t)); assertEquals(AuthStage.BLOCKED, g.state.stage)
    }
    @Test fun identityMismatchAndUnverifiedReadyAreBlocked() {
        val g = AuthGate(); g.update(AuthStage.READY); assertEquals(AuthStage.START, g.state.stage)
        g.update(AuthStage.VERIFY_IDENTITY); g.complete(g.begin(AuthAction.IDENTITY)!!, identity = 123, boundIdentity = 456)
        assertEquals(AuthStage.BLOCKED, g.state.stage); assertNull(g.state.accountId)
    }
    @Test fun closedStateIgnoresLateUpdates() {
        val g = AuthGate(); g.update(AuthStage.PHONE); g.complete(g.begin(AuthAction.CLOSE)!!)
        g.update(AuthStage.CODE); assertEquals(AuthStage.CLOSING, g.state.stage)
        g.update(AuthStage.CLOSED); g.update(AuthStage.PHONE); assertEquals(AuthStage.CLOSED, g.state.stage)
    }
    @Test fun closingIgnoresInterleavedProviderUpdates() {
        val g=AuthGate()
        g.update(AuthStage.PHONE)
        val c=g.begin(AuthAction.CLOSE)!!
        assertNull(g.begin(AuthAction.CLOSE))
        g.update(AuthStage.CODE)
        assertTrue(g.isPending(c))
        g.update(AuthStage.CLOSED)
        assertFalse(g.complete(c))
        assertEquals(AuthStage.CLOSED,g.state.stage)
    }
    @Test fun logoutRequiresReadyAndWaitsForProviderClosure() {
        val g=AuthGate()
        assertNull(g.begin(AuthAction.LOGOUT))
        g.update(AuthStage.VERIFY_IDENTITY)
        g.complete(g.begin(AuthAction.IDENTITY)!!,identity=1)
        val t=g.begin(AuthAction.LOGOUT)!!
        assertNull(g.begin(AuthAction.LOGOUT))
        g.complete(t)
        assertEquals(AuthStage.CLOSING,g.state.stage)
        g.update(AuthStage.CLOSED)
        assertEquals(AuthStage.CLOSED,g.state.stage)
    }
    @Test fun blockedStateCannotBecomeReadyFromLateUpdates() {
        val g=AuthGate()
        g.update(AuthStage.CODE)
        g.timeout(g.begin(AuthAction.CODE)!!)
        g.update(AuthStage.VERIFY_IDENTITY)
        assertEquals(AuthStage.BLOCKED,g.state.stage)
        assertNull(g.begin(AuthAction.IDENTITY))
        assertNotNull(g.begin(AuthAction.CLOSE))
        g.update(AuthStage.CLOSED)
        assertEquals(AuthStage.CLOSED,g.state.stage)
    }
    @Test fun acknowledgedCloseWithoutClosedRemainsBlocked() {
        val g=AuthGate()
        g.update(AuthStage.PHONE)
        assertTrue(g.complete(g.begin(AuthAction.CLOSE)!!))
        g.closeWaitExpired()
        assertEquals(AuthStage.BLOCKED,g.state.stage)
        assertEquals("TIMEOUT",g.state.error)
        g.update(AuthStage.PHONE)
        assertEquals(AuthStage.BLOCKED,g.state.stage)
        g.update(AuthStage.CLOSED)
        assertEquals(AuthStage.CLOSED,g.state.stage)
    }
}
