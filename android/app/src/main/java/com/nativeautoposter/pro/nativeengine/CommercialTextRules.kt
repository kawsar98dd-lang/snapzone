package com.nativeautoposter.pro.nativeengine

/** Single explicit text action to a channel owned by the verified account.
 * Entitlements and destination facts are independent checks. */
internal object CommercialTextRules {
    fun operation(at:Int)=if(at==0)CommercialOperation.TEXT else CommercialOperation.ONCE_TEXT
    fun valid(text:String,at:Int,now:Long)=OwnerPostRules.validText(text)&&
        (at==0||OwnerPostRules.validSchedule(at.toLong(),now))
    fun permits(permission:LiveDestinationPermission,account:Long,chat:Long):Boolean =
        account>0&&chat!=0L&&permission.accountId==account&&permission.chatId==chat&&
            permission.ownedChannel&&permission.assessment.state==DestinationPermissionState.AVAILABLE&&
            permission.assessment.content.text
    fun receiptState(scheduledAt:Int):OwnerPostState =
        if(scheduledAt==0)OwnerPostState.SENT else OwnerPostState.SCHEDULED
}
