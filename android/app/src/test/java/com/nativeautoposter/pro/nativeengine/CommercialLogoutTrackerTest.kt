package com.nativeautoposter.pro.nativeengine
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
class CommercialLogoutTrackerTest{
    private val scope=AccountScope(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID())
    @Test fun onlyExplicitLogoutAndProviderClosedProduceProof(){
        val tracker=CommercialLogoutTracker(scope)
        tracker.providerLoggingOut();tracker.providerClosed()
        assertNull(tracker.proof())
        tracker.request(42);tracker.providerClosed()
        assertNull(tracker.proof())
        tracker.request(42);tracker.providerLoggingOut()
        assertNull(tracker.proof())
        tracker.providerClosed()
        assertEquals(CommercialLogoutProof(scope,42),tracker.proof())
    }
    @Test fun lateClosedAfterClosureTimeoutCannotRestoreProof(){
        val tracker=CommercialLogoutTracker(scope)
        tracker.request(42);tracker.providerLoggingOut()
        tracker.invalidate()
        tracker.providerClosed()
        assertNull(tracker.proof())
        tracker.request(42);tracker.providerLoggingOut();tracker.providerClosed()
        assertNotNull(tracker.proof())
        tracker.invalidate()
        assertNull(tracker.proof())
    }
    @Test fun timeoutOrOrdinaryCloseInvalidatesPendingProof(){
        val tracker=CommercialLogoutTracker(scope)
        tracker.request(42);tracker.providerLoggingOut();tracker.invalidate();tracker.providerClosed()
        assertNull(tracker.proof())
        tracker.request(43);tracker.providerClosed();tracker.providerLoggingOut()
        assertNull(tracker.proof())
    }
}
