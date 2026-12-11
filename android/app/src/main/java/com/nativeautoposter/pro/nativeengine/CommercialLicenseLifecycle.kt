package com.nativeautoposter.pro.nativeengine

internal enum class EnrollmentPhase { NEW, PENDING, BOUND }
internal data class CommercialLeaseView(val limit:Int,val featureMask:Int,val expiresAt:Long,
    val secondsRemaining:Long,val allocated:Int) {
    init {
        require(limit in setOf(5,10,15,20,30)&&featureMask in 0..31&&expiresAt>0&&secondsRemaining in 1..86400&&allocated in 0..30)
    }
}
internal data class CommercialLicenseStatus(val phase:EnrollmentPhase,val lease:CommercialLeaseView?=null) {
    init { require(phase==EnrollmentPhase.BOUND||lease==null) }
}
/** Foreground only, no exact alarms, background polling or wake locks.
 * Refresh at most once per 12h for a normal 24h lease, with a bounded
 * 5-minute cooldown on unsuccessful attempts and short expiry. */
internal object CommercialRenewalRules {
    const val RETRY_MS=300_000L
    const val MAX_INTERVAL_MS=43_200_000L
    fun nextDelay(status:CommercialLicenseStatus):Long? {
        if(status.phase!=EnrollmentPhase.BOUND)return null
        val remaining=status.lease?.secondsRemaining ?: return RETRY_MS
        return ((remaining-300L)*1000L).coerceIn(RETRY_MS,MAX_INTERVAL_MS)
    }
    /** Snapshot age uses the same monotonic clock as the verified lease. Reopening
     * a screen must not reset the refresh deadline to another twelve hours. */
    fun remainingDelay(status:CommercialLicenseStatus,ageMs:Long,cooldownMs:Long):Long? {
        require(ageMs>=0 && cooldownMs>=0)
        if(status.phase!=EnrollmentPhase.BOUND)return null
        val remaining=status.lease?.secondsRemaining ?: return cooldownMs
        val target=((remaining-300L)*1000L).coerceIn(0L,MAX_INTERVAL_MS)
        return maxOf(cooldownMs,(target-ageMs).coerceAtLeast(0L))
    }
    fun needsRefresh(status:CommercialLicenseStatus):Boolean =
        status.phase==EnrollmentPhase.BOUND && (status.lease?.secondsRemaining?:0L)<=300L
}
