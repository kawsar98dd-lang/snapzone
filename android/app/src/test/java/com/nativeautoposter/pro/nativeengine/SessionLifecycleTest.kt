package com.nativeautoposter.pro.nativeengine

import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class SessionLifecycleTest {
    private val a = AccountScope(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID())
    private val b = a.copy(slot=UUID.randomUUID())
    @Test fun switchingWaitsForProviderClosure() {
        val g=SessionLifecycle()
        val ticket=g.requestOpen(a,true)!!
        assertNull(g.requestOpen(b,true))
        assertFalse(g.permits(ticket,true))
        assertTrue(g.identityReady(ticket,true))
        assertTrue(g.permits(ticket,true))
        assertTrue(g.requestClose(ticket))
        assertFalse(g.permits(ticket,true))
        assertNull(g.requestOpen(b,true))
        assertTrue(g.providerClosed(ticket))
        assertNotNull(g.requestOpen(b,true))
    }
    @Test fun staleCallbacksCannotAffectNewGeneration() {
        val g=SessionLifecycle()
        val old=g.requestOpen(a,true)!!
        assertTrue(g.providerClosed(old))
        val next=g.requestOpen(a,true)!!
        assertNotEquals(old,next)
        assertFalse(g.identityReady(old,true))
        assertFalse(g.providerClosed(old))
        assertFalse(g.timeout(old))
        assertTrue(g.identityReady(next,true))
    }
    @Test fun timeoutDoesNotReleaseClient() {
        val g=SessionLifecycle()
        val ticket=g.requestOpen(a,true)!!
        assertTrue(g.timeout(ticket))
        assertFalse(g.identityReady(ticket,true))
        assertFalse(g.permits(ticket,true))
        assertNull(g.requestOpen(b,true))
        assertTrue(g.requestClose(ticket))
        assertTrue(g.providerClosed(ticket))
        assertNotNull(g.requestOpen(b,true))
    }
    @Test fun deniedAdmissionAndRevocationFailClosed() {
        val g=SessionLifecycle()
        assertNull(g.requestOpen(a,false))
        val ticket=g.requestOpen(a,true)!!
        assertFalse(g.identityReady(ticket,false))
        assertEquals(SessionPhase.CLOSING,g.snapshot()!!.phase)
        assertFalse(g.permits(ticket,true))
        assertTrue(g.providerClosed(ticket))
        val next=g.requestOpen(b,true)!!
        assertTrue(g.identityReady(next,true))
        assertFalse(g.permits(next,false))
    }
}
