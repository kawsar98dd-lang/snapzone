package com.nativeautoposter.pro.nativeengine

import java.time.*
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class CalendarReviewRulesTest{
    private val now=Instant.parse("2026-12-11T02:00:00Z").epochSecond
    private val scope=AccountScope(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID())
    private val plan=HybridPlan(UUID.randomUUID(),scope,42,-100,HybridCadence.DAILY,null,LocalTime.of(9,0),ZoneId.of("Asia/Dhaka"),1,false,now+604800,now+3600)
    @Test fun reminderOnlyOneFutureOccurrence(){
        val d=HybridDraftRules.create(plan)
        assertEquals(now+3600,CalendarReviewRules.due(d,now,0))
        assertNull(CalendarReviewRules.due(d,now,now+3600))
        assertNull(CalendarReviewRules.due(d,now+3601,0))
        assertNull(CalendarReviewRules.due(HybridDraftRules.transition(d,1,HybridDraftState.PAUSED),now,0))
        assertNull(CalendarReviewRules.due(d.copy(plan=plan.copy(startAt=1)),now,0))
        assertNull(HybridSchedulerRules.next(d.plan,now))
        val later=plan.copy(startAt=now+90000)
        assertEquals(now+90000,HybridSchedulerRules.nextCalendarDate(later,now))
    }
    @Test fun weeklyAndLegacyCodec(){
        val d=HybridDraftRules.create(plan.copy(cadence=HybridCadence.WEEKLY,weekday=DayOfWeek.FRIDAY))
        assertEquals(now+3600,CalendarReviewRules.due(d,now,0))
        val bytes=HybridDraftCodec.encode(d)
        assertEquals(d,HybridDraftCodec.decode(scope,42,bytes))
        assertEquals(1L,HybridDraftCodec.decode(scope,42,bytes.copyOf(bytes.size-8)).plan.startAt)
    }
    @Test fun remindersRejectRemovedClosingAndMismatchedSlots(){
        val slot=AccountSlot(scope,SlotPhase.VERIFIED,42)
        val registry=RegistryState(SlotPolicy(scope.customer,scope.license,1,5,100,true),listOf(slot))
        assertTrue(CalendarReviewRules.matchesSlot(registry,scope,42))
        assertFalse(CalendarReviewRules.matchesSlot(registry,scope,43))
        assertFalse(CalendarReviewRules.matchesSlot(registry,scope.copy(slot=UUID.randomUUID()),42))
        assertFalse(CalendarReviewRules.matchesSlot(RegistryState(),scope,42))
        assertFalse(CalendarReviewRules.matchesSlot(registry.copy(slots=listOf(slot.copy(phase=SlotPhase.CLOSING))),scope,42))
        assertFalse(CalendarReviewRules.matchesSlot(registry.copy(lastPolicy=null),scope,42))
        assertFalse(CalendarReviewRules.matchesSlot(registry.copy(lastPolicy=registry.lastPolicy!!.copy(enabled=false)),scope,42))
        val prior=(1L..5L).map{AccountSlot(scope.copy(slot=UUID.randomUUID()),SlotPhase.VERIFIED,it)}
        assertFalse(CalendarReviewRules.matchesSlot(registry.copy(slots=prior+slot),scope,42))
    }
    @Test fun weeklyReminderDoesNotExpireAtSevenDaySendBoundary(){
        val first=now+3600
        val p=plan.copy(cadence=HybridCadence.WEEKLY,weekday=DayOfWeek.FRIDAY,endAt=first+14*86400L)
        val near=first-60
        assertNull(HybridSchedulerRules.nextCalendarDate(p,near))
        assertEquals(first+7*86400L,CalendarReviewRules.nextReviewDate(p,near))
        assertNull(CalendarReviewRules.due(HybridDraftRules.create(p),near,0))
        assertNull(CalendarReviewRules.nextReviewDate(p,p.endAt))
    }
    @Test fun explicitGroupAuthorizationAndSingleTextOnly(){
        val p=LiveDestinationPermission(-100,42,DestinationAssessment(DestinationPermissionState.AVAILABLE,ContentPermissions(text=true)))
        assertTrue(GroupSinglePostRules.permits(p,42,-100,true,CommercialOperation.TEXT))
        assertFalse(GroupSinglePostRules.permits(p,42,-100,false,CommercialOperation.TEXT))
        assertFalse(GroupSinglePostRules.permits(p,42,-101,true,CommercialOperation.TEXT))
        assertFalse(GroupSinglePostRules.permits(p,43,-100,true,CommercialOperation.TEXT))
        assertFalse(GroupSinglePostRules.permits(p,42,-100,true,CommercialOperation.ONCE_TEXT))
        assertFalse(GroupSinglePostRules.permits(p,42,-100,true,CommercialOperation.PHOTO))
        assertFalse(GroupSinglePostRules.permits(p.copy(ownedChannel=true),42,-100,true,CommercialOperation.TEXT))
        assertFalse(GroupSinglePostRules.permits(p.copy(assessment=DestinationAssessment(DestinationPermissionState.DENIED)),42,-100,true,CommercialOperation.TEXT))
    }
}
