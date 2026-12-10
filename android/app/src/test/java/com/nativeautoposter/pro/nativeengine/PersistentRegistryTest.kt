package com.nativeautoposter.pro.nativeengine

import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class PersistentRegistryTest {
    private val c = UUID.randomUUID()
    private val l = UUID.randomUUID()
    private val policy = SlotPolicy(c,l,1,5,100,true)
    private class MemoryStore: RegistryStore {
        var state = RegistryState()
        var fail = false
        override fun load() = state
        override fun replace(expected: RegistryState,next: RegistryState) {
            check(!fail && expected == state)
            state = next
        }
    }
    @Test fun restartRequiresFreshPolicyAndProviderIdentity() {
        val s = MemoryStore()
        val r = AccountRegistry(c,l,s)
        assertTrue(r.applyPolicy(policy))
        val a = r.reserve(1)!!.scope
        assertTrue(r.verifyIdentity(a,7,1))
        val reopened = AccountRegistry(c,l,s)
        assertEquals(1,reopened.snapshot().size)
        assertNull(reopened.reserve(1))
        assertFalse(reopened.canOperate(a,1))
        assertTrue(reopened.applyPolicy(policy))
        assertFalse(reopened.canOperate(a,1))
        assertFalse(reopened.verifyIdentity(a,8,1))
        assertTrue(reopened.verifyIdentity(a,7,1))
        assertTrue(reopened.canOperate(a,1))
    }
    @Test fun restartRetainsPendingAndClosingAndRevision() {
        val s = MemoryStore()
        val r = AccountRegistry(c,l,s)
        assertTrue(r.applyPolicy(policy.copy(revision=3)))
        val a = r.reserve(1)!!.scope
        assertTrue(r.beginClose(a))
        repeat(4) { assertNotNull(r.reserve(1)) }
        val reopened = AccountRegistry(c,l,s)
        assertFalse(reopened.applyPolicy(policy))
        assertTrue(reopened.applyPolicy(policy.copy(revision=3)))
        assertNull(reopened.reserve(1))
        assertTrue(reopened.confirmClosed(a))
        assertNotNull(reopened.reserve(1))
    }
    @Test fun failedWriteDoesNotPublishAndPoisonsOwner() {
        val s = MemoryStore()
        val r = AccountRegistry(c,l,s)
        assertTrue(r.applyPolicy(policy))
        s.fail = true
        assertTrue(runCatching { r.reserve(1) }.isFailure)
        assertEquals(0,r.snapshot().size)
        assertFalse(r.applyPolicy(policy))
        assertNull(r.reserve(1))
    }
    @Test fun staleWriterRejected() {
        val s = MemoryStore()
        val a = AccountRegistry(c,l,s)
        val b = AccountRegistry(c,l,s)
        assertTrue(a.applyPolicy(policy))
        assertTrue(runCatching { b.applyPolicy(policy.copy(revision=2)) }.isFailure)
        assertEquals(policy,s.state.lastPolicy)
    }
    @Test fun codecRoundTripAndMalformedInput() {
        val s = MemoryStore()
        val r = AccountRegistry(c,l,s)
        assertTrue(r.applyPolicy(policy))
        val a = r.reserve(1)!!.scope
        assertTrue(r.verifyIdentity(a,7,1))
        val bytes = RegistryCodec.encode(c,l,s.state)
        assertEquals(s.state,RegistryCodec.decode(c,l,bytes))
        assertTrue(runCatching { RegistryCodec.decode(UUID.randomUUID(),l,bytes) }.isFailure)
        assertTrue(runCatching { RegistryCodec.decode(c,l,bytes+byteArrayOf(1)) }.isFailure)
        assertTrue(runCatching { RegistryCodec.decode(c,l,bytes.copyOf(bytes.size-1)) }.isFailure)
        assertTrue(runCatching { RegistryCodec.encode(c,l,s.state.copy(slots=s.state.slots+s.state.slots)) }.isFailure)
    }
}
