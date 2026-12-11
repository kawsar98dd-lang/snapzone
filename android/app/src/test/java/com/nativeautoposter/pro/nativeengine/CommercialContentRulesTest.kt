package com.nativeautoposter.pro.nativeengine
import org.junit.Assert.*
import org.junit.Test
class CommercialContentRulesTest {
    @Test fun contentSpecificPermissions(){
        val p=LiveDestinationPermission(-10,22,DestinationAssessment(DestinationPermissionState.AVAILABLE,ContentPermissions(photo=true)),true)
        assertTrue(CommercialContentRules.permits(p,22,-10,CommercialOperation.ONCE_PHOTO))
        assertFalse(CommercialContentRules.permits(p,22,-10,CommercialOperation.VIDEO))
        assertFalse(CommercialContentRules.permits(p,22,-10,CommercialOperation.TEXT))
        assertFalse(CommercialContentRules.permits(p.copy(ownedChannel=false),22,-10,CommercialOperation.PHOTO))
    }
    @Test fun captionAndScheduleBounds(){
        val now=1800000000L
        assertTrue(CommercialContentRules.valid("",CommercialOperation.PHOTO,0,now))
        assertFalse(CommercialContentRules.valid("x".repeat(1025),CommercialOperation.VIDEO,0,now))
        assertFalse(CommercialContentRules.valid("",CommercialOperation.TEXT,0,now))
        assertFalse(CommercialContentRules.valid("",CommercialOperation.ONCE_VIDEO,0,now))
        assertTrue(CommercialContentRules.valid("",CommercialOperation.ONCE_VIDEO,(now+300).toInt(),now))
        assertFalse(CommercialContentRules.valid("",CommercialOperation.VIDEO,(now+300).toInt(),now))
    }
}
