package com.nativeautoposter.pro.nativeengine

import java.util.UUID

/** Global package accounting, with device-local management only. */
internal data class ProjectSlotRow(val id: String, val device: String, val state: String)
internal data class ProjectSlotSnapshot private constructor(
    val limit: Int, val used: Int, val available: Int, val local: List<ProjectSlotRow>
) {
    companion object {
        private fun canonicalUuid(value: String): Boolean =
            runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)

        fun validate(expectedDevice: String, expectedLimit: Int, limit: Int,
                     used: Int, available: Int, rows: List<ProjectSlotRow>): ProjectSlotSnapshot {
            require(canonicalUuid(expectedDevice))
            require(limit in setOf(5, 10, 15, 20, 30) && limit == expectedLimit)
            require(used in 0..30 && rows.size == used && available == (limit - used).coerceAtLeast(0))
            require(rows.map { it.id }.toSet().size == rows.size)
            require(rows.all { canonicalUuid(it.id) && canonicalUuid(it.device) &&
                it.state in setOf("available", "blocked", "release-pending") })
            return ProjectSlotSnapshot(limit, used, available, rows.filter { it.device == expectedDevice })
        }
    }
}

/** UI receipt belongs to one foreground interval and signed entitlement revision.
 * The server remains authoritative for all allocation and admission decisions. */
internal data class ProjectSlotView(val snapshot:ProjectSlotSnapshot,val epoch:Long,val revision:Long){
    init { require(epoch>0&&epoch%2L==1L&&revision>0) }
    fun validFor(currentEpoch:Long,currentRevision:Long,currentLimit:Int):Boolean =
        epoch==currentEpoch&&revision==currentRevision&&snapshot.limit==currentLimit
    fun canAllocate():Boolean = snapshot.available>0
}
