package com.nativeautoposter.pro.nativeengine

import org.junit.Assert.*
import org.junit.Test

class CommercialTextRulesTest{
    @Test fun exactOwnedChannelAndIdentityRequired(){
        val yes=LiveDestinationPermission(-100L,10L,DestinationAssessment(DestinationPermissionState.AVAILABLE,ContentPermissions(text=true)),true)
        assertTrue(CommercialTextRules.permits(yes,10,-100))
        assertFalse(CommercialTextRules.permits(yes,11,-100))
        assertFalse(CommercialTextRules.permits(yes,10,-101))
        assertFalse(CommercialTextRules.permits(yes.copy(ownedChannel=false),10,-100))
        assertFalse(CommercialTextRules.permits(yes.copy(assessment=DestinationAssessment(DestinationPermissionState.UNKNOWN)),10,-100))
    }
    @Test fun singleScheduleAndTextBounds(){
        val now=1800000000L
        assertTrue(CommercialTextRules.valid("hello",0,now))
        assertFalse(CommercialTextRules.valid("",0,now))
        assertFalse(CommercialTextRules.valid("a".repeat(4097),0,now))
        assertTrue(CommercialTextRules.valid("hello",(now+300).toInt(),now))
        assertFalse(CommercialTextRules.valid("hello",(now+299).toInt(),now))
        assertFalse(CommercialTextRules.valid("hello",(now+604801).toInt(),now))
        assertEquals(CommercialOperation.ONCE_TEXT,CommercialTextRules.operation(1))
        assertEquals(OwnerPostState.SCHEDULED,CommercialTextRules.receiptState(1))
        assertEquals(OwnerPostState.SENT,CommercialTextRules.receiptState(0))
    }
}
