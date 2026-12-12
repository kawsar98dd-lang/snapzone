package com.nativeautoposter.pro.nativeengine

/** Separate explicit group flow, never weakens the owned-channel rules.
 * Caller must verify that the selected chat is a group and refresh provider facts. */
internal object GroupSinglePostRules{
    fun permits(p:LiveDestinationPermission,account:Long,chat:Long,consent:Boolean,op:CommercialOperation,mediaEnabled:Boolean=false):Boolean =
        consent&&account>0&&chat<0L&&p.accountId==account&&p.chatId==chat&&!p.ownedChannel&&
        p.assessment.state==DestinationPermissionState.AVAILABLE&&when(op){
            CommercialOperation.TEXT->p.assessment.content.text
            // New media acceptance is limited to a provider-verified group owner/admin.
            CommercialOperation.PHOTO->mediaEnabled&&p.groupManager&&p.assessment.content.photo
            CommercialOperation.VIDEO->mediaEnabled&&p.groupManager&&p.assessment.content.video
            else->false // No scheduled, batched, forwarded or unattended group delivery.
        }

    /** A new, exact-account/destination durable receipt is required to clear the draft. */
    fun confirmedDelivery(account:Long,chat:Long,prior:java.util.UUID?,receipt:OwnerPostRecord?):Boolean =
        account>0&&chat!=0L&&receipt!=null&&receipt.accountId==account&&receipt.chatId==chat&&
            receipt.attempt!=prior&&receipt.state==OwnerPostState.SENT&&receipt.messageId!=0L&&receipt.scheduledAt==0
}
