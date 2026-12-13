package com.nativeautoposter.pro.nativeengine

import java.util.UUID

/** Foundation model only. The caller must authenticate a signed lease before supplying policy.
 * No network, Telegram credentials, session opening or production authorization is implemented here.
 */
internal data class AccountScope(val customer: UUID, val license: UUID, val slot: UUID) {
    fun namespace(): String = "$customer/$license/$slot"
}
internal enum class SlotPhase { RESERVED, VERIFIED, CLOSING }
internal data class AccountSlot(val scope: AccountScope, val phase: SlotPhase, val providerId: Long? = null)
internal data class SlotPolicy(val customer: UUID, val license: UUID, val revision: Long,
    val limit: Int, val expiresAt: Long, val enabled: Boolean) {
    init {
        require(revision > 0 && limit in setOf(5, 10, 15, 20, 30) && expiresAt > 0)
    }
}
internal enum class PostingFeature(val bit: Int) { TEXT(1), MEDIA(2), ONCE(4), DAILY(8), WEEKLY(16) }
internal object FeaturePolicy {
    fun allows(mask: Int, feature: PostingFeature): Boolean =
        mask in 0..31 && (mask and feature.bit) == feature.bit
}

/** One process owner per tenant/license. Persistence commits before in-memory mutation.
 * Restored identity and lease metadata are not live authorization. A fresh verified policy
 * and a new provider identity receipt are required after restart.
 */
