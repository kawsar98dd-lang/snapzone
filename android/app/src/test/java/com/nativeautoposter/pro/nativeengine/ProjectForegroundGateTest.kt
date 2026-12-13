package com.nativeautoposter.pro.nativeengine

import org.junit.Assert.*
import org.junit.Test

class ProjectForegroundGateTest {
    @Test fun backgroundNeverAuthorizes(){
        val gate=ProjectForegroundGate()
        assertNull(gate.capture())
        gate.setForeground(false)
        assertFalse(gate.valid(0))
    }
    @Test fun lateResponseCannotSurviveBackgroundOrResume(){
        val gate=ProjectForegroundGate()
        gate.setForeground(true)
        val old=checkNotNull(gate.capture())
        assertTrue(gate.valid(old))
        gate.setForeground(false)
        assertFalse(gate.valid(old))
        gate.setForeground(true)
        assertFalse(gate.valid(old))
        assertTrue(gate.valid(checkNotNull(gate.capture())))
    }
    @Test fun duplicateLifecycleSignalsDoNotInvalidate(){
        val gate=ProjectForegroundGate()
        gate.setForeground(true)
        val token=checkNotNull(gate.capture())
        repeat(100){gate.setForeground(true)}
        assertTrue(gate.valid(token))
    }
}
