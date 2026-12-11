package com.nativeautoposter.pro.nativeengine

/** Separate explicit group flow, never weakens the owned-channel rules.
 * Caller must verify that the selected chat is a group and refresh provider facts. */
internal object GroupSinglePostRules{
    fun permits(p:LiveDestinationPermission,account:Long,chat:Long,consent:Boolean,op:CommercialOperation):Boolean =
        consent&&account>0&&chat!=0L&&p.accountId==account&&p.chatId==chat&&!p.ownedChannel&&
        p.assessment.state==DestinationPermissionState.AVAILABLE&&p.assessment.content.text&&op==CommercialOperation.TEXT
}
