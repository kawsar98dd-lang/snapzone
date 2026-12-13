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
    @Test fun ordinaryMemberTextDoesNotRequireAdmin(){
        val facts=DestinationFacts(LiveChatKind.GROUP,DestinationRole.MEMBER,general=ContentPermissions(text=true))
        val p=LiveDestinationPermission(-10,22,DestinationPermissionRules.assess(facts))
        assertTrue(GroupSinglePostRules.permits(p,22,-10,true,CommercialOperation.TEXT))
        assertFalse(GroupSinglePostRules.permits(p,22,-10,false,CommercialOperation.TEXT))
        assertFalse(GroupSinglePostRules.permits(p,23,-10,true,CommercialOperation.TEXT))
        assertFalse(GroupSinglePostRules.permits(p,22,-11,true,CommercialOperation.TEXT))
        for(role in listOf(DestinationRole.NON_MEMBER,DestinationRole.UNKNOWN)){
            assertFalse(GroupSinglePostRules.permits(p.copy(assessment=DestinationPermissionRules.assess(facts.copy(role=role))),22,-10,true,CommercialOperation.TEXT))
        }
        val restricted=facts.copy(role=DestinationRole.RESTRICTED_MEMBER,personal=ContentPermissions())
        assertFalse(GroupSinglePostRules.permits(p.copy(assessment=DestinationPermissionRules.assess(restricted)),22,-10,true,CommercialOperation.TEXT))
        assertFalse(GroupSinglePostRules.permits(p,22,-10,true,CommercialOperation.ONCE_TEXT))
    }
    @Test fun groupMediaRequiresExactContentPermissionNotAdmin(){
        val p=LiveDestinationPermission(-10,22,DestinationAssessment(DestinationPermissionState.AVAILABLE,ContentPermissions(true,true,true)))
        for(op in listOf(CommercialOperation.PHOTO,CommercialOperation.VIDEO)){
            assertTrue(GroupSinglePostRules.permits(p,22,-10,true,op,true))
            assertFalse(GroupSinglePostRules.permits(p,22,-10,false,op,true))
            assertFalse(GroupSinglePostRules.permits(p,22,-10,true,op,false))
            val managed=p.copy(groupManager=true)
            assertTrue(GroupSinglePostRules.permits(managed,22,-10,true,op,true))
            assertFalse(GroupSinglePostRules.permits(managed,22,-10,true,op,false))
            assertFalse(GroupSinglePostRules.permits(managed,22,-10,false,op,true))
            assertFalse(GroupSinglePostRules.permits(managed,23,-10,true,op,true))
            assertFalse(GroupSinglePostRules.permits(managed,22,-11,true,op,true))
            assertFalse(GroupSinglePostRules.permits(managed.copy(ownedChannel=true),22,-10,true,op,true))
            assertFalse(GroupSinglePostRules.permits(managed.copy(assessment=DestinationAssessment(DestinationPermissionState.DENIED)),22,-10,true,op,true))
        }
        val photoOnly=p.copy(assessment=DestinationAssessment(DestinationPermissionState.AVAILABLE,ContentPermissions(photo=true)))
        assertTrue(GroupSinglePostRules.permits(photoOnly,22,-10,true,CommercialOperation.PHOTO,true))
        assertFalse(GroupSinglePostRules.permits(photoOnly,22,-10,true,CommercialOperation.VIDEO,true))
        assertTrue(GroupSinglePostRules.permits(p,22,-10,true,CommercialOperation.TEXT))
        for(op in listOf(CommercialOperation.ONCE_TEXT,CommercialOperation.ONCE_PHOTO,CommercialOperation.ONCE_VIDEO))
            assertFalse(GroupSinglePostRules.permits(p.copy(groupManager=true),22,-10,true,op,true))
    }
    @Test fun memberMediaPermissionIntersectionAndFreshDenial(){
        val general=ContentPermissions(text=true,photo=true,video=true)
        fun snapshot(role:DestinationRole,personal:ContentPermissions=ContentPermissions(),unsupported:Boolean=false)=
            LiveDestinationPermission(-10,22,DestinationPermissionRules.assess(DestinationFacts(
                LiveChatKind.GROUP,role,general=general,personal=personal,unsupported=unsupported)))
        val member=snapshot(DestinationRole.MEMBER)
        assertTrue(GroupSinglePostRules.permits(member,22,-10,true,CommercialOperation.PHOTO,true))
        assertTrue(GroupSinglePostRules.permits(member,22,-10,true,CommercialOperation.VIDEO,true))
        val restricted=snapshot(DestinationRole.RESTRICTED_MEMBER,ContentPermissions(photo=true))
        assertTrue(GroupSinglePostRules.permits(restricted,22,-10,true,CommercialOperation.PHOTO,true))
        assertFalse(GroupSinglePostRules.permits(restricted,22,-10,true,CommercialOperation.VIDEO,true))
        assertFalse(GroupSinglePostRules.permits(restricted,22,-10,true,CommercialOperation.TEXT,true))
        for(p in listOf(snapshot(DestinationRole.NON_MEMBER),snapshot(DestinationRole.UNKNOWN),snapshot(DestinationRole.MEMBER,unsupported=true))){
            assertFalse(GroupSinglePostRules.permits(p,22,-10,true,CommercialOperation.PHOTO,true))
            assertFalse(GroupSinglePostRules.permits(p,22,-10,true,CommercialOperation.VIDEO,true))
        }
        assertFalse(GroupSinglePostRules.permits(member,23,-10,true,CommercialOperation.PHOTO,true))
        assertFalse(GroupSinglePostRules.permits(member,22,-11,true,CommercialOperation.VIDEO,true))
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
    @Test fun ownedDraftClearsOnlyForExactNewDeliveryOrSchedule(){
        val id=java.util.UUID.randomUUID()
        val sent=OwnerPostRecord(id,22,-10,OwnerPostState.SENT,99)
        val at=1800000300
        val scheduled=sent.copy(state=OwnerPostState.SCHEDULED,scheduledAt=at)
        assertTrue(CommercialContentRules.confirmedDelivery(22,-10,0,null,sent))
        assertTrue(CommercialContentRules.confirmedDelivery(22,-10,at,null,scheduled))
        assertFalse(CommercialContentRules.confirmedDelivery(22,-10,0,id,sent))
        assertFalse(CommercialContentRules.confirmedDelivery(23,-10,0,null,sent))
        assertFalse(CommercialContentRules.confirmedDelivery(22,-11,0,null,sent))
        assertFalse(CommercialContentRules.confirmedDelivery(22,-10,0,null,scheduled))
        assertFalse(CommercialContentRules.confirmedDelivery(22,-10,at+1,null,scheduled))
        assertFalse(CommercialContentRules.confirmedDelivery(22,-10,at,null,sent))
        assertFalse(CommercialContentRules.confirmedDelivery(22,-10,0,null,sent.copy(state=OwnerPostState.FAILED,messageId=0)))
        assertFalse(CommercialContentRules.confirmedDelivery(22,-10,0,null,null))
    }
    @Test fun ownedOnceCannotUseGroupPermission(){
        val p=LiveDestinationPermission(-10,22,DestinationAssessment(DestinationPermissionState.AVAILABLE,ContentPermissions(true,true,true)),true)
        for(op in listOf(CommercialOperation.ONCE_TEXT,CommercialOperation.ONCE_PHOTO,CommercialOperation.ONCE_VIDEO)){
            assertTrue(CommercialContentRules.permits(p,22,-10,op))
            assertFalse(CommercialContentRules.permits(p.copy(ownedChannel=false),22,-10,op))
            assertFalse(GroupSinglePostRules.permits(p.copy(ownedChannel=false),22,-10,true,op,true))
        }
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
