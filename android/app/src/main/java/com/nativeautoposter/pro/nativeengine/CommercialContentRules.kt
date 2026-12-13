package com.nativeautoposter.pro.nativeengine

/** Local preflight; content and schedule entitlements are checked together. */
internal object CommercialContentRules {
    fun valid(text:String,operation:CommercialOperation,at:Int,now:Long):Boolean {
        if((at!=0)!=(PostingFeature.ONCE in operation.features))return false
        if(at!=0&&!OwnerPostRules.validSchedule(at.toLong(),now))return false
        return if(PostingFeature.MEDIA in operation.features)text.length<=1024&&!text.contains('\u0000')
        else OwnerPostRules.validText(text)
    }
    /** Clear an unchanged draft only after a new exact durable receipt. */
    fun confirmedDelivery(account:Long,chat:Long,at:Int,prior:java.util.UUID?,receipt:OwnerPostRecord?):Boolean =
        account>0&&chat!=0L&&at>=0&&receipt!=null&&receipt.accountId==account&&receipt.chatId==chat&&
            receipt.attempt!=prior&&receipt.messageId!=0L&&receipt.scheduledAt==at&&
            receipt.state==(if(at==0)OwnerPostState.SENT else OwnerPostState.SCHEDULED)
    fun permits(p:LiveDestinationPermission,account:Long,chat:Long,operation:CommercialOperation):Boolean =
        account>0&&chat!=0L&&p.accountId==account&&p.chatId==chat&&p.ownedChannel&&
            p.assessment.state==DestinationPermissionState.AVAILABLE&&when(operation){
                CommercialOperation.TEXT,CommercialOperation.ONCE_TEXT->p.assessment.content.text
                CommercialOperation.PHOTO,CommercialOperation.ONCE_PHOTO->p.assessment.content.photo
                CommercialOperation.VIDEO,CommercialOperation.ONCE_VIDEO->p.assessment.content.video
            }
}
