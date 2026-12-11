package com.nativeautoposter.pro.nativeengine

import java.nio.ByteBuffer

/** Bounded, newest-first history of terminal local attempt receipts only. */
internal object OwnerPostHistory {
    const val LIMIT=50
    const val MAX_BYTES=8+LIMIT*OwnerPostRules.BYTES
    fun validate(records:List<OwnerPostRecord>,account:Long) {
        require(account>0 && records.size<=LIMIT)
        require(records.all { it.accountId==account && it.state!=OwnerPostState.IN_FLIGHT })
        require(records.map{it.attempt}.distinct().size==records.size)
    }
    fun archive(records:List<OwnerPostRecord>,previous:OwnerPostRecord):List<OwnerPostRecord> {
        validate(records,previous.accountId)
        require(previous.state!=OwnerPostState.IN_FLIGHT)
        val existing=records.firstOrNull{it.attempt==previous.attempt}
        require(existing==null || existing==previous)
        return (listOf(previous)+records.filterNot{it.attempt==previous.attempt}).take(LIMIT)
    }
    /** A duplicate after interrupted archive is valid only if both copies agree. */
    fun mergeCurrent(current:OwnerPostRecord?,archived:List<OwnerPostRecord>,account:Long):List<OwnerPostRecord> {
        validate(archived,account)
        if(current==null){require(archived.isEmpty());return emptyList()}
        require(current.accountId==account)
        val duplicate=archived.firstOrNull{it.attempt==current.attempt}
        require(duplicate==null||duplicate==current)
        return (listOf(current)+archived.filterNot{it.attempt==current.attempt}).take(LIMIT)
    }
    fun encode(records:List<OwnerPostRecord>,account:Long):ByteArray {
        validate(records,account)
        val out=ByteBuffer.allocate(8+records.size*OwnerPostRules.BYTES).putInt(0x4e415048).putInt(records.size)
        records.forEach{out.put(OwnerPostRules.encode(it))}
        return out.array()
    }
    fun decode(bytes:ByteArray,account:Long):List<OwnerPostRecord> {
        require(bytes.size in 8..MAX_BYTES)
        val input=ByteBuffer.wrap(bytes)
        require(input.int==0x4e415048)
        val count=input.int
        require(count in 0..LIMIT && input.remaining()==count*OwnerPostRules.BYTES)
        return List(count){
            val one=ByteArray(OwnerPostRules.BYTES)
            input.get(one);OwnerPostRules.decode(one)
        }.also{validate(it,account)}
    }
}
internal data class OwnerScheduledRow(val messageId:Long,val sendAt:Int,val repeatSeconds:Int)
internal data class OwnerScheduledSnapshot(val accountId:Long,val chatId:Long,val rows:List<OwnerScheduledRow>,val partial:Boolean)
