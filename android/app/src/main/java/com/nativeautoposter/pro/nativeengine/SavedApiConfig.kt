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
