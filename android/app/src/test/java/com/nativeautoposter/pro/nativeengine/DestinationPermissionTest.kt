package com.nativeautoposter.pro.nativeengine

import org.junit.Assert.*
import org.junit.Test

class DestinationPermissionTest {
    private val all=ContentPermissions(true,true,true)
    @Test fun channelRequiresOwnerOrExplicitPostRight() {
        val base=DestinationFacts(LiveChatKind.CHANNEL,DestinationRole.ADMIN,general=all)
        assertEquals(DestinationPermissionState.DENIED,DestinationPermissionRules.assess(base).state)
        assertEquals(all,DestinationPermissionRules.assess(base.copy(channelPost=true)).content)
        assertEquals(all,DestinationPermissionRules.assess(base.copy(role=DestinationRole.OWNER)).content)
        assertEquals(DestinationPermissionState.DENIED,DestinationPermissionRules.assess(base.copy(role=DestinationRole.MEMBER,channelPost=true)).state)
    }
    @Test fun groupMemberUsesIndividualContentPermissions() {
        val base=DestinationFacts(LiveChatKind.GROUP,DestinationRole.MEMBER,general=ContentPermissions(true,false,true))
        assertEquals(ContentPermissions(true,false,true),DestinationPermissionRules.assess(base).content)
        assertEquals(DestinationPermissionState.DENIED,DestinationPermissionRules.assess(base.copy(general=ContentPermissions())).state)
    }
    @Test fun restrictedMemberRequiresBothGeneralAndPersonalPermission() {
        val base=DestinationFacts(LiveChatKind.GROUP,DestinationRole.RESTRICTED_MEMBER,
            general=ContentPermissions(true,false,true),personal=ContentPermissions(false,true,true))
        assertEquals(ContentPermissions(false,false,true),DestinationPermissionRules.assess(base).content)
    }
    @Test fun unsupportedChatCannotBeApprovedEvenForOwner() {
        val base=DestinationFacts(LiveChatKind.CHANNEL,DestinationRole.OWNER,channelPost=true,unsupported=true)
        assertEquals(DestinationAssessment(DestinationPermissionState.UNSUPPORTED),DestinationPermissionRules.assess(base))
    }
    @Test fun unknownOrNonMemberFailClosed() {
        for(kind in LiveChatKind.entries) {
            val base=DestinationFacts(kind,DestinationRole.UNKNOWN,true,all,all)
            assertEquals(DestinationAssessment(DestinationPermissionState.UNKNOWN),DestinationPermissionRules.assess(base))
            assertEquals(DestinationAssessment(DestinationPermissionState.DENIED),DestinationPermissionRules.assess(base.copy(role=DestinationRole.NON_MEMBER)))
        }
    }
}
