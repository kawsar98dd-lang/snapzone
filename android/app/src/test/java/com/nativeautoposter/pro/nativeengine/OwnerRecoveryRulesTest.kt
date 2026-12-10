package com.nativeautoposter.pro.nativeengine

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class OwnerRecoveryRulesTest {
    private val record=OwnerPostRecord(UUID.randomUUID(),42,-100,OwnerPostState.IN_FLIGHT,scheduledAt=1800000600)
    @Test fun reviewDoesNotInventDeliveryReceipt() {
        val reviewed=OwnerPostRules.acknowledgeUncertain(record,record,42,true)
        assertEquals(OwnerPostState.REVIEWED_UNCERTAIN,reviewed.state)
        assertEquals(0L,reviewed.messageId)
        assertEquals(record.scheduledAt,reviewed.scheduledAt)
        assertEquals(reviewed,OwnerPostRules.decode(OwnerPostRules.encode(reviewed)))
        assertTrue(OwnerPostRules.canStart(reviewed))
        assertFalse(OwnerPostRules.canStart(record))
        assertEquals(listOf(reviewed),OwnerPostHistory.archive(emptyList(),reviewed))
    }
    @Test fun staleOrUnconfirmedReviewRejected() {
        assertTrue(runCatching{OwnerPostRules.acknowledgeUncertain(record,record,42,false)}.isFailure)
        assertTrue(runCatching{OwnerPostRules.acknowledgeUncertain(record,record,43,true)}.isFailure)
        assertTrue(runCatching{OwnerPostRules.acknowledgeUncertain(record,record.copy(attempt=UUID.randomUUID()),42,true)}.isFailure)
        val reviewed=record.copy(state=OwnerPostState.REVIEWED_UNCERTAIN)
        assertTrue(runCatching{OwnerPostRules.acknowledgeUncertain(reviewed,reviewed,42,true)}.isFailure)
    }
    @Test fun providerFinishCannotImpersonateOwnerReview() {
        assertTrue(runCatching{OwnerPostRules.finish(record,record.attempt,42,-100,OwnerPostState.REVIEWED_UNCERTAIN,0)}.isFailure)
    }
}
