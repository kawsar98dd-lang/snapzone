package com.nativeautoposter.pro.nativeengine

import org.junit.Assert.*
import org.junit.Test

class ApiConfigCodecTest {
    @Test fun roundTripAndIdentityBinding() {
        val config=SavedApiConfig(12345,"a".repeat(32))
        val bytes=ApiConfigCodec.encode(config,42)
        assertEquals(ApiConfigCodec.SIZE,bytes.size)
        val read=ApiConfigCodec.decode(bytes,42)
        assertEquals(config.apiId,read.apiId)
        assertEquals(config.apiHash,read.apiHash)
        assertFalse(read.toString().contains(config.apiHash))
        assertTrue(runCatching{ApiConfigCodec.decode(bytes,43)}.isFailure)
        assertTrue(runCatching{ApiConfigCodec.decode(bytes.copyOf(44),42)}.isFailure)
        assertTrue(runCatching{SavedApiConfig(0,"a".repeat(32))}.isFailure)
        assertTrue(runCatching{SavedApiConfig(12345,"z".repeat(32))}.isFailure)
    }
}
