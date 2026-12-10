package com.nativeautoposter.pro.nativeengine

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.UUID

internal data class RegistryState(val lastPolicy: SlotPolicy? = null, val slots: List<AccountSlot> = emptyList())

/** CAS persistence contract. A stale writer must never replace a newer registry. */
internal interface RegistryStore {
    fun load(): RegistryState
    fun replace(expected: RegistryState, next: RegistryState)
}

internal object RegistryCodec {
    private const val MAGIC = 0x4e415032
    const val MAX_BYTES = 2048
    private fun DataOutputStream.uuid(id: UUID) { writeLong(id.mostSignificantBits); writeLong(id.leastSignificantBits) }
    private fun DataInputStream.uuid() = UUID(readLong(), readLong())

    fun validate(customer: UUID, license: UUID, state: RegistryState) {
        require(state.slots.size <= 30)
        val policy = state.lastPolicy
        require(policy == null || (policy.customer == customer && policy.license == license))
        require(state.slots.isEmpty() || policy != null)
        require(state.slots.map { it.scope.slot }.distinct().size == state.slots.size)
        val identities = state.slots.mapNotNull { it.providerId }
        require(identities.all { it > 0 } && identities.distinct().size == identities.size)
        for (slot in state.slots) {
            require(slot.scope.customer == customer && slot.scope.license == license)
            require(slot.phase != SlotPhase.RESERVED || slot.providerId == null)
            require(slot.phase != SlotPhase.VERIFIED || slot.providerId != null)
        }
    }
    fun encode(customer: UUID, license: UUID, state: RegistryState): ByteArray {
        validate(customer, license, state)
        val output = ByteArrayOutputStream()
        DataOutputStream(output).use { out ->
            out.writeInt(MAGIC); out.uuid(customer); out.uuid(license)
            val policy = state.lastPolicy
            out.writeBoolean(policy != null)
            if (policy != null) {
                out.writeLong(policy.revision); out.writeInt(policy.limit)
                out.writeLong(policy.expiresAt); out.writeBoolean(policy.enabled)
            }
            out.writeInt(state.slots.size)
            for (slot in state.slots) {
                out.uuid(slot.scope.slot)
                out.writeByte(when(slot.phase) { SlotPhase.RESERVED -> 0; SlotPhase.VERIFIED -> 1; SlotPhase.CLOSING -> 2 })
                out.writeLong(slot.providerId ?: 0L)
            }
        }
        return output.toByteArray().also { require(it.size <= MAX_BYTES) }
    }
    fun decode(customer: UUID, license: UUID, bytes: ByteArray): RegistryState {
        require(bytes.size in 1..MAX_BYTES)
        DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            require(input.readInt() == MAGIC && input.uuid() == customer && input.uuid() == license)
            val policy = if (input.readBoolean()) SlotPolicy(customer, license, input.readLong(), input.readInt(), input.readLong(), input.readBoolean()) else null
            val count = input.readInt()
            require(count in 0..30)
            val slots = List(count) {
                val scope = AccountScope(customer, license, input.uuid())
                val phase = when(input.readUnsignedByte()) { 0 -> SlotPhase.RESERVED; 1 -> SlotPhase.VERIFIED; 2 -> SlotPhase.CLOSING; else -> error("STORAGE") }
                val id = input.readLong().also { require(it >= 0) }.takeIf { it != 0L }
                AccountSlot(scope, phase, id)
            }
            require(input.read() == -1)
            return RegistryState(policy, slots).also { validate(customer, license, it) }
        }
    }
}
