package com.nativeautoposter.pro.nativeengine

/** Reminder-only window; no automatic dispatch. A legacy draft must be edited
 * to provide its original first date. One notification per occurrence. */
internal object CalendarReviewRules{
    const val WINDOW_SECONDS=7200L
    fun matchesSlot(registry:RegistryState,scope:AccountScope,account:Long):Boolean =
        account>0&&registry.slots.any{it.scope==scope&&it.phase==SlotPhase.VERIFIED&&it.providerId==account}
    fun due(draft:HybridDraft,now:Long,lastNotified:Long):Long?{
        if(draft.state!=HybridDraftState.DRAFT||draft.plan.startAt<=1L)return null
        val at=HybridSchedulerRules.nextCalendarDate(draft.plan,now)?:return null
        return at.takeIf{it>lastNotified&&it-now in 300L..WINDOW_SECONDS}
    }
}
