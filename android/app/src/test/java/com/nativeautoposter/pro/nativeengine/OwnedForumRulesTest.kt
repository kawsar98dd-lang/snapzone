package com.nativeautoposter.pro.nativeengine
import org.junit.Assert.*
import org.junit.Test
class OwnedForumRulesTest{
    @Test fun exactOwnedForumOnly(){
        val topic=OwnedForumTopic(42,-100,7,"Updates")
        val permission=LiveDestinationPermission(-100,42,DestinationAssessment(DestinationPermissionState.AVAILABLE,ContentPermissions(text=true)),groupManager=true,forumOwner=true)
        assertTrue(OwnedForumRules.permits(permission,42,-100,topic,true))
        assertFalse(OwnedForumRules.permits(permission,42,-100,topic,false))
        assertFalse(OwnedForumRules.permits(permission.copy(forumOwner=false),42,-100,topic,true))
        assertFalse(OwnedForumRules.permits(permission.copy(groupManager=false),42,-100,topic,true))
        assertFalse(OwnedForumRules.permits(permission,43,-100,topic,true))
        assertFalse(OwnedForumRules.permits(permission,42,-101,topic,true))
        assertFalse(OwnedForumRules.permits(permission,42,-100,topic.copy(topicId=0),true))
        assertFalse(GroupSinglePostRules.permits(permission,42,-100,true,CommercialOperation.TEXT))
    }
    @Test fun exactTopicReceiptNeverFallsBack(){
        assertTrue(OwnedForumRules.matches(7,7))
        assertFalse(OwnedForumRules.matches(7,8))
        assertFalse(OwnedForumRules.matches(7,null))
        assertFalse(OwnedForumRules.matches(0,0))
        assertTrue(OwnedForumRules.matches(null,null))
    }
}
