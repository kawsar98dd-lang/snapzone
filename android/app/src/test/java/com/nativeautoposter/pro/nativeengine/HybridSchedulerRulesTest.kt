package com.nativeautoposter.pro.nativeengine
import java.time.*
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
class HybridSchedulerRulesTest{
    private val scope=AccountScope(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID())
    private val now=Instant.parse("2026-12-10T14:00:00Z").epochSecond
    private val plan=HybridPlan(UUID.randomUUID(),scope,42,-100,HybridCadence.DAILY,null,LocalTime.of(20,1),ZoneId.of("Asia/Dhaka"),1,true,now+604800)
    private val permission=LiveDestinationPermission(-100,42,DestinationAssessment(DestinationPermissionState.AVAILABLE,ContentPermissions(text=true)))
    @Test fun oneFutureDateNeverCatchup(){
        assertEquals(now+86460,HybridSchedulerRules.next(plan,now))
        assertNull(HybridSchedulerRules.next(plan.copy(enabled=false),now))
        assertNull(HybridSchedulerRules.next(plan.copy(endAt=now+60),now))
        val weekly=plan.copy(cadence=HybridCadence.WEEKLY,weekday=DayOfWeek.FRIDAY,time=LocalTime.of(9,0))
        assertEquals(Instant.parse("2026-12-11T03:00:00Z").epochSecond,HybridSchedulerRules.next(weekly,now))
    }
    @Test fun groupPermissionAndConsentIndependent(){
        fun decision(consent:Boolean=true,lease:Boolean=true,p:LiveDestinationPermission?=permission,revision:Long=1,mask:Int=13,pending:Boolean=false,online:Boolean=true,kind:HybridContent=HybridContent.TEXT)=
            HybridSchedulerRules.decide(plan,revision,scope,p,consent,lease,mask,kind,pending,online,now)
        assertEquals(HybridDecision.ELIGIBLE,decision())
        assertEquals(HybridDecision.REVIEW,decision(consent=false))
        assertEquals(HybridDecision.REVIEW,decision(lease=false))
        assertEquals(HybridDecision.REVIEW,decision(p=permission.copy(accountId=43)))
        assertEquals(HybridDecision.REVIEW,decision(p=permission.copy(chatId=-101)))
        assertEquals(HybridDecision.REVIEW,decision(revision=2))
        assertEquals(HybridDecision.REVIEW,decision(mask=5))
        assertEquals(HybridDecision.REVIEW,decision(pending=true))
        assertEquals(HybridDecision.REVIEW,decision(kind=HybridContent.PHOTO))
        assertEquals(HybridDecision.REVIEW,decision(kind=HybridContent.FORWARD))
        assertEquals(HybridDecision.WAIT,decision(online=false))
    }
}
