package com.nativeautoposter.pro.nativeengine

import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class OwnerPostHistoryTest {
    private fun receipt(account:Long=42,state:OwnerPostState=OwnerPostState.NOT_DISPATCHED)=
        OwnerPostRecord(UUID.randomUUID(),account,-100,state)
    @Test fun boundedHistoryAndIdempotentArchive() {
        var history=emptyList<OwnerPostRecord>()
        repeat(65){history=OwnerPostHistory.archive(history,receipt())}
        assertEquals(50,history.size)
        assertEquals(history,OwnerPostHistory.archive(history,history.first()))
        assertEquals(history,OwnerPostHistory.decode(OwnerPostHistory.encode(history,42),42))
    }
    @Test fun rejectsForeignAccountAndUncertainAttempt() {
        val item=receipt()
        assertTrue(runCatching{OwnerPostHistory.archive(listOf(item),receipt(43))}.isFailure)
        assertTrue(runCatching{OwnerPostHistory.archive(emptyList(),receipt(state=OwnerPostState.IN_FLIGHT))}.isFailure)
        assertTrue(runCatching{OwnerPostHistory.decode(OwnerPostHistory.encode(listOf(item),42),43)}.isFailure)
        assertTrue(runCatching{OwnerPostHistory.encode(listOf(item,item),42)}.isFailure)
    }
    @Test fun interruptedArchiveAllowsOnlyIdenticalDuplicate() {
        val item=receipt()
        assertEquals(listOf(item),OwnerPostHistory.mergeCurrent(item,listOf(item),42))
        assertTrue(runCatching{OwnerPostHistory.mergeCurrent(item.copy(state=OwnerPostState.IN_FLIGHT),listOf(item),42)}.isFailure)
        assertTrue(runCatching{OwnerPostHistory.mergeCurrent(null,listOf(item),42)}.isFailure)
        assertTrue(runCatching{OwnerPostHistory.mergeCurrent(item,emptyList(),43)}.isFailure)
    }
    @Test fun localRejectionIsNotTelegramFailureOrUnknown() {
        val attempt=receipt(state=OwnerPostState.IN_FLIGHT)
        val rejected=OwnerPostRules.finish(attempt,attempt.attempt,42,-100,OwnerPostState.NOT_DISPATCHED,0)
        assertTrue(OwnerPostRules.canStart(rejected))
        assertEquals(rejected,OwnerPostRules.decode(OwnerPostRules.encode(rejected)))
        assertNotEquals(OwnerPostState.FAILED,rejected.state)
    }
}
