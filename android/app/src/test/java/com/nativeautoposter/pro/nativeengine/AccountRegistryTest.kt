package com.nativeautoposter.pro.nativeengine

import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class AccountRegistryTest {
    private val customer = UUID.randomUUID()
    private val license = UUID.randomUUID()
    private fun policy(limit: Int = 5, revision: Long = 1, enabled: Boolean = true) =
        SlotPolicy(customer, license, revision, limit, 100, enabled)
    private fun registry(limit: Int = 5) = AccountRegistry(customer, license).also {
        assertTrue(it.applyPolicy(policy(limit)))
    }

    @Test fun noLeaseFailsClosed() { assertNull(AccountRegistry(customer, license).reserve(1)) }
    @Test fun allPackagesAndHardMaximum() {
        for (limit in listOf(5,10,15,20,30)) {
            val r = registry(limit)
            repeat(limit) { assertNotNull(r.reserve(1)) }
            assertNull(r.reserve(1))
            assertEquals(limit,r.snapshot().size)
        }
        assertTrue(runCatching { policy(31) }.isFailure)
    }
    @Test fun duplicateIdentityRejectedEvenWhileClosing() {
        val r = registry()
        val a = r.reserve(1)!!.scope
        val b = r.reserve(1)!!.scope
        assertTrue(r.verifyIdentity(a,42,1))
        assertTrue(r.beginClose(a))
        assertFalse(r.verifyIdentity(b,42,1))
        assertTrue(r.confirmClosed(a))
        assertTrue(r.verifyIdentity(b,42,1))
    }
    @Test fun closingSlotCountsUntilConfirmed() {
        val r = registry()
        val a = r.reserve(1)!!.scope
        repeat(4) { r.reserve(1) }
        assertFalse(r.confirmClosed(a))
        assertTrue(r.beginClose(a))
        assertNull(r.reserve(1))
        assertTrue(r.confirmClosed(a))
        assertNotNull(r.reserve(1))
        assertFalse(r.confirmClosed(a))
    }
    @Test fun tenantAndLicenseIsolation() {
        val r = registry()
        val a = r.reserve(1)!!.scope
        val foreign = a.copy(customer=UUID.randomUUID())
        val otherLicense = a.copy(license=UUID.randomUUID())
        for (scope in listOf(foreign,otherLicense)) {
            assertFalse(r.verifyIdentity(scope,1,1))
            assertFalse(r.beginClose(scope))
            assertFalse(r.canOperate(scope,1))
        }
        assertFalse(r.applyPolicy(policy().copy(customer=foreign.customer)))
        assertFalse(r.applyPolicy(policy().copy(license=otherLicense.license)))
    }
    @Test fun downgradeParksRatherThanDeletes() {
        val r = registry(10)
        val scopes = (1..10).map { id -> r.reserve(1)!!.scope.also { assertTrue(r.verifyIdentity(it,id.toLong(),1)) } }
        assertTrue(r.applyPolicy(policy(5,2)))
        assertEquals(10,r.snapshot().size)
        assertEquals(5,scopes.count { r.canOperate(it,1) })
        assertNull(r.reserve(1))
        assertTrue(r.applyPolicy(policy(10,3)))
        assertEquals(10,scopes.count { r.canOperate(it,1) })
    }
    @Test fun expiryAndSuspensionBlockNewWorkButAllowClose() {
        val r = registry()
        val a = r.reserve(1)!!.scope
        assertTrue(r.verifyIdentity(a,1,1))
        assertFalse(r.canOperate(a,100))
        assertNull(r.reserve(100))
        assertTrue(r.applyPolicy(policy(revision=2,enabled=false)))
        assertFalse(r.canOperate(a,1))
        assertTrue(r.beginClose(a))
        assertTrue(r.confirmClosed(a))
    }
    @Test fun staleOrConflictingPolicyRejected() {
        val r = registry()
        assertTrue(r.applyPolicy(policy(10,2)))
        assertFalse(r.applyPolicy(policy(30,1)))
        assertFalse(r.applyPolicy(policy(30,2)))
        assertTrue(r.applyPolicy(policy(10,2)))
    }
    @Test fun reservedSlotCannotPostOrChangeIdentity() {
        val r = registry()
        val a = r.reserve(1)!!.scope
        assertFalse(r.canOperate(a,1))
        assertFalse(r.verifyIdentity(a,0,1))
        assertTrue(r.verifyIdentity(a,7,1))
        assertFalse(r.verifyIdentity(a,8,1))
        assertTrue(r.canOperate(a,1))
    }
    @Test fun concurrentReservationsNeverExceedThirty() {
        val r = registry(30)
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        try {
            val futures = (1..80).map { pool.submit<AccountSlot?> { start.await(); r.reserve(1) } }
            start.countDown()
            val admitted = futures.mapNotNull { it.get(10,TimeUnit.SECONDS) }
            assertEquals(30,admitted.size)
            assertEquals(30,admitted.map { it.scope.slot }.toSet().size)
        } finally { pool.shutdownNow() }
    }
    @Test fun thirtySlotDowngradeAndRestoreKeepsEveryIdentityAndScope() {
        val r=registry(30)
        val all=(1..30).map { id -> r.reserve(1)!!.scope.also { assertTrue(r.verifyIdentity(it,id.toLong(),1)) } }
        val before=r.snapshot()
        for ((revision,limit) in listOf(5,10,15,20,30).withIndex()) {
            assertTrue(r.applyPolicy(policy(limit,revision+2L)))
            assertEquals(before,r.snapshot())
            assertEquals(limit,all.count { r.canOperate(it,1) })
            assertNull(r.reserve(1))
        }
        assertFalse(r.verifyIdentity(all.last(),1,1))
        assertEquals(before,r.snapshot())
    }
    @Test fun releaseUnusedRequiresPositiveProofAndNeverReusesIdentity() {
        val r=registry()
        val a=r.reserve(1)!!.scope
        val b=r.reserve(1)!!.scope
        repeat(3){assertNotNull(r.reserve(1))}
        assertTrue(r.verifyIdentity(b,42,1))
        val before=r.snapshot()
        assertFalse(r.releaseUnused(b,1){error("Must not inspect verified slot")})
        assertFalse(r.releaseUnused(a.copy(license=UUID.randomUUID()),1){error("Foreign slot")})
        assertFalse(r.releaseUnused(a,100){error("Expired lease")})
        assertFalse(r.releaseUnused(a,1){false})
        assertEquals(before,r.snapshot())
        assertTrue(r.releaseUnused(a,1){true})
        assertEquals(before.filterNot{it.scope==a},r.snapshot())
        assertFalse(r.canStart(a,1))
        assertFalse(r.releaseUnused(a,1){true})
        assertNotEquals(a,r.reserve(1)!!.scope)
        assertTrue(r.canOperate(b,1))
        assertNull(r.reserve(1))
    }
    @Test fun loggedOutRetirementRequiresExactIdentityAndDisconnectedSlot() {
        val r=registry()
        val a=r.reserve(1)!!.scope
        val b=r.reserve(1)!!.scope
        assertTrue(r.verifyIdentity(a,42,1))
        assertTrue(r.verifyIdentity(b,43,1))
        val proof=CommercialLogoutProof(a,42)
        assertFalse(r.releaseLoggedOut(proof,1){error("Active identity")})
        r.disconnect(a)
        val before=r.snapshot()
        assertFalse(r.releaseLoggedOut(proof.copy(accountId=43),1){error("Wrong identity")})
        assertFalse(r.releaseLoggedOut(proof,100){error("Expired lease")})
        assertFalse(r.releaseLoggedOut(proof,1){false})
        assertEquals(before,r.snapshot())
        assertTrue(r.releaseLoggedOut(proof,1){true})
        assertFalse(r.canStart(a,1))
        assertFalse(r.releaseLoggedOut(proof,1){true})
        assertTrue(r.canOperate(b,1))
        assertNotEquals(a,r.reserve(1)!!.scope)
    }
    @Test fun explicitFeatureMaskFailClosed() {
        assertTrue(FeaturePolicy.allows(1,PostingFeature.TEXT))
        assertFalse(FeaturePolicy.allows(1,PostingFeature.MEDIA))
        assertTrue(FeaturePolicy.allows(31,PostingFeature.WEEKLY))
        assertFalse(FeaturePolicy.allows(32,PostingFeature.TEXT))
        assertFalse(FeaturePolicy.allows(-1,PostingFeature.TEXT))
    }
}
