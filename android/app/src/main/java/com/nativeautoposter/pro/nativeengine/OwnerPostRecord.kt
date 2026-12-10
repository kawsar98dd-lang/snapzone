package com.nativeautoposter.pro.nativeengine

import java.nio.ByteBuffer
import java.util.UUID

internal enum class OwnerPostState { IN_FLIGHT, SENT, FAILED }
internal data class OwnerPostRecord(val attempt:UUID,val accountId:Long,val chatId:Long,
    val state:OwnerPostState,val messageId:Long=0) {
    init {
        require(accountId>0 && chatId!=0L)
        require(if(state==OwnerPostState.SENT) messageId!=0L else messageId==0L)
    }
}
internal object OwnerPostRules {
    const val MAX_TEXT=4096
    const val BYTES=48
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
        .putInt(when(r.state){OwnerPostState.IN_FLIGHT->0;OwnerPostState.SENT->1;OwnerPostState.FAILED->2})
        .putLong(r.messageId).array()
    fun decode(bytes:ByteArray):OwnerPostRecord {
        require(bytes.size==BYTES)
        val b=ByteBuffer.wrap(bytes)
        require(b.int==0x4e415031)
        val attempt=UUID(b.long,b.long)
        val account=b.long;val chat=b.long
        val state=when(b.int){0->OwnerPostState.IN_FLIGHT;1->OwnerPostState.SENT;2->OwnerPostState.FAILED;else->error("STORAGE")}
        return OwnerPostRecord(attempt,account,chat,state,b.long)
    }
}
