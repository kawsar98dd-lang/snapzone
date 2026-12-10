package com.nativeautoposter.pro.nativeengine

import org.junit.Assert.*
import org.junit.Test

class LiveChatRulesTest {
    @Test fun boundedDistinctChatIdsIncludeNegativeIds() {
        val ids=longArrayOf(0,-7,-7,8)+LongArray(100){(it+10).toLong()}
        val result=LiveChatRules.boundedIds(ids)
        assertEquals(50,result.size)
        assertEquals(listOf(-7L,8L),result.take(2))
        assertEquals(50,result.distinct().size)
        assertFalse(result.contains(0L))
    }
    @Test fun titlesRemoveControlCharactersAndAreBounded() {
        assertEquals("AB",LiveChatRules.title("A\u0000\u202eB"))
        assertEquals(160,LiveChatRules.title("x".repeat(1000)).length)
    }
}
