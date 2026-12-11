package com.nativeautoposter.pro.nativeengine

import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class OwnerPostRulesTest {
    private val initial=OwnerPostRecord(UUID.randomUUID(),42,-100,OwnerPostState.IN_FLIGHT)
    @Test fun blankAndOversizeAreRejected(){
        assertFalse(OwnerPostRules.validText("  "))
        assertFalse(OwnerPostRules.validText("a".repeat(4097)))
        assertFalse(OwnerPostRules.validText("x\u0000"))
        assertTrue(OwnerPostRules.validText("পরীক্ষা"))
    }
    @Test fun unresolvedAttemptSurvivesRoundTripAndBlocksAnother(){
        val restored=OwnerPostRules.decode(OwnerPostRules.encode(initial))
        assertEquals(initial,restored)
        assertFalse(OwnerPostRules.canStart(restored))
    }
    @Test fun onlyExactReceiptCanFinish(){
        assertTrue(runCatching{OwnerPostRules.finish(initial,UUID.randomUUID(),42,-100,OwnerPostState.SENT,1)}.isFailure)
        assertTrue(runCatching{OwnerPostRules.finish(initial,initial.attempt,43,-100,OwnerPostState.SENT,1)}.isFailure)
        assertTrue(runCatching{OwnerPostRules.finish(initial,initial.attempt,42,-101,OwnerPostState.SENT,1)}.isFailure)
        val sent=OwnerPostRules.finish(initial,initial.attempt,42,-100,OwnerPostState.SENT,5)
        assertEquals(5L,sent.messageId)
        assertTrue(OwnerPostRules.canStart(sent))
        assertTrue(runCatching{OwnerPostRules.finish(sent,initial.attempt,42,-100,OwnerPostState.FAILED,0)}.isFailure)
    }
    @Test fun invalidStoredStateRejected(){
        assertTrue(runCatching{OwnerPostRules.decode(OwnerPostRules.encode(initial)+byteArrayOf(0))}.isFailure)
        assertTrue(runCatching{initial.copy(state=OwnerPostState.SENT)}.isFailure)
    }
    @Test fun onceScheduleBoundsAndDistinctReceipt() {
        val now=1800000000L
        assertFalse(OwnerPostRules.validSchedule(now+299,now))
        assertTrue(OwnerPostRules.validSchedule(now+300,now))
        assertTrue(OwnerPostRules.validSchedule(now+604800,now))
        assertFalse(OwnerPostRules.validSchedule(now+604801,now))
        assertFalse(OwnerPostRules.validSchedule(now,Long.MAX_VALUE))
        assertFalse(OwnerPostRules.validSchedule(Int.MAX_VALUE.toLong()+1,now))
        assertFalse(OwnerPostRules.validSchedule(now,0))
        assertFalse(OwnerPostRules.validSchedule(now,now+300))
        val pending=initial.copy(scheduledAt=(now+600).toInt())
        val accepted=OwnerPostRules.finish(pending,pending.attempt,42,-100,OwnerPostState.SCHEDULED,8)
        assertEquals(accepted,OwnerPostRules.decode(OwnerPostRules.encode(accepted)))
        assertTrue(runCatching{OwnerPostRules.finish(pending,pending.attempt,42,-100,OwnerPostState.SENT,8)}.isFailure)
    }
    @Test fun previousJournalFormatRemainsReadable() {
        assertEquals(initial,OwnerPostRules.decode(OwnerPostRules.encode(initial).copyOf(48)))
    }
}