internal class AccountRegistry(private val customer: UUID, private val license: UUID,
                               private val store: RegistryStore? = null) {
    private var saved = (store?.load() ?: RegistryState()).also { RegistryCodec.validate(customer, license, it) }
    private var activePolicy: SlotPolicy? = null
    private val currentIdentities = mutableSetOf<UUID>()
    private var poisoned = false

    private fun commit(next: RegistryState) {
        check(!poisoned) { "STORAGE" }
        RegistryCodec.validate(customer, license, next)
        try { store?.replace(saved, next) }
        catch (e: Exception) {
            poisoned = true
            activePolicy = null
            currentIdentities.clear()
            throw e
        }
        saved = next
    }
    @Synchronized fun applyPolicy(next: SlotPolicy): Boolean {
        if (poisoned || next.customer != customer || next.license != license) return false
        val old = saved.lastPolicy
        if (old != null && (next.revision < old.revision ||
                (next.revision == old.revision && next != old))) return false
        if (old != next) commit(saved.copy(lastPolicy=next))
        activePolicy = next
        return true
    }
    /** Commercial lease issuance must strictly advance even after restart or invalidation. */
    @Synchronized fun applyFreshPolicy(next: SlotPolicy): Boolean {
        if (poisoned || next.customer != customer || next.license != license ||
            next.revision <= (saved.lastPolicy?.revision ?: 0L)) return false
        return applyPolicy(next)
    }
    private fun effectiveLimit(now: Long): Int {
        val p = activePolicy ?: return 0
        return if (!poisoned && now >= 0 && p.enabled && now < p.expiresAt) p.limit else 0
    }
    @Synchronized fun reserve(now: Long): AccountSlot? {
        if (saved.slots.size >= effectiveLimit(now)) return null
        val scope = AccountScope(customer, license, UUID.randomUUID())
        val slot = AccountSlot(scope, SlotPhase.RESERVED)
        commit(saved.copy(slots=saved.slots + slot))
        return slot
    }
    /** Release only a never-initialized reservation. No session or data deletion.
     * The trusted adapter checks absence of native storage/key under exclusive admission. */
    @Synchronized fun releaseUnused(scope:AccountScope,now:Long,neverInitialized:()->Boolean):Boolean {
        if(!canStart(scope,now))return false
        val slot=saved.slots.firstOrNull{it.scope==scope}?:return false
        if(slot.phase!=SlotPhase.RESERVED||slot.providerId!=null||scope.slot in currentIdentities)return false
        if(!neverInitialized())return false
        commit(saved.copy(slots=saved.slots.filterNot{it.scope==scope}))
        return true
    }
    /** Only after an explicit logout and provider Closed receipt, with no unresolved post.
     * Keep every old file and key in its original namespace; a new reservation has a new UUID. */
    @Synchronized fun releaseLoggedOut(proof:CommercialLogoutProof,now:Long,storageVerified:()->Boolean):Boolean {
        val scope=proof.scope
        if(!canStart(scope,now)||scope.slot in currentIdentities)return false
        val slot=saved.slots.firstOrNull{it.scope==scope}?:return false
        if(slot.phase!=SlotPhase.VERIFIED||slot.providerId!=proof.accountId||!storageVerified())return false
        commit(saved.copy(slots=saved.slots.filterNot{it.scope==scope}))
        return true
    }
    private fun owns(scope: AccountScope): Boolean = scope.customer == customer && scope.license == license
    @Synchronized fun snapshot(): List<AccountSlot> = saved.slots.toList()
    /** Admission check before native session startup; no identity receipt needed yet.
     * Must be rechecked before sending credentials and after any suspension/expiry. */
    @Synchronized fun canStart(scope:AccountScope,now:Long):Boolean {
        if(!owns(scope))return false
        val index=saved.slots.indexOfFirst{it.scope==scope}
        return index>=0&&index<effectiveLimit(now)&&saved.slots[index].phase!=SlotPhase.CLOSING
    }
    @Synchronized fun canOperate(scope: AccountScope, now: Long): Boolean {
        if (!owns(scope)) return false
        val index = saved.slots.indexOfFirst { it.scope == scope }
        return index >= 0 && index < effectiveLimit(now) &&
            saved.slots[index].phase == SlotPhase.VERIFIED && scope.slot in currentIdentities
    }
    /** Only the future authenticated provider adapter may invoke this with a GetMe receipt. */
    @Synchronized fun verifyIdentity(scope: AccountScope, providerId: Long, now: Long): Boolean {
        if (!owns(scope) || providerId <= 0) return false
        val index = saved.slots.indexOfFirst { it.scope == scope }
        if (index < 0 || index >= effectiveLimit(now)) return false
        val slot = saved.slots[index]
        if (slot.phase == SlotPhase.CLOSING) return false
        if (slot.providerId != null && slot.providerId != providerId) return false
        if (saved.slots.any { it.scope != scope && it.providerId == providerId }) return false
        if (slot.phase == SlotPhase.RESERVED) commit(saved.copy(slots=saved.slots.map {
            if (it.scope == scope) it.copy(phase=SlotPhase.VERIFIED, providerId=providerId) else it
        }))
        currentIdentities.add(scope.slot)
        return true
    }
    /** Closing a connection is not deleting a slot. Invalidate only process-local identity. */
    @Synchronized fun disconnect(scope:AccountScope) {
        if(owns(scope))currentIdentities.remove(scope.slot)
    }
    /** Expired licenses may still safely close; poisoned storage needs explicit recovery. */
    @Synchronized fun beginClose(scope: AccountScope): Boolean {
        if (poisoned || !owns(scope)) return false
        val slot = saved.slots.firstOrNull { it.scope == scope } ?: return false
        if (slot.phase == SlotPhase.CLOSING) return false
        commit(saved.copy(slots=saved.slots.map { if (it.scope == scope) it.copy(phase=SlotPhase.CLOSING) else it }))
        currentIdentities.remove(scope.slot)
        return true
    }
    /** Requires verified provider closure and safe cleanup; never call on timeout alone. */
    @Synchronized fun confirmClosed(scope: AccountScope): Boolean {
        if (poisoned || !owns(scope) || saved.slots.none { it.scope == scope && it.phase == SlotPhase.CLOSING }) return false
        commit(saved.copy(slots=saved.slots.filterNot { it.scope == scope }))
        currentIdentities.remove(scope.slot)
        return true
    }
}
