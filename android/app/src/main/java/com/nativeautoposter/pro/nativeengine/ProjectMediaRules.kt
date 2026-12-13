package com.nativeautoposter.pro.nativeengine

import java.util.UUID

/** Single selected local media, no remote download or recipient automation. */
internal object ProjectMediaRules {
    fun operation(kind:OwnerMediaKind?,at:Int)=when(kind){
        null->if(at==0)CommercialOperation.TEXT else CommercialOperation.ONCE_TEXT
        OwnerMediaKind.PHOTO->if(at==0)CommercialOperation.PHOTO else CommercialOperation.ONCE_PHOTO
        OwnerMediaKind.VIDEO->if(at==0)CommercialOperation.VIDEO else CommercialOperation.ONCE_VIDEO
    }
    fun fileName(attempt:UUID,kind:OwnerMediaKind)=attempt.toString()+if(kind==OwnerMediaKind.PHOTO)".image" else ".mp4"
    fun attempt(name:String):UUID?=runCatching{
        val suffix=if(name.endsWith(".image"))".image" else if(name.endsWith(".mp4"))".mp4" else error("FILE")
        UUID.fromString(name.removeSuffix(suffix)).also{require(it.toString()+suffix==name)}
    }.getOrNull()
    // Unknown, pending, and manually reviewed uncertain attempts are never deleted automatically.
    fun mayClean(name:String,entries:List<ProjectPostEntry>):Boolean {
        val id=attempt(name)?:return false
        return entries.singleOrNull{it.record.attempt==id}?.record?.state in setOf(OwnerPostState.SENT,OwnerPostState.SCHEDULED,OwnerPostState.FAILED,OwnerPostState.NOT_DISPATCHED)
    }
    /** Explicit local-copy discard only. Closure is not delivery evidence. */
    fun mayDiscardReviewed(name:String,entries:List<ProjectPostEntry>,account:Long,providerClosed:Boolean,confirmed:Boolean):Boolean {
        if(!providerClosed||!confirmed||account<=0)return false
        val id=attempt(name)?:return false
        val entry=entries.singleOrNull{it.record.attempt==id}?:return false
        return entry.record.accountId==account&&entry.record.state==OwnerPostState.REVIEWED_UNCERTAIN
    }
    fun pinnedAttempts(names:List<String>):Set<UUID> = names.mapNotNull(::attempt).toSet()
    fun canStage(existing:List<String>)=existing.isEmpty()
    fun selectedFor(slot:String,selectedSlot:String?,uriScheme:String?)=slot==selectedSlot&&uriScheme=="content"
}
