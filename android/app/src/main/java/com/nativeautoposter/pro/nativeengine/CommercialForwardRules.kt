package com.nativeautoposter.pro.nativeengine

/** One explicit, unchanged provider message; never a copy or a batch. */
internal enum class ForwardKind { TEXT, PHOTO, VIDEO }
internal data class ForwardChoice(val sourceChat:Long,val messageId:Long,val kind:ForwardKind,val date:Int,val editDate:Int){
    init{require(sourceChat!=0L&&messageId>0&&date>0&&editDate>=0)}
}
internal object CommercialForwardRules {
    fun operation(kind:ForwardKind,at:Int)=when(kind){
        ForwardKind.TEXT->CommercialTextRules.operation(at)
        ForwardKind.PHOTO->if(at==0)CommercialOperation.PHOTO else CommercialOperation.ONCE_PHOTO
        ForwardKind.VIDEO->if(at==0)CommercialOperation.VIDEO else CommercialOperation.ONCE_VIDEO
    }
    /** One explicit forward between owned channels; no group, repeat or batch. */
    fun admission(choice:ForwardChoice,destination:Long,at:Int,now:Long,ownedDestination:Boolean,scheduledEnabled:Boolean):Boolean =
        ownedDestination&&valid(choice,destination,at,now)&&(at==0||scheduledEnabled)
    fun valid(choice:ForwardChoice,destination:Long,at:Int,now:Long)=
        destination!=0L&&destination!=choice.sourceChat&&(at==0||OwnerPostRules.validSchedule(at.toLong(),now))
}
