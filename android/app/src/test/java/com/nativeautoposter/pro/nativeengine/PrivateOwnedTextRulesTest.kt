package com.nativeautoposter.pro.nativeengine

import org.junit.Assert.*
import org.junit.Test

class PrivateOwnedTextRulesTest {
    @Test fun onlyExplicitPinnedImmediateTextAcceptance(){
        assertTrue(PrivateOwnedTextRules.allowed(true,-10042,-10042,0))
        assertFalse(PrivateOwnedTextRules.allowed(false,-10042,-10042,0))
        assertFalse(PrivateOwnedTextRules.allowed(true,-10042,-10043,0))
        assertFalse(PrivateOwnedTextRules.allowed(true,0,0,0))
        assertFalse(PrivateOwnedTextRules.allowed(true,42,42,0))
        assertFalse(PrivateOwnedTextRules.allowed(true,-10042,-10042,1800000000))
        assertFalse(PrivateOwnedTextRules.allowed(true,-10042,-10042,-1))
    }
}
