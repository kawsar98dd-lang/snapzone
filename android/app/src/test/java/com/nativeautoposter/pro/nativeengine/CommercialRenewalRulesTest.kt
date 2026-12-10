package com.nativeautoposter.pro.nativeengine

import org.junit.Assert.*
import org.junit.Test

class CommercialRenewalRulesTest {
    private fun bound(remaining:Long)=CommercialLicenseStatus(EnrollmentPhase.BOUND,
        CommercialLeaseView(10,7,1800000000L,remaining,0))
    @Test fun unboundOrPendingNeverAutoRenews(){
        for(phase in listOf(EnrollmentPhase.NEW,EnrollmentPhase.PENDING)){
            val status=CommercialLicenseStatus(phase)
            assertNull(CommercialRenewalRules.nextDelay(status))
            assertFalse(CommercialRenewalRules.needsRefresh(status))
        }
    }
    @Test fun normalLeaseUsesBoundedForegroundInterval(){
        assertEquals(43_200_000L,CommercialRenewalRules.nextDelay(bound(86400)))
        assertEquals(900_000L,CommercialRenewalRules.nextDelay(bound(1200)))
        assertFalse(CommercialRenewalRules.needsRefresh(bound(301)))
    }
    @Test fun expiredOrShortLeaseNeedsVerificationButNoTightLoop(){
        val empty=CommercialLicenseStatus(EnrollmentPhase.BOUND)
        assertTrue(CommercialRenewalRules.needsRefresh(empty))
        assertEquals(300_000L,CommercialRenewalRules.nextDelay(empty))
        assertTrue(CommercialRenewalRules.needsRefresh(bound(299)))
        assertEquals(300_000L,CommercialRenewalRules.nextDelay(bound(299)))
    }
    @Test fun metadataNeverRepresentsInvalidPackageOrUnboundLease(){
        assertTrue(runCatching{CommercialLeaseView(31,7,1,1,0)}.isFailure)
        assertTrue(runCatching{CommercialLeaseView(5,32,1,1,0)}.isFailure)
        assertTrue(runCatching{CommercialLicenseStatus(EnrollmentPhase.NEW,bound(1).lease)}.isFailure)
    }
}
