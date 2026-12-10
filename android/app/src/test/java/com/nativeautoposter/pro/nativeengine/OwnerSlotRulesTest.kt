package com.nativeautoposter.pro.nativeengine

import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class OwnerSlotRulesTest {
    @Test fun legacyVaultIsNeverMovedAndOtherSlotsAreDistinct() {
        assertNull(OwnerSlotRules.scope(OwnerSlotRules.LEGACY))
        val a=OwnerSlotRules.scope(UUID.randomUUID())!!
        val b=OwnerSlotRules.scope(UUID.randomUUID())!!
        assertNotEquals(a.namespace(),b.namespace())
        assertEquals(a.customer,b.customer)
        assertEquals(a.license,b.license)
    }
    @Test fun maxThirtyIncludingLegacyAndPersistenceRoundTrip() {
        var ids=listOf(OwnerSlotRules.LEGACY)
        repeat(29){ids=OwnerSlotRules.append(ids,UUID.randomUUID())}
        assertEquals(30,ids.size)
        assertEquals(ids,OwnerSlotRules.decode(OwnerSlotRules.encode(ids)))
        assertTrue(runCatching{OwnerSlotRules.append(ids,UUID.randomUUID())}.isFailure)
    }
    @Test fun malformedAndDuplicateCatalogRejected() {
        val a=listOf(OwnerSlotRules.LEGACY,UUID.randomUUID())
        val encoded=OwnerSlotRules.encode(a)
        assertTrue(runCatching{OwnerSlotRules.decode(encoded+byteArrayOf(0))}.isFailure)
        assertTrue(runCatching{OwnerSlotRules.decode(encoded.copyOf(10))}.isFailure)
        assertTrue(runCatching{OwnerSlotRules.encode(a+a)}.isFailure)
        assertTrue(runCatching{OwnerSlotRules.encode(a.reversed())}.isFailure)
    }
    @Test fun duplicateAndChangedIdentityCannotBind() {
        val a=OwnerSlotRules.LEGACY
        val b=UUID.randomUUID()
        val known=mapOf(a to 42L,b to null)
        assertFalse(OwnerSlotRules.identityAvailable(b,42,known))
        assertTrue(OwnerSlotRules.identityAvailable(b,43,known))
        assertTrue(OwnerSlotRules.identityAvailable(a,42,known))
        assertFalse(OwnerSlotRules.identityAvailable(a,43,known))
        assertFalse(OwnerSlotRules.identityAvailable(UUID.randomUUID(),43,known))
        assertFalse(OwnerSlotRules.identityAvailable(b,0,known))
    }
}
