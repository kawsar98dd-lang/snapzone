package com.nativeautoposter.pro.nativeengine

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets

/** Intentionally not a data class: no generated toString containing credentials. */
internal class SavedApiConfig(val apiId:Int,val apiHash:String) {
    init { require(apiId>0 && apiHash.matches(Regex("[0-9a-fA-F]{32}"))) }
    override fun toString() = "SavedApiConfig(redacted)"
}
internal object ApiConfigCodec {
    const val SIZE=45
    fun encode(config:SavedApiConfig,identity:Long):ByteArray {
        require(identity>0)
        return ByteBuffer.allocate(SIZE).put(1.toByte()).putLong(identity).putInt(config.apiId)
            .put(config.apiHash.toByteArray(StandardCharsets.US_ASCII)).array()
    }
    fun decode(bytes:ByteArray,identity:Long):SavedApiConfig {
        require(bytes.size==SIZE && identity>0)
        val buffer=ByteBuffer.wrap(bytes)
        require(buffer.get()==1.toByte() && buffer.long==identity)
        val id=buffer.int
        val hash=ByteArray(32)
        return try { buffer.get(hash); SavedApiConfig(id,String(hash,StandardCharsets.US_ASCII)) }
        finally { hash.fill(0) }
    }
}

/** Application credentials may be reused; account identity/session keys never are.
 * A previously bound slot without its own saved configuration requires manual recovery,
 * because it may have used a different API pair in an earlier pilot. */
internal class ApiConfigChoice(val config:SavedApiConfig,val inherited:Boolean) {
    override fun toString()="ApiConfigChoice(redacted)"
}
internal object ApiConfigReuse {
    fun choose(local:()->SavedApiConfig?,isNewSlot:()->Boolean,first:()->SavedApiConfig?):ApiConfigChoice? {
        val own=local()
        if(own!=null)return ApiConfigChoice(own,false)
        if(!isNewSlot())return null
        return first()?.let {ApiConfigChoice(it,true)}
    }
}
