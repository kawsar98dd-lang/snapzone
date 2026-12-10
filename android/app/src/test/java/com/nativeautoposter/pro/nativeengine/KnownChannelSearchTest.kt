package com.nativeautoposter.pro.nativeengine

import org.junit.Assert.*
import org.junit.Test

class KnownChannelSearchTest {
    @Test fun explicitBoundedQueryOnly() {
        assertTrue(LiveChatRules.validSearch("নিজের চ্যানেল"))
        assertFalse(LiveChatRules.validSearch(" "))
        assertFalse(LiveChatRules.validSearch("a"))
        assertFalse(LiveChatRules.validSearch("a".repeat(81)))
        assertFalse(LiveChatRules.validSearch("ab\ncd"))
    }
}
