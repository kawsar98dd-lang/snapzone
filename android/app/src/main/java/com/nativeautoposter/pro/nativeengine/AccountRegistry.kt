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

/** One owner instance per tenant/license. Synchronized admission counts pending and closing slots.
 * Insertion order is stable; downgrade parks excess slots, never deletes them.
 * Durable encrypted registry, trusted lease verification and provider receipts are later gates.
 */
internal class AccountRegistry(private val customer: UUID, private val license: UUID) {
    private val slots = LinkedHashMap<UUID, AccountSlot>()
    private var policy: SlotPolicy? = null

    @Synchronized fun applyPolicy(next: SlotPolicy): Boolean {
        if (next.customer != customer || next.license != license) return false
        val old = policy
        if (old != null && (next.revision < old.revision ||
                (next.revision == old.revision && next != old))) return false
        policy = next
        return true
    }
    private fun effectiveLimit(now: Long): Int {
        val p = policy ?: return 0
        return if (now >= 0 && p.enabled && now < p.expiresAt) p.limit else 0
    }
    @Synchronized fun reserve(now: Long): AccountSlot? {
        if (slots.size >= effectiveLimit(now)) return null
        val scope = AccountScope(customer, license, UUID.randomUUID())
        val slot = AccountSlot(scope, SlotPhase.RESERVED)
        slots[scope.slot] = slot
        return slot
    }
    private fun owns(scope: AccountScope): Boolean = scope.customer == customer && scope.license == license
    @Synchronized fun snapshot(): List<AccountSlot> = slots.values.toList()
    @Synchronized fun canOperate(scope: AccountScope, now: Long): Boolean {
        if (!owns(scope)) return false
        val index = slots.keys.indexOf(scope.slot)
        return index >= 0 && index < effectiveLimit(now) && slots[scope.slot]?.phase == SlotPhase.VERIFIED
    }
    /** Called only after a verified provider GetMe receipt in future adapter. */
    @Synchronized fun verifyIdentity(scope: AccountScope, providerId: Long, now: Long): Boolean {
        if (!owns(scope) || providerId <= 0) return false
        val slot = slots[scope.slot] ?: return false
        if (slot.phase != SlotPhase.RESERVED || slots.keys.indexOf(scope.slot) >= effectiveLimit(now)) return false
        if (slots.values.any { it.providerId == providerId }) return false
        slots[scope.slot] = slot.copy(phase = SlotPhase.VERIFIED, providerId = providerId)
        return true
    }
    /** Safe close/logout must remain possible even if a license expires. */
    @Synchronized fun beginClose(scope: AccountScope): Boolean {
        if (!owns(scope)) return false
        val slot = slots[scope.slot] ?: return false
        if (slot.phase == SlotPhase.CLOSING) return false
        slots[scope.slot] = slot.copy(phase = SlotPhase.CLOSING)
        return true
    }
    /** Model transition only: caller must prove provider closure and safe local cleanup.
     * No timeout-based release, no session file deletion here.
     */
    @Synchronized fun confirmClosed(scope: AccountScope): Boolean {
        if (!owns(scope) || slots[scope.slot]?.phase != SlotPhase.CLOSING) return false
        slots.remove(scope.slot)
        return true
    }
}
