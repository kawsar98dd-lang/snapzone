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
    @Test fun groupDraftRequiresNewExactConfirmedDelivery(){
        val attempt=java.util.UUID.randomUUID()
        val older=java.util.UUID.randomUUID()
        val receipt=OwnerPostRecord(attempt,22,-10,OwnerPostState.SENT,99)
        assertTrue(GroupSinglePostRules.confirmedDelivery(22,-10,null,receipt))
        assertTrue(GroupSinglePostRules.confirmedDelivery(22,-10,older,receipt))
        assertFalse(GroupSinglePostRules.confirmedDelivery(22,-10,attempt,receipt))
        assertFalse(GroupSinglePostRules.confirmedDelivery(23,-10,older,receipt))
        assertFalse(GroupSinglePostRules.confirmedDelivery(22,-11,older,receipt))
        assertFalse(GroupSinglePostRules.confirmedDelivery(22,-10,older,null))
        for(state in listOf(OwnerPostState.IN_FLIGHT,OwnerPostState.FAILED,OwnerPostState.NOT_DISPATCHED,OwnerPostState.REVIEWED_UNCERTAIN)){
            assertFalse(GroupSinglePostRules.confirmedDelivery(22,-10,older,receipt.copy(state=state,messageId=0)))
        }
        assertFalse(GroupSinglePostRules.confirmedDelivery(22,-10,older,receipt.copy(state=OwnerPostState.SCHEDULED,scheduledAt=1800000300)))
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
