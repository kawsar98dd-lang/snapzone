package com.nativeautoposter.pro.nativeengine

import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class OwnerSchedulePlannerTest {
    private val dhaka=ZoneId.of("Asia/Dhaka")
    private val now=Instant.parse("2026-12-10T14:00:00Z").epochSecond
    @Test fun dailyNextDateRespectsMinimumLeadTime() {
        assertEquals("2026-12-11 20:01",OwnerSchedulePlanner.display(OwnerSchedulePlanner.next("20:01",null,now,dhaka)!!,dhaka))
        assertEquals("2026-12-10 20:05",OwnerSchedulePlanner.display(OwnerSchedulePlanner.next("20:05",null,now,dhaka)!!,dhaka))
        assertNull(OwnerSchedulePlanner.next("24:00",null,now,dhaka))
    }
    @Test fun weeklyNextSelectedDayWithinHorizon() {
        val at=OwnerSchedulePlanner.next("09:00",DayOfWeek.FRIDAY,now,dhaka)!!
        assertEquals("2026-12-11 09:00",OwnerSchedulePlanner.display(at,dhaka))
        assertNull(OwnerSchedulePlanner.next("20:03",DayOfWeek.THURSDAY,now,dhaka))
    }
    @Test fun nextDateIsOneOccurrenceOnly(){
        assertEquals("2026-12-11 20:01",OwnerSchedulePlanner.nextDate("20:01",null,now,dhaka))
        assertEquals("2026-12-11 09:00",OwnerSchedulePlanner.nextDate("09:00",DayOfWeek.FRIDAY,now,dhaka))
        assertNull(OwnerSchedulePlanner.nextDate("20:03",DayOfWeek.THURSDAY,now,dhaka))
        assertNull(OwnerSchedulePlanner.nextDate("25:00",null,now,dhaka))
    }
    @Test fun invalidDatesAndAmbiguousTimesRejected() {
        val ny=ZoneId.of("America/New_York")
        assertNull(OwnerSchedulePlanner.parseOnce("2026-03-08 02:30",ny))
        assertNull(OwnerSchedulePlanner.parseOnce("2026-11-01 01:30",ny))
        assertNull(OwnerSchedulePlanner.parseOnce("2026-02-30 12:00",dhaka))
        assertNotNull(OwnerSchedulePlanner.parseOnce("2026-12-10 20:05",dhaka))
    }
    @Test fun onceSuggestionRoundsUpAndNeverSilentlyMovesAmbiguousTime(){
        assertEquals("2026-12-10 20:16",OwnerSchedulePlanner.suggestedOnce(now+1,15,dhaka))
        assertEquals("2026-12-10 20:05",OwnerSchedulePlanner.suggestedOnce(now,5,dhaka))
        assertNull(OwnerSchedulePlanner.suggestedOnce(now,4,dhaka))
        assertNull(OwnerSchedulePlanner.suggestedOnce(Long.MAX_VALUE,15,dhaka))
        val ny=ZoneId.of("America/New_York")
        val before=Instant.parse("2026-11-01T05:15:00Z").epochSecond
        assertNull(OwnerSchedulePlanner.suggestedOnce(before,15,ny))
    }
    @Test fun idleCloseNeverInterruptsAuthOrAnOperation() {
        for(stage in AuthStage.entries)
            assertEquals(stage==AuthStage.READY,OwnerIdlePolicy.mayClose(stage,false,false,false,false))
        assertFalse(OwnerIdlePolicy.mayClose(AuthStage.READY,true,false,false,false))
        assertFalse(OwnerIdlePolicy.mayClose(AuthStage.READY,false,true,false,false))
        assertFalse(OwnerIdlePolicy.mayClose(AuthStage.READY,false,false,true,false))
        assertFalse(OwnerIdlePolicy.mayClose(AuthStage.READY,false,false,false,true))
    }
}
