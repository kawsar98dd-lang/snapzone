package com.nativeautoposter.pro.nativeengine

import java.time.Instant
import java.time.LocalDateTime

/** Calendar review only; never an authorization or an automatic send. */
internal object CalendarReviewRules{
    const val WINDOW_SECONDS=7200L
    private const val MIN_LEAD_SECONDS=300L
    // Reminder plans are created for at most 30 days. Unlike Telegram send
    // admission, the next review must not disappear merely because it is >7 days away.
    fun nextReviewDate(plan:HybridPlan,now:Long):Long?{
        if(plan.startAt<=1L||now !in 1..Int.MAX_VALUE.toLong()||now>=plan.endAt)return null
        val today=Instant.ofEpochSecond(now).atZone(plan.zone).toLocalDate()
        for(i in 0L..32L){
            val date=today.plusDays(i)
            if(plan.weekday!=null&&date.dayOfWeek!=plan.weekday)continue
            val local=LocalDateTime.of(date,plan.time)
            val offset=plan.zone.rules.getValidOffsets(local).singleOrNull()?:continue
            val at=local.toEpochSecond(offset)
            if(at in plan.startAt..plan.endAt&&at-now>=MIN_LEAD_SECONDS)return at
        }
        return null
    }
    fun matchesSlot(registry:RegistryState,scope:AccountScope,account:Long):Boolean {
        // Saved policy is not a live lease. Reject known disabled or parked slots;
        // never interpret persisted monotonic expiration as valid after reboot.
        val policy=registry.lastPolicy?:return false
        val index=registry.slots.indexOfFirst{it.scope==scope}
        return policy.enabled&&policy.customer==scope.customer&&policy.license==scope.license&&
            account>0&&index in 0 until policy.limit&&registry.slots[index].let{it.phase==SlotPhase.VERIFIED&&it.providerId==account}
    }
    fun due(draft:HybridDraft,now:Long,lastNotified:Long):Long?{
        if(draft.state!=HybridDraftState.DRAFT)return null
        val at=nextReviewDate(draft.plan,now)?:return null
        return at.takeIf{it>lastNotified&&it-now in MIN_LEAD_SECONDS..WINDOW_SECONDS}
    }
}
