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
    @Test fun explicitOnceAndControlMustRemainPinnedAndBounded(){
        val now=1800000000L
        val at=(now+600).toInt()
        assertTrue(PrivateOwnedTextRules.allowed(true,-10042,-10042,at,true,now))
        assertFalse(PrivateOwnedTextRules.allowed(true,-10042,-10042,at,false,now))
        assertFalse(PrivateOwnedTextRules.allowed(false,-10042,-10042,at,true,now))
        assertFalse(PrivateOwnedTextRules.allowed(true,-10042,-10043,at,true,now))
        assertFalse(PrivateOwnedTextRules.allowed(true,-10042,-10042,(now+299).toInt(),true,now))
        assertFalse(PrivateOwnedTextRules.allowed(true,-10042,-10042,(now+604801).toInt(),true,now))
        assertFalse(PrivateOwnedTextRules.allowed(true,-10042,-10042,at,true,0))
        assertTrue(PrivateOwnedTextRules.controlAllowed(true,true,-10042,-10042))
        assertFalse(PrivateOwnedTextRules.controlAllowed(true,false,-10042,-10042))
        assertFalse(PrivateOwnedTextRules.controlAllowed(false,true,-10042,-10042))
        assertFalse(PrivateOwnedTextRules.controlAllowed(true,true,-10042,-10043))
    }
}
