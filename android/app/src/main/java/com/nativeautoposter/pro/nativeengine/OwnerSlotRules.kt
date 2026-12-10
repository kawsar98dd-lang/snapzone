package com.nativeautoposter.pro.nativeengine

import java.nio.ByteBuffer
import java.util.UUID

/** Private owner pilot only. These are storage namespaces, NOT customer licenses. */
internal object OwnerSlotRules {
    const val LIMIT=30
    val LEGACY:UUID=UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val customer=UUID.fromString("00000000-0000-4000-8000-000000000002")
    private val namespace=UUID.fromString("00000000-0000-4000-8000-000000000003")
    val scopedRoot:String = "native-telegram-v2/$customer/$namespace"
    const val MAX_BYTES=8+16*LIMIT
    fun scope(id:UUID):AccountScope? = if(id==LEGACY) null else AccountScope(customer,namespace,id)
    fun validate(ids:List<UUID>) {
        require(ids.size in 1..LIMIT && ids.first()==LEGACY && ids.distinct().size==ids.size)
        require(ids.none { it==customer || it==namespace })
    }
    fun append(ids:List<UUID>,id:UUID):List<UUID> {
        validate(ids); require(ids.size<LIMIT && id !in ids)
        return (ids+id).also(::validate)
    }
    fun encode(ids:List<UUID>):ByteArray {
        validate(ids)
        val b=ByteBuffer.allocate(8+ids.size*16).putInt(0x4e415031).putInt(ids.size)
        for(id in ids) b.putLong(id.mostSignificantBits).putLong(id.leastSignificantBits)
        return b.array()
    }
    fun decode(bytes:ByteArray):List<UUID> {
        require(bytes.size in 24..MAX_BYTES)
        val b=ByteBuffer.wrap(bytes)
        require(b.int==0x4e415031)
        val count=b.int
        require(count in 1..LIMIT && b.remaining()==16*count)
        return List(count){UUID(b.long,b.long)}.also(::validate)
    }
    fun identityAvailable(selected:UUID,id:Long,bindings:Map<UUID,Long?>):Boolean =
        id>0 && selected in bindings &&
            (bindings[selected]==null || bindings[selected]==id) &&
            bindings.none { (slot,provider)->slot!=selected && provider==id }
}
