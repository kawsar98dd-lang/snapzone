package com.nativeautoposter.pro.nativeengine

import java.nio.ByteBuffer
import java.util.UUID

internal enum class OwnerPostState { IN_FLIGHT, SENT, FAILED, SCHEDULED, NOT_DISPATCHED }
internal data class OwnerPostRecord(val attempt:UUID,val accountId:Long,val chatId:Long,
    val state:OwnerPostState,val messageId:Long=0,val scheduledAt:Int=0) {
    init {
        require(accountId>0 && chatId!=0L)
        require(scheduledAt>=0)
        require(if(state in setOf(OwnerPostState.SENT,OwnerPostState.SCHEDULED)) messageId!=0L else messageId==0L)
        require(state!=OwnerPostState.SCHEDULED || scheduledAt>0)
        require(state!=OwnerPostState.SENT || scheduledAt==0)
    }
}
internal object OwnerPostRules {
    const val MAX_TEXT=4096
    const val BYTES=52
    private const val OLD_BYTES=48
    fun validSchedule(at:Long,now:Long):Boolean = now>0 && at in 1..Int.MAX_VALUE.toLong() && at-now in 300L..604800L
    fun validText(text:String)=text.isNotBlank() && text.length<=MAX_TEXT &&
        text.none{it=='\u0000'}
    fun canStart(previous:OwnerPostRecord?)=previous?.state!=OwnerPostState.IN_FLIGHT
    fun finish(previous:OwnerPostRecord,attempt:UUID,account:Long,chat:Long,state:OwnerPostState,message:Long):OwnerPostRecord {
        require(previous.state==OwnerPostState.IN_FLIGHT && previous.attempt==attempt &&
            previous.accountId==account && previous.chatId==chat && state!=OwnerPostState.IN_FLIGHT)
        return previous.copy(state=state,messageId=message)
    }
    fun encode(r:OwnerPostRecord):ByteArray=ByteBuffer.allocate(BYTES)
        .putInt(0x4e415031).putLong(r.attempt.mostSignificantBits).putLong(r.attempt.leastSignificantBits)
        .putLong(r.accountId).putLong(r.chatId)
        .putInt(when(r.state){OwnerPostState.IN_FLIGHT->0;OwnerPostState.SENT->1;OwnerPostState.FAILED->2;OwnerPostState.SCHEDULED->3;OwnerPostState.NOT_DISPATCHED->4})
        .putLong(r.messageId).putInt(r.scheduledAt).array()
    fun decode(bytes:ByteArray):OwnerPostRecord {
        require(bytes.size==BYTES || bytes.size==OLD_BYTES)
        val b=ByteBuffer.wrap(bytes)
        require(b.int==0x4e415031)
        val attempt=UUID(b.long,b.long)
        val account=b.long;val chat=b.long
        val state=when(b.int){0->OwnerPostState.IN_FLIGHT;1->OwnerPostState.SENT;2->OwnerPostState.FAILED;3->OwnerPostState.SCHEDULED;4->OwnerPostState.NOT_DISPATCHED;else->error("STORAGE")}
        val message=b.long
        val at=if(b.hasRemaining())b.int else 0
        return OwnerPostRecord(attempt,account,chat,state,message,at)
    }
}
