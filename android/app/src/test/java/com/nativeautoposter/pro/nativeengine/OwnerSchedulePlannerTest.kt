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
    @Test fun invalidDatesAndAmbiguousTimesRejected() {
        val ny=ZoneId.of("America/New_York")
        assertNull(OwnerSchedulePlanner.parseOnce("2026-03-08 02:30",ny))
        assertNull(OwnerSchedulePlanner.parseOnce("2026-11-01 01:30",ny))
        assertNull(OwnerSchedulePlanner.parseOnce("2026-02-30 12:00",dhaka))
        assertNotNull(OwnerSchedulePlanner.parseOnce("2026-12-10 20:05",dhaka))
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
