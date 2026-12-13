package com.nativeautoposter.pro.nativeengine

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class OwnerScheduleControlTest {
    private val now=1800000000L
    private val row=OwnerScheduledRow(8,(now+600).toInt(),0)
    private val record=OwnerPostRecord(UUID.randomUUID(),42,-100,OwnerPostState.SCHEDULED,8,row.sendAt)
    @Test fun onlyExactOwnedReceiptCanQualify() {
        assertTrue(OwnerScheduleControl.eligible(42,-100,row,listOf(record),now))
        assertFalse(OwnerScheduleControl.eligible(43,-100,row,listOf(record),now))
        assertFalse(OwnerScheduleControl.eligible(42,-101,row,listOf(record),now))
        assertFalse(OwnerScheduleControl.eligible(42,-100,row.copy(messageId=9),listOf(record),now))
        assertFalse(OwnerScheduleControl.eligible(42,-100,row,emptyList(),now))
    }
    @Test fun refusesNearDeadlineRecurringAndChangedRows() {
        assertFalse(OwnerScheduleControl.eligible(42,-100,row,listOf(record),now+301))
        assertFalse(OwnerScheduleControl.eligible(42,-100,row.copy(repeatSeconds=86400),listOf(record),now))
        assertFalse(OwnerScheduleControl.same(row,row.copy(sendAt=row.sendAt+60)))
        assertTrue(OwnerScheduleControl.same(row,row.copy()))
    }
    @Test fun noKnownCollisionAndCompleteSnapshotRequired(){
        val other=row.copy(messageId=9,sendAt=row.sendAt+60)
        val snapshot=OwnerScheduledSnapshot(42,-100,listOf(row,other),false)
        assertTrue(OwnerScheduleControl.noTimeConflict(snapshot,row.messageId,row.sendAt))
        assertFalse(OwnerScheduleControl.noTimeConflict(snapshot,row.messageId,other.sendAt))
        assertFalse(OwnerScheduleControl.noTimeConflict(snapshot,null,row.sendAt))
        assertFalse(OwnerScheduleControl.noTimeConflict(snapshot.copy(partial=true),row.messageId,row.sendAt+120))
        assertTrue(OwnerScheduleControl.noTimeConflict(snapshot,null,row.sendAt+120))
    }
    @Test fun changeOutcomeNeedsCompleteMatchingProviderSnapshot() {
        val at=row.sendAt+600
        val changed=row.copy(sendAt=at)
        val after=OwnerScheduledSnapshot(42,-100,listOf(changed),false)
        assertEquals(ScheduleControlOutcome.UPDATED,OwnerScheduleControl.outcome(42,-100,row,at,after))
        assertEquals(ScheduleControlOutcome.UNCONFIRMED,OwnerScheduleControl.outcome(42,-100,row,at,after.copy(partial=true)))
        assertEquals(ScheduleControlOutcome.UNCONFIRMED,OwnerScheduleControl.outcome(43,-100,row,at,after))
        assertEquals(ScheduleControlOutcome.UNCONFIRMED,OwnerScheduleControl.outcome(42,-101,row,at,after))
        assertEquals(ScheduleControlOutcome.UNCONFIRMED,OwnerScheduleControl.outcome(42,-100,row,at,after.copy(rows=listOf(row))))
        assertEquals(ScheduleControlOutcome.UNCONFIRMED,OwnerScheduleControl.outcome(42,-100,row,at,after.copy(rows=listOf(changed,changed))))
        val empty=after.copy(rows=emptyList())
        assertEquals(ScheduleControlOutcome.CANCEL_ACKNOWLEDGED,OwnerScheduleControl.outcome(42,-100,row,null,empty))
        assertEquals(ScheduleControlOutcome.UNCONFIRMED,OwnerScheduleControl.outcome(42,-100,row,null,empty.copy(partial=true)))
        assertEquals(ScheduleControlOutcome.UNCONFIRMED,OwnerScheduleControl.outcome(42,-100,row,null,after))
    }
    @Test fun newTimeMustBeDifferentAndBounded() {
        assertFalse(OwnerScheduleControl.validNewTime(row,row.sendAt,now))
        assertFalse(OwnerScheduleControl.validNewTime(row,(now+299).toInt(),now))
        assertTrue(OwnerScheduleControl.validNewTime(row,(now+3600).toInt(),now))
    }
}
