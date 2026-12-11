package com.nativeautoposter.pro.nativeengine

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID

/** Pure planning and admission only. No Android worker or provider I/O. */
internal enum class HybridCadence { DAILY, WEEKLY }
internal enum class HybridContent { TEXT, PHOTO, VIDEO, FORWARD }
internal data class HybridPlan(
    val id:UUID,val scope:AccountScope,val accountId:Long,val chatId:Long,
    val cadence:HybridCadence,val weekday:DayOfWeek?,val time:LocalTime,val zone:ZoneId,
    val revision:Long,val enabled:Boolean,val endAt:Long,val startAt:Long=1L
){
    init{
        require(accountId>0&&chatId!=0L&&revision>0&&endAt in 1..Int.MAX_VALUE.toLong())
        require((cadence==HybridCadence.WEEKLY)==(weekday!=null))
        require(time.second==0&&time.nano==0&&startAt in 1..endAt)
    }
}
internal enum class HybridDecision { WAIT, REVIEW, ELIGIBLE }
internal object HybridSchedulerRules{
    /** One future occurrence only; no catch-up sends, no silent DST shifts. */
    fun next(plan:HybridPlan,now:Long):Long?{
        if(!plan.enabled)return null
        return nextCalendarDate(plan,now)
    }
    /** Calendar-only calculation never authorizes a send. */
    fun nextCalendarDate(plan:HybridPlan,now:Long):Long?{
        if(now !in 1..Int.MAX_VALUE.toLong()||now>=plan.endAt)return null
        val today=Instant.ofEpochSecond(now).atZone(plan.zone).toLocalDate()
        for(i in 0L..7L){
            val date=today.plusDays(i)
            if(plan.weekday!=null&&date.dayOfWeek!=plan.weekday)continue
            val local=LocalDateTime.of(date,plan.time)
            val offset=plan.zone.rules.getValidOffsets(local).singleOrNull()?:continue
            val at=local.toEpochSecond(offset)
            if(at in plan.startAt..plan.endAt&&OwnerPostRules.validSchedule(at,now))return at
        }
        return null
    }
    /** Explicitly supplied, verified consent/authorization facts; never inferred
     * from membership. No execution is authorized solely by this model. */
    fun decide(plan:HybridPlan,expectedRevision:Long,scope:AccountScope,
        permission:LiveDestinationPermission?,groupAutomationAllowed:Boolean,
        currentLease:Boolean,featureMask:Int,kind:HybridContent,
        pendingOrUncertain:Boolean,online:Boolean,now:Long):HybridDecision{
        if(!plan.enabled||plan.revision!=expectedRevision||plan.scope!=scope||
            !groupAutomationAllowed||!currentLease||pendingOrUncertain||
            permission==null||permission.accountId!=plan.accountId||permission.chatId!=plan.chatId||
            permission.assessment.state!=DestinationPermissionState.AVAILABLE)return HybridDecision.REVIEW
        val cadence=if(plan.cadence==HybridCadence.DAILY)PostingFeature.DAILY else PostingFeature.WEEKLY
        val content=permission.assessment.content
        val allowed=when(kind){
            HybridContent.TEXT->content.text&&FeaturePolicy.allows(featureMask,PostingFeature.TEXT)
            HybridContent.PHOTO->content.photo&&FeaturePolicy.allows(featureMask,PostingFeature.MEDIA)
            HybridContent.VIDEO->content.video&&FeaturePolicy.allows(featureMask,PostingFeature.MEDIA)
            // Forward requires separate provider content and attribution checks.
            HybridContent.FORWARD->false
        }
        if(!allowed||!FeaturePolicy.allows(featureMask,cadence)||!FeaturePolicy.allows(featureMask,PostingFeature.ONCE))return HybridDecision.REVIEW
        if(!online||next(plan,now)==null)return HybridDecision.WAIT
        return HybridDecision.ELIGIBLE
    }
}
